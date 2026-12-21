package com.wristguard.app.shizuku

import com.wristguard.app.data.BoundBeaconUiInfo
import com.wristguard.app.data.BluetoothDeviceUiInfo
import com.wristguard.app.data.GuardRuntimeState
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.RssiProbeState
import com.wristguard.app.engine.RssiPanelUiState
import com.wristguard.app.engine.resolveRssiPanelUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothDumpParserTest {

    @Test
    fun `parses stack RSSI, classic state, and secondary BLE MAC from dumpsys`() {
        val sampleDump = """
            AdapterProperties:
              Bonded devices:
                AA:BB:CC:DD:EE:23 [DUAL] SMART WATCH PRO-023
            HeadsetStateMachine:
              Device AA:BB:CC:DD:EE:23 STATE_CONNECTED
              link_rssi=-67
            GattService:
              Client SMART WATCH PRO-023 BLE identity 6A:12:34:56:78:9A STATE_CONNECTED
        """.trimIndent()

        val analysis = BluetoothDumpParser.analyze(
            dumpText = sampleDump,
            targets = mapOf("AA:BB:CC:DD:EE:23" to "SMART WATCH PRO-023")
        )
        val result = analysis.perTarget["AA:BB:CC:DD:EE:23"]!!
        assertEquals(-67, result.rssiDbm)
        assertTrue(result.classicConnectedHint)
        assertTrue(result.gattConnectedHint)
        assertTrue(result.discoveredBleAddresses.contains("6A:12:34:56:78:9A"))
    }

    @Test
    fun `matches Android redacted MAC tail without pulling unrelated MAC RSSI`() {
        val sampleDump = """
            Device XX:XX:XX:XX:EE:23 ACL_CONNECTED
              mRssi=-74
            Device 11:22:33:44:55:66 ACL_CONNECTED
              mRssi=-95
        """.trimIndent()

        val analysis = BluetoothDumpParser.analyze(
            dumpText = sampleDump,
            targets = mapOf("AA:BB:CC:DD:EE:23" to "SMART WATCH PRO-023")
        )
        val result = analysis.perTarget["AA:BB:CC:DD:EE:23"]!!
        assertEquals(-74, result.rssiDbm)
    }

    @Test
    fun `returns null RSSI cleanly when dumpsys exposes no RSSI field`() {
        val sampleDump = """
            Device AA:BB:CC:DD:EE:23 SMART WATCH PRO-023 STATE_CONNECTED
        """.trimIndent()

        val analysis = BluetoothDumpParser.analyze(
            dumpText = sampleDump,
            targets = mapOf("AA:BB:CC:DD:EE:23" to "SMART WATCH PRO-023")
        )
        assertNull(analysis.perTarget["AA:BB:CC:DD:EE:23"]!!.rssiDbm)
        assertTrue(analysis.diagnosticSummary.contains("BLE未连"))
    }

    @Test
    fun `ignores stale historical BQR Approach LSTO lines while honoring fresh ones`() {
        val cal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 18, 11, 38, 10)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMs = cal.timeInMillis

        val staleDump = """
            XX:XX:XX:XX:EE:23(Public ) => XX:XX:XX:XX:EE:23(Public ) [ DUAL ] [ACL BR/EDR:Y LE:N] SMART WATCH PRO-023
            *  12-18 00:51:07 Approach LSTO, Handle: 0x000c, DM1, Central, PwLv: 19, RSSI: -83, RemoteDevAddr: xx:xx:xx:xx:ee:23
        """.trimIndent()

        val staleRes = BluetoothDumpParser.analyze(
            dumpText = staleDump,
            targets = mapOf("AA:BB:CC:DD:EE:23" to "SMART WATCH PRO-023"),
            nowMs = nowMs
        ).perTarget["AA:BB:CC:DD:EE:23"]!!
        assertTrue(staleRes.classicConnectedHint)
        assertEquals(false, staleRes.gattConnectedHint)
        assertNull(staleRes.rssiDbm)

        val freshDump = """
            XX:XX:XX:XX:EE:23(Public ) => XX:XX:XX:XX:EE:23(Public ) [ DUAL ] [ACL BR/EDR:Y LE:N] SMART WATCH PRO-023
            *  12-18 11:38:05 Approach LSTO, Handle: 0x000c, DM1, Central, PwLv: 19, RSSI: -89, RemoteDevAddr: xx:xx:xx:xx:ee:23
        """.trimIndent()

        val freshRes = BluetoothDumpParser.analyze(
            dumpText = freshDump,
            targets = mapOf("AA:BB:CC:DD:EE:23" to "SMART WATCH PRO-023"),
            nowMs = nowMs
        ).perTarget["AA:BB:CC:DD:EE:23"]!!
        assertEquals(-89, freshRes.rssiDbm)
        assertTrue(freshRes.approachLstoDetected)
        assertEquals("12-18 11:38:05", freshRes.approachLstoTimestamp)

        // If watch reconnected AFTER 11:38:05 (e.g. at 11:38:08), that pre-reconnect LSTO must be ignored
        val postReconnectRes = BluetoothDumpParser.analyze(
            dumpText = freshDump,
            targets = mapOf("AA:BB:CC:DD:EE:23" to "SMART WATCH PRO-023"),
            nowMs = nowMs,
            minBqrEventMs = mapOf("AA:BB:CC:DD:EE:23" to nowMs - 2_000L)
        ).perTarget["AA:BB:CC:DD:EE:23"]!!
        assertEquals(false, postReconnectRes.approachLstoDetected)
    }

    @Test
    fun `does not falsely mark BLE connected on BR EDR HID handle line and reports SNIFF power mode`() {
        val sampleOemDump = """
            XX:XX:XX:XX:EE:23(Public ) => XX:XX:XX:XX:EE:23(Public ) [ DUAL ] [0x280704] [ACL BR/EDR:Y LE:N] SMART WATCH PRO-023
            BR/EDR HID host Device:xx:xx:xx:xx:ee:23, handle:0, state:HIDH_DEV_CONNECTED, conn_state:HID_CONN_STATE_CONNECTED
            shim::btm  2026-12-18 12:04:58.109 ACL    Power mode change        : xx:xx:xx:xx:ee:23 immediate:active[0x00] ==> immediate:sniff[0x02]
        """.trimIndent()

        val analysis = BluetoothDumpParser.analyze(
            dumpText = sampleOemDump,
            targets = mapOf("AA:BB:CC:DD:EE:23" to "SMART WATCH PRO-023")
        )
        val probe = analysis.perTarget["AA:BB:CC:DD:EE:23"]!!
        assertTrue(probe.classicConnectedHint)
        assertEquals(false, probe.gattConnectedHint)
        assertEquals("SNIFF省电态", probe.linkPowerMode)
        assertTrue(analysis.diagnosticSummary.contains("BLE未连(纯经典)"))
        assertTrue(analysis.diagnosticSummary.contains("SNIFF省电态"))
    }

    @Test
    fun `resolveRssiPanelUiState surfaces active bound BLE beacon alongside Classic-only watch`() {
        val watch = BluetoothDeviceUiInfo(
            address = "AA:BB:CC:DD:EE:23",
            name = "SMART WATCH PRO-023",
            typeLabel = "双模（经典+BLE）",
            isBonded = true,
            isConnected = true,
            isGattConnected = false,
            isWatched = true,
            isWatchLikely = true,
            rssiDbm = null,
            rssiProbeState = RssiProbeState.UNAVAILABLE
        )
        val beacon = BoundBeaconUiInfo(
            address = "AA:BB:CC:DD:EE:01",
            name = "随身防丢扣",
            rssiDbm = -64,
            rssiSource = "BLE信标",
            lastSeenMs = 1000L,
            isActive = true
        )
        val settings = GuardSettings(
            watchedAddresses = setOf(watch.address),
            rssiBeaconAddresses = setOf(beacon.address),
            rssiBeaconNames = mapOf(beacon.address to beacon.name),
            enableRssiMonitor = true
        )
        val runtime = GuardRuntimeState(
            isBluetoothEnabled = true,
            knownDevices = listOf(watch),
            boundBeacons = listOf(beacon)
        )

        val state = resolveRssiPanelUiState(settings, runtime)
        assertTrue(state is RssiPanelUiState.Live)
        assertEquals(-64, (state as RssiPanelUiState.Live).dbm)
    }
}
