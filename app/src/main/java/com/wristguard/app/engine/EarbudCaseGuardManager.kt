package com.wristguard.app.engine

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import com.wristguard.app.data.CaseDetectionTrack
import com.wristguard.app.data.CaseProbeCandidateUi
import com.wristguard.app.data.CaseProbeStep
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.RssiSmoothingMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList

data class CaseSignalReading(
    val smoothedDbm: Int,
    val rawDbm: Int,
    val source: String,
    val address: String,
    val timestampMs: Long
)

data class CaseProbeUpdate(
    val step: CaseProbeStep,
    val remainingSec: Int = 0,
    val nearPacketTotal: Int = 0,
    val farPacketTotal: Int = 0,
    val summary: String? = null,
    val candidates: List<CaseProbeCandidateUi> = emptyList()
)

/**
 * Dedicated low-power BLE scanner for Earbud Charging Case Guard + Two-Step Differential Probe.
 *
 * Power discipline:
 * - Zero scanning when trigger earbuds are disconnected.
 * - Uses hardware-offloaded ScanFilters so scanning works reliably while screen is off (Android 8.1+).
 * - Uses a single persistent LOW_POWER scan while case is safely near, upgrading to a short BALANCED
 *   verification burst only during initial grace period or missing-signal verification (never trips
 *   Android's 5-startScans-per-30s rate limit).
 */
