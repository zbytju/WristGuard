package com.wristguard.app.engine

import com.wristguard.app.data.CaseDetectionTrack
import com.wristguard.app.data.CaseGuardPhase
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.ProbeConfidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarbudCaseDiffLogicTest {

    @Test
    fun diffFiltersOutEarbudsOnHeadAndFindsVanishedCase() {
        val near = listOf(
            // Charging case close to phone (strong signal, vanishes in far scan)
            BleAdvPacketSample("AA:BB:CC:DD:EE:01", null, "华为 / 荣耀", 0x027D, "0102A304", null, -46, 1000L),
            BleAdvPacketSample("AA:BB:CC:DD:EE:01", null, "华为 / 荣耀", 0x027D, "0102A304", null, -48, 2000L),
            BleAdvPacketSample("AA:BB:CC:DD:EE:01", null, "华为 / 荣耀", 0x027D, "0102A304", null, -45, 3000L),
            // Earbuds worn on head (stays strong in BOTH near and far scans, even if RPA rotates!)
            BleAdvPacketSample("11:22:33:44:55:01", null, "华为 / 荣耀", 0x027D, "0908F100", null, -54, 1500L),
            BleAdvPacketSample("11:22:33:44:55:01", null, "华为 / 荣耀", 0x027D, "0908F100", null, -56, 2500L),
            // Nearby ambient router / TV (stays constant)
            BleAdvPacketSample("99:88:77:66:55:44", "LivingRoomTV", "通用 BLE", null, "", null, -64, 1800L)
        )

        val far = listOf(
            // Earbuds rotated MAC in far scan, but same 0x027D + 0908 prefix stays strong!
            BleAdvPacketSample("11:22:33:44:55:99", null, "华为 / 荣耀", 0x027D, "0908F1FF", null, -55, 15000L),
            BleAdvPacketSample("99:88:77:66:55:44", "LivingRoomTV", "通用 BLE", null, "", null, -65, 15500L)
        )

        val result = EarbudCaseDiffLogic.computeDiff(near, far)
        assertEquals(1, result.candidates.size)
        val top = result.candidates.first()
        assertEquals("AA:BB:CC:DD:EE:01", top.address)
        assertEquals(ProbeConfidence.HIGH, top.confidence)
        assertNull(top.farRssiDbm)
        assertTrue(result.summary.contains("高匹配"))
    }

    @Test
    fun diffReportsHonestNoBroadcastConclusionWhenNothingVanishes() {
        val near = listOf(
            BleAdvPacketSample("11:22:33:44:55:01", "MyEarbuds", "华为 / 荣耀", 0x027D, "0908A1", null, -52, 1000L)
        )
        val far = listOf(
            BleAdvPacketSample("11:22:33:44:55:01", "MyEarbuds", "华为 / 荣耀", 0x027D, "0908A1", null, -54, 15000L)
        )
        val result = EarbudCaseDiffLogic.computeDiff(near, far)
        assertTrue(result.candidates.isEmpty())
        assertTrue(result.summary.contains("外置微型 BLE 信标"))
    }

    @Test
    fun dualTrackMatcherPrioritizesBeaconAndExcludesTriggerEarbud() {
        val settings = GuardSettings(
            enableCaseGuard = true,
            caseTriggerEarbudAddresses = setOf("EE:EE:EE:EE:EE:01"),
            caseDetectionTrack = CaseDetectionTrack.AUTO_DUAL,
            caseBeaconAddress = "BE:AC:00:00:00:01",
            caseNativeMfgId = 0x027D,
            caseNativeMfgPrefixHex = "0102"
        )

        val earbudSelf = BleAdvPacketSample("EE:EE:EE:EE:EE:01", null, "华为 / 荣耀", 0x027D, "0102AA", null, -45, 1000L)
        assertNull(EarbudCaseDiffLogic.matchesCaseTarget(earbudSelf, settings))

        val beacon = BleAdvPacketSample("BE:AC:00:00:00:01", "MiniTag", "通用 BLE", null, "", null, -60, 1000L)
        assertEquals("BLE信标", EarbudCaseDiffLogic.matchesCaseTarget(beacon, settings))

        val nativeCase = BleAdvPacketSample("CA:5E:00:00:00:99", null, "华为 / 荣耀", 0x027D, "0102BBCC", null, -58, 1000L)
        assertEquals("原生盒指纹", EarbudCaseDiffLogic.matchesCaseTarget(nativeCase, settings))
    }

    @Test
    fun tickStateMachineRespectsZeroPowerIdleGracePeriodAndAlertsWhenMissing() {
        val settings = GuardSettings(
            isArmed = true,
            enableCaseGuard = true,
            caseTriggerEarbudAddresses = setOf("EE:EE:EE:EE:EE:01"),
            caseBeaconAddress = "BE:AC:00:00:00:01",
            caseConnectGraceSeconds = 15,
            caseMissingTimeoutSeconds = 18,
            caseRssiThresholdDbm = -82,
            caseAlertCooldownSeconds = 120
        )

        // 1. Earbuds disconnected -> idle zero power
        val idle = EarbudCaseDiffLogic.evaluateTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            activeEarbudAddress = null,
            activeEarbudName = null,
            earbudConnectedAtMs = 0L,
            dismissedForSession = false,
            lastCaseSeenMs = 0L,
            lastCaseStrongMs = 0L,
            smoothedCaseRssi = null,
            caseSignalSource = null,
            prevMissingSinceMs = 0L,
            lastAlertMs = 0L,
            nowMs = 10_000L
        )
        assertEquals(CaseGuardPhase.WAITING_EARBUDS, idle.phase)
        assertFalse(idle.shouldTriggerAlert)

        // 2. Earbuds connected 3s ago (12s left > 10s tail window) -> stays LOW_POWER
        val graceEarly = EarbudCaseDiffLogic.evaluateTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            activeEarbudAddress = "EE:EE:EE:EE:EE:01",
            activeEarbudName = "蓝牙耳机",
            earbudConnectedAtMs = 10_000L,
            dismissedForSession = false,
            lastCaseSeenMs = 0L,
            lastCaseStrongMs = 0L,
            smoothedCaseRssi = null,
            caseSignalSource = null,
            prevMissingSinceMs = 0L,
            lastAlertMs = 0L,
            nowMs = 13_000L
        )
        assertEquals(CaseGuardPhase.GRACE_PERIOD, graceEarly.phase)
        assertFalse(graceEarly.shouldBoostScan)
        assertFalse(graceEarly.shouldTriggerAlert)

        // 2b. Final 10s of grace period and case still unseen -> BALANCED confirmation burst
        val graceFinal = EarbudCaseDiffLogic.evaluateTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            activeEarbudAddress = "EE:EE:EE:EE:EE:01",
            activeEarbudName = "蓝牙耳机",
            earbudConnectedAtMs = 10_000L,
            dismissedForSession = false,
            lastCaseSeenMs = 0L,
            lastCaseStrongMs = 0L,
            smoothedCaseRssi = null,
            caseSignalSource = null,
            prevMissingSinceMs = 0L,
            lastAlertMs = 0L,
            nowMs = 18_000L
        )
        assertEquals(CaseGuardPhase.GRACE_PERIOD, graceFinal.phase)
        assertTrue(graceFinal.shouldBoostScan)
        assertFalse(graceFinal.shouldTriggerAlert)

        // 3. Past 15s grace period and case never seen -> trigger alert and drop back to LOW_POWER!
        val alert = EarbudCaseDiffLogic.evaluateTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            activeEarbudAddress = "EE:EE:EE:EE:EE:01",
            activeEarbudName = "蓝牙耳机",
            earbudConnectedAtMs = 10_000L,
            dismissedForSession = false,
            lastCaseSeenMs = 0L,
            lastCaseStrongMs = 0L,
            smoothedCaseRssi = null,
            caseSignalSource = null,
            prevMissingSinceMs = 0L,
            lastAlertMs = 0L,
            nowMs = 26_000L
        )
        assertEquals(CaseGuardPhase.ALERTING, alert.phase)
        assertTrue(alert.shouldTriggerAlert)
        assertFalse(alert.shouldBoostScan)

        // 4. Case beacon detected strong (-64 dBm) -> protected near, low-power scan
        val near = EarbudCaseDiffLogic.evaluateTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            activeEarbudAddress = "EE:EE:EE:EE:EE:01",
            activeEarbudName = "蓝牙耳机",
            earbudConnectedAtMs = 10_000L,
            dismissedForSession = false,
            lastCaseSeenMs = 28_000L,
            lastCaseStrongMs = 28_000L,
            smoothedCaseRssi = -64,
            caseSignalSource = "BLE信标",
            prevMissingSinceMs = 0L,
            lastAlertMs = 26_000L,
            nowMs = 30_000L
        )
        assertEquals(CaseGuardPhase.PROTECTED_NEAR, near.phase)
        assertFalse(near.shouldBoostScan)
        assertFalse(near.shouldTriggerAlert)
    }

    @Test
    fun closedCaseGuardMatchesFixedEarbudAdvAndRequiresSeenNearBeforeAlerting() {
        val settings = GuardSettings(
            isArmed = true,
            enableClosedCaseGuard = true,
            caseTriggerEarbudAddresses = setOf("EE:EE:EE:EE:EE:01"),
            caseNativeAddress = "CA:5E:00:00:00:01",
            closedCaseMissingTimeoutSeconds = 20,
            closedCaseRssiThresholdDbm = -84,
            closedCaseAlertCooldownSeconds = 120
        )

        // When earbuds are disconnected (closed-case mode), fixed earbud BLE broadcast matches!
        val closedEarbudAdv = BleAdvPacketSample(
            "EE:EE:EE:EE:EE:01", "WirelessEarbuds", "通用 BLE", null, "", "0000FDEE-0000-1000-8000-00805F9B34FB", -35, 1000L
        )
        assertNull(EarbudCaseDiffLogic.matchesCaseTarget(closedEarbudAdv, settings, allowTriggerEarbudClosedAdv = false))
        assertEquals("合盖耳机BLE", EarbudCaseDiffLogic.matchesCaseTarget(closedEarbudAdv, settings, allowTriggerEarbudClosedAdv = true))

        // Before ever seeing the closed case near -> stays CLOSED_WAITING_SEEN (never false-alarms!)
        val waiting = EarbudCaseDiffLogic.evaluateClosedCaseTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            hasBeenSeenNear = false,
            dismissedForSession = false,
            lastCaseSeenMs = 0L,
            smoothedCaseRssi = null,
            caseSignalSource = null,
            prevMissingSinceMs = 0L,
            lastAlertMs = 0L,
            nowMs = 50_000L
        )
        assertEquals(CaseGuardPhase.CLOSED_WAITING_SEEN, waiting.phase)
        assertFalse(waiting.shouldTriggerAlert)

        // During normal 28s pulse-sleep silence (<= 30s) -> stays calmly PROTECTED_NEAR in LOW_POWER!
        val sleepingCalm = EarbudCaseDiffLogic.evaluateClosedCaseTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            hasBeenSeenNear = true,
            dismissedForSession = false,
            lastCaseSeenMs = 10_000L,
            smoothedCaseRssi = -55,
            caseSignalSource = "原生盒MAC",
            prevMissingSinceMs = 0L,
            lastAlertMs = 0L,
            nowMs = 38_000L
        )
        assertEquals(CaseGuardPhase.CLOSED_PROTECTED_NEAR, sleepingCalm.phase)
        assertFalse(sleepingCalm.shouldBoostScan)
        assertFalse(sleepingCalm.shouldTriggerAlert)

        // Once silent > 30s (e.g. 43s = 13s into 22s full-cycle verify) -> STILL verifying (never false alarms mid-sleep!)
        val verifying = EarbudCaseDiffLogic.evaluateClosedCaseTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            hasBeenSeenNear = true,
            dismissedForSession = false,
            lastCaseSeenMs = 10_000L,
            smoothedCaseRssi = -55,
            caseSignalSource = "原生盒MAC",
            prevMissingSinceMs = 0L,
            lastAlertMs = 0L,
            nowMs = 53_000L,
            phoneMovedRecently = true
        )
        assertEquals(CaseGuardPhase.CLOSED_VERIFYING_MISSING, verifying.phase)
        assertTrue(verifying.shouldBoostScan)
        assertFalse(verifying.shouldTriggerAlert)

        // After 52s total (30s silence + 22s full-cycle BALANCED probe) when phone moved -> alerts and drops back to LOW_POWER!
        val alert = EarbudCaseDiffLogic.evaluateClosedCaseTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            hasBeenSeenNear = true,
            dismissedForSession = false,
            lastCaseSeenMs = 10_000L,
            smoothedCaseRssi = -55,
            caseSignalSource = "原生盒MAC",
            prevMissingSinceMs = verifying.missingSinceMs,
            lastAlertMs = 0L,
            nowMs = 63_000L,
            phoneMovedRecently = true
        )
        assertEquals(CaseGuardPhase.CLOSED_ALERTING, alert.phase)
        assertTrue(alert.shouldTriggerAlert)
        assertFalse(alert.shouldBoostScan)
    }

    @Test
    fun stationaryMotionGatePreventsFalseAlarmsAndAlertsAfterDoubleCycle() {
        val settings = GuardSettings(
            isArmed = true,
            enableClosedCaseGuard = true,
            caseMotionAntiFalseAlarm = true,
            caseTriggerEarbudAddresses = setOf("EE:EE:EE:EE:EE:01"),
            caseNativeAddress = "CA:5E:00:00:00:01",
            closedCaseMissingTimeoutSeconds = 52,
            closedCaseRssiThresholdDbm = -84,
            closedCaseAlertCooldownSeconds = 120
        )

        // At 55s silence with phone STATIONARY and previous strong RSSI (-30 dBm) -> does NOT false-alarm; enters breather!
        val stationaryHold = EarbudCaseDiffLogic.evaluateClosedCaseTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            hasBeenSeenNear = true,
            dismissedForSession = false,
            lastCaseSeenMs = 0L,
            smoothedCaseRssi = -30,
            caseSignalSource = "原生盒MAC",
            prevMissingSinceMs = 30_000L,
            lastAlertMs = 0L,
            nowMs = 55_000L,
            phoneMovedRecently = false
        )
        assertEquals(CaseGuardPhase.CLOSED_VERIFYING_MISSING, stationaryHold.phase)
        assertFalse(stationaryHold.shouldTriggerAlert)
        assertFalse(stationaryHold.shouldBoostScan) // 22..32s breather drops to LOW_POWER!
        assertTrue(stationaryHold.statusDetail.contains("手机静止防误报"))

        // At 68s silence (final 15s of double-cycle) -> second BALANCED confirmation probe runs
        val secondProbe = EarbudCaseDiffLogic.evaluateClosedCaseTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            hasBeenSeenNear = true,
            dismissedForSession = false,
            lastCaseSeenMs = 0L,
            smoothedCaseRssi = -30,
            caseSignalSource = "原生盒MAC",
            prevMissingSinceMs = 30_000L,
            lastAlertMs = 0L,
            nowMs = 68_000L,
            phoneMovedRecently = false
        )
        assertEquals(CaseGuardPhase.CLOSED_VERIFYING_MISSING, secondProbe.phase)
        assertTrue(secondProbe.shouldBoostScan)
        assertFalse(secondProbe.shouldTriggerAlert)

        // At 78s silence (30s + 22s + 25s = 77s elapsed) -> alerts even if stationary (e.g. case taken away)
        val stationaryAlert = EarbudCaseDiffLogic.evaluateClosedCaseTick(
            settings = settings,
            bluetoothEnabled = true,
            suppressedReason = null,
            hasBeenSeenNear = true,
            dismissedForSession = false,
            lastCaseSeenMs = 0L,
            smoothedCaseRssi = -30,
            caseSignalSource = "原生盒MAC",
            prevMissingSinceMs = 30_000L,
            lastAlertMs = 0L,
            nowMs = 78_000L,
            phoneMovedRecently = false
        )
        assertEquals(CaseGuardPhase.CLOSED_ALERTING, stationaryAlert.phase)
        assertTrue(stationaryAlert.shouldTriggerAlert)
        assertFalse(stationaryAlert.shouldBoostScan)

        // Hardware prefix hex parser verification
        val parsed = EarbudCaseGuardManager.parseHexPrefixBytes("2019711E")
        assertEquals(4, parsed.size)
        assertEquals(0x20.toByte(), parsed[0])
        assertEquals(0x1E.toByte(), parsed[3])
    }
}