class EarbudCaseGuardManager(
    private val context: Context,
    private val onCaseReading: (CaseSignalReading) -> Unit,
    private val onProbeUpdate: (CaseProbeUpdate) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val smoother = RssiSmoother()
    private val monitorLock = Any()
    private val monitorGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var monitorActive: Boolean = false
    @Volatile
    private var monitorSettings: GuardSettings = GuardSettings()
    @Volatile
    private var monitorAllowClosedEarbudAdv: Boolean = false
    @Volatile
    private var monitorFilterKey: String = ""
    @Volatile
    private var monitorBoosted: Boolean = false
    @Volatile
    private var lastScanRestartMs: Long = 0L

    private var monitorScanner: BluetoothLeScanner? = null
    private var monitorCallback: ScanCallback? = null

    // Probe state
    private var probeJob: Job? = null
    private var probeScanner: BluetoothLeScanner? = null
    private var probeCallback: ScanCallback? = null
    private val nearSamples = CopyOnWriteArrayList<BleAdvPacketSample>()
    private val farSamples = CopyOnWriteArrayList<BleAdvPacketSample>()
    @Volatile
    private var probeStep: CaseProbeStep = CaseProbeStep.IDLE

    fun syncMonitoring(
        shouldRun: Boolean,
        settings: GuardSettings,
        boostSensitivity: Boolean,
        allowTriggerEarbudClosedAdv: Boolean = false
    ) {
        synchronized(monitorLock) {
            monitorSettings = settings
            monitorAllowClosedEarbudAdv = allowTriggerEarbudClosedAdv
            if (!shouldRun || !SystemContextHelper.hasBluetoothPermissions(context) ||
                !BluetoothDeviceInspector.isBluetoothEnabled(context)
            ) {
                stopMonitoringLocked()
                return
            }

            val desiredKey = buildFilterKey(settings, boostSensitivity, allowTriggerEarbudClosedAdv)
            if (monitorActive && desiredKey == monitorFilterKey) {
                return
            }

            // Strictly enforce >= 6.5s minimum dwell before restarting any active scan.
            // Prevents BOTH Android's 5-startScans/30s throttle AND the async registerScanner()
            // race where stopScan() runs before onScannerRegistered() and leaks orphaned scanners!
            val now = System.currentTimeMillis()
            if (monitorActive && (now - lastScanRestartMs) < MIN_SCAN_RESTART_INTERVAL_MS) {
                return
            }

            startMonitoringScanLocked(settings, boostSensitivity, allowTriggerEarbudClosedAdv, desiredKey)
        }
    }

    fun stopMonitoring() {
        synchronized(monitorLock) {
            stopMonitoringLocked()
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopMonitoringLocked() {
        monitorGeneration.incrementAndGet()
        val cb = monitorCallback
        val scanner = monitorScanner
        val elapsedSinceStart = System.currentTimeMillis() - lastScanRestartMs
        monitorCallback = null
        monitorScanner = null
        monitorActive = false
        monitorFilterKey = ""
        monitorBoosted = false
        if (cb != null && scanner != null) {
            runCatching { scanner.stopScan(cb) }
            // Safety reap if stop was requested right after startScan() before async binder registration completed
            if (elapsedSinceStart in 0L..1_500L) {
                scope.launch {
                    delay(700L)
                    runCatching { scanner.stopScan(cb) }
                }
            }
        }
    }

    fun resetSessionSmoother() {
        smoother.reset()
    }

    @SuppressLint("MissingPermission")
    fun startNearProbe(durationSeconds: Int = 10) {
        stopProbeScanOnly()
        nearSamples.clear()
        farSamples.clear()
        probeStep = CaseProbeStep.SCANNING_NEAR

        if (!SystemContextHelper.hasBluetoothPermissions(context) ||
            !BluetoothDeviceInspector.isBluetoothEnabled(context)
        ) {
            probeStep = CaseProbeStep.IDLE
            onProbeUpdate(
                CaseProbeUpdate(
                    step = CaseProbeStep.IDLE,
                    summary = "蓝牙未开启或缺少扫描权限，无法启动差分探针"
                )
            )
            return
        }

        startRawProbeScan(targetList = nearSamples)
        probeJob = scope.launch {
            for (sec in durationSeconds downTo 1) {
                if (!isActive) return@launch
                onProbeUpdate(
                    CaseProbeUpdate(
                        step = CaseProbeStep.SCANNING_NEAR,
                        remainingSec = sec,
                        nearPacketTotal = nearSamples.size,
                        farPacketTotal = 0,
                        summary = "第一步采样中：请保持耳机戴在耳中已连接，将合盖空耳机盒贴近手机（<20cm）…"
                    )
                )
                delay(1000L)
            }
            stopProbeScanOnly()
            probeStep = CaseProbeStep.NEAR_CAPTURED
            onProbeUpdate(
                CaseProbeUpdate(
                    step = CaseProbeStep.NEAR_CAPTURED,
                    remainingSec = 0,
                    nearPacketTotal = nearSamples.size,
                    farPacketTotal = 0,
                    summary = "近场采样完成（捕获 ${nearSamples.size} 个 BLE 广播包）。现在请继续戴着耳机，把空耳机盒拿远到 8～10 米外（另一个房间），再点击「第二步：远场对照」！"
                )
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun startFarProbe(excludedEarbudAddresses: Set<String>, durationSeconds: Int = 10) {
        if (nearSamples.isEmpty()) {
            onProbeUpdate(
                CaseProbeUpdate(
                    step = CaseProbeStep.IDLE,
                    summary = "请先完成「第一步：近场采样」"
                )
            )
            return
        }
        stopProbeScanOnly()
        farSamples.clear()
        probeStep = CaseProbeStep.SCANNING_FAR

        if (!SystemContextHelper.hasBluetoothPermissions(context) ||
            !BluetoothDeviceInspector.isBluetoothEnabled(context)
        ) {
            probeStep = CaseProbeStep.NEAR_CAPTURED
            onProbeUpdate(
                CaseProbeUpdate(
                    step = CaseProbeStep.NEAR_CAPTURED,
                    nearPacketTotal = nearSamples.size,
                    summary = "蓝牙未开启，无法启动远场对照"
                )
            )
            return
        }

        startRawProbeScan(targetList = farSamples)
        probeJob = scope.launch {
            for (sec in durationSeconds downTo 1) {
                if (!isActive) return@launch
                onProbeUpdate(
                    CaseProbeUpdate(
                        step = CaseProbeStep.SCANNING_FAR,
                        remainingSec = sec,
                        nearPacketTotal = nearSamples.size,
                        farPacketTotal = farSamples.size,
                        summary = "第二步对照中：保持耳机仍戴在耳中，确保空耳机盒留在 8～10 米外…"
                    )
                )
                delay(1000L)
            }
            stopProbeScanOnly()
            val diff = EarbudCaseDiffLogic.computeDiff(
                nearSamples = nearSamples.toList(),
                farSamples = farSamples.toList(),
                excludedAddresses = excludedEarbudAddresses
            )
            probeStep = CaseProbeStep.DIFF_READY
            onProbeUpdate(
                CaseProbeUpdate(
                    step = CaseProbeStep.DIFF_READY,
                    remainingSec = 0,
                    nearPacketTotal = nearSamples.size,
                    farPacketTotal = farSamples.size,
                    summary = diff.summary,
                    candidates = diff.candidates
                )
            )
        }
    }

    fun resetProbe() {
        stopProbeScanOnly()
        nearSamples.clear()
        farSamples.clear()
        probeStep = CaseProbeStep.IDLE
        onProbeUpdate(CaseProbeUpdate(step = CaseProbeStep.IDLE))
    }

    fun stopAll() {
        stopMonitoring()
        stopProbeScanOnly()
    }

    @SuppressLint("MissingPermission")
    private fun startMonitoringScanLocked(
        settings: GuardSettings,
        boostSensitivity: Boolean,
        allowTriggerEarbudClosedAdv: Boolean,
        filterKey: String
    ) {
        stopMonitoringLocked()
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val scanner = manager.adapter?.bluetoothLeScanner ?: return

        val filters = buildMonitorFilters(settings, allowTriggerEarbudClosedAdv)
        val scanMode = if (boostSensitivity) {
            ScanSettings.SCAN_MODE_BALANCED
        } else {
            ScanSettings.SCAN_MODE_LOW_POWER
        }
        val scanSettings = ScanSettings.Builder()
            .setScanMode(scanMode)
            .build()

        val activeGen = monitorGeneration.incrementAndGet()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (monitorGeneration.get() != activeGen) return
                val sample = extractSample(result) ?: return
                val source = EarbudCaseDiffLogic.matchesCaseTarget(
                    sample = sample,
                    settings = monitorSettings,
                    allowTriggerEarbudClosedAdv = monitorAllowClosedEarbudAdv
                ) ?: return
                val smoothed = smoother.push(sample.rssiDbm, RssiSmoothingMode.BALANCED, sample.timestampMs)
                onCaseReading(
                    CaseSignalReading(
                        smoothedDbm = smoothed,
                        rawDbm = sample.rssiDbm,
                        source = source,
                        address = sample.address,
                        timestampMs = sample.timestampMs
                    )
                )
            }

            override fun onScanFailed(errorCode: Int) {
                synchronized(monitorLock) {
                    if (monitorGeneration.get() == activeGen) {
                        monitorActive = false
                        monitorCallback = null
                        monitorScanner = null
                        monitorFilterKey = ""
                    }
                }
            }
        }

        runCatching {
            // Always supply non-empty ScanFilters when available so screen-off scanning works on Android 8.1+
            scanner.startScan(filters.ifEmpty { null }, scanSettings, cb)
            monitorScanner = scanner
            monitorCallback = cb
            monitorActive = true
            monitorFilterKey = filterKey
            monitorBoosted = boostSensitivity
            lastScanRestartMs = System.currentTimeMillis()
        }.onFailure {
            monitorActive = false
            monitorCallback = null
            monitorScanner = null
        }
    }

    private fun buildMonitorFilters(
        settings: GuardSettings,
        allowTriggerEarbudClosedAdv: Boolean
    ): List<ScanFilter> {
        val filters = mutableListOf<ScanFilter>()
        val useBeacon = settings.caseDetectionTrack != CaseDetectionTrack.NATIVE_SIGNATURE &&
            settings.hasCaseBeaconBound()
        if (useBeacon && BluetoothAdapter.checkBluetoothAddress(settings.caseBeaconAddress)) {
            runCatching {
                filters.add(ScanFilter.Builder().setDeviceAddress(settings.caseBeaconAddress.uppercase()).build())
            }
        }
        val useNative = settings.caseDetectionTrack != CaseDetectionTrack.BEACON_ONLY &&
            settings.hasCaseNativeBound()
        if (useNative) {
            if (settings.caseNativeAddress.isNotBlank() &&
                BluetoothAdapter.checkBluetoothAddress(settings.caseNativeAddress)
            ) {
                runCatching {
                    filters.add(ScanFilter.Builder().setDeviceAddress(settings.caseNativeAddress.uppercase()).build())
                }
            }
            if (settings.caseNativeMfgId >= 0) {
                runCatching {
                    val prefixBytes = parseHexPrefixBytes(settings.caseNativeMfgPrefixHex)
                    val builder = ScanFilter.Builder()
                    if (prefixBytes.isNotEmpty()) {
                        // Hardware-level prefix + exact mask drops 95%+ unrelated same-vendor packets in BT silicon
                        val mask = ByteArray(prefixBytes.size) { 0xFF.toByte() }
                        builder.setManufacturerData(settings.caseNativeMfgId, prefixBytes, mask)
                    } else {
                        builder.setManufacturerData(settings.caseNativeMfgId, byteArrayOf())
                    }
                    filters.add(builder.build())
                }
            }
            if (settings.caseNativeServiceUuid.isNotBlank()) {
                runCatching {
                    filters.add(
                        ScanFilter.Builder()
                            .setServiceUuid(ParcelUuid.fromString(settings.caseNativeServiceUuid))
                            .build()
                    )
                }
            }
        }
        if (allowTriggerEarbudClosedAdv) {
            settings.caseTriggerEarbudAddresses.forEach { rawAddr ->
                val addr = rawAddr.uppercase()
                if (BluetoothAdapter.checkBluetoothAddress(addr)) {
                    runCatching {
                        filters.add(ScanFilter.Builder().setDeviceAddress(addr).build())
                    }
                }
            }
        }
        return filters
    }

    private fun buildFilterKey(
        settings: GuardSettings,
        boost: Boolean,
        allowClosedEarbudAdv: Boolean
    ): String {
        return listOf(
            settings.caseDetectionTrack.name,
            settings.caseBeaconAddress,
            settings.caseNativeAddress,
            settings.caseNativeMfgId.toString(),
            settings.caseNativeMfgPrefixHex,
            settings.caseNativeServiceUuid,
            if (allowClosedEarbudAdv) settings.caseTriggerEarbudAddresses.sorted().joinToString(",") else "",
            boost.toString(),
            allowClosedEarbudAdv.toString()
        ).joinToString("|")
    }

    @SuppressLint("MissingPermission")
    private fun startRawProbeScan(targetList: CopyOnWriteArrayList<BleAdvPacketSample>) {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val scanner = manager.adapter?.bluetoothLeScanner ?: return

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val sample = extractSample(result) ?: return
                targetList.add(sample)
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        runCatching {
            scanner.startScan(null, settings, cb)
            probeScanner = scanner
            probeCallback = cb
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopProbeScanOnly() {
        probeJob?.cancel()
        probeJob = null
        val cb = probeCallback
        if (cb != null) {
            runCatching { probeScanner?.stopScan(cb) }
        }
        probeCallback = null
        probeScanner = null
    }

    @SuppressLint("MissingPermission")
    private fun extractSample(result: ScanResult): BleAdvPacketSample? {
        val rssi = result.rssi
        if (rssi !in -110..-10) return null
        val addr = result.device?.address?.uppercase() ?: return null
        val name = runCatching {
            result.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
                ?: result.device?.name?.takeIf { it.isNotBlank() }
        }.getOrNull()?.trim()

        var mfgId: Int? = null
        var mfgPrefixHex = ""
        val mfg = result.scanRecord?.manufacturerSpecificData
        if (mfg != null && mfg.size() > 0) {
            mfgId = mfg.keyAt(0)
            val bytes = mfg.valueAt(0)
            if (bytes != null && bytes.isNotEmpty()) {
                mfgPrefixHex = bytes.take(4).joinToString("") { b -> String.format("%02X", b) }
            }
        }
        val serviceUuid = result.scanRecord?.serviceUuids?.firstOrNull()?.uuid?.toString()?.uppercase()
        val vendorLabel = resolveVendorLabel(mfgId)

        return BleAdvPacketSample(
            address = addr,
            name = name,
            vendorLabel = vendorLabel,
            manufacturerId = mfgId,
            manufacturerHexPrefix = mfgPrefixHex,
            serviceUuid = serviceUuid,
            rssiDbm = rssi,
            timestampMs = System.currentTimeMillis()
        )
    }

    private fun resolveVendorLabel(mfgId: Int?): String = when (mfgId) {
        0x027D -> "华为 / 荣耀"
        0x004C -> "Apple"
        0x038F -> "小米"
        0x0075 -> "三星"
        0x00E0 -> "Google"
        0x0087 -> "Garmin"
        0x0157 -> "华米 / Amazfit"
        0x079A -> "OPPO / 一加"
        null -> "通用 BLE"
        else -> String.format("厂商 0x%04X", mfgId)
    }

    companion object {
        private const val MIN_SCAN_RESTART_INTERVAL_MS = 6_500L

        internal fun parseHexPrefixBytes(hex: String): ByteArray {
            val clean = hex.trim().replace(" ", "").replace(":", "").uppercase()
            if (clean.length < 2 || clean.length % 2 != 0) return byteArrayOf()
            return try {
                ByteArray(clean.length / 2) { idx ->
                    clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
                }
            } catch (_: NumberFormatException) {
                byteArrayOf()
            }
        }
    }
}
