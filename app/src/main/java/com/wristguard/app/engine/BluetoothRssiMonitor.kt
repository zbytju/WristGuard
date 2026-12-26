package com.wristguard.app.engine

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import com.wristguard.app.data.NearbyBleDevice
import com.wristguard.app.data.RssiProbeState
import com.wristguard.app.data.RssiSmoothingMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class RssiReading(
    val address: String,
    val smoothedDbm: Int,
    val rawDbm: Int,
    val source: String,
    val timestampMs: Long
)

/**
 * Dual-channel low-power Bluetooth RSSI monitor:
 * 1) Primary: BLE GATT readRemoteRssi() using direct attach (autoConnect = false) with exponential backoff
 *    and secondary connected-GATT lookup (handles dual-mode wearables without
 *    15-second connect/disconnect thrashing or self-induced ACL disconnect false alarms).
 * 2) Auto-fallback: Throttled intermittent BLE scan burst with screen-off ScanFilters and strict target matching
 *    (RssiTargetMatcher prevents unrelated nearby devices from contaminating readings).
 */
class BluetoothRssiMonitor(
    private val context: Context,
    private val onReading: (RssiReading) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val gattSessions = ConcurrentHashMap<String, BluetoothGatt>()
    private val activeGattAttemptId = ConcurrentHashMap<String, Long>()
    private val nextAttemptId = AtomicLong(0L)
    private val gattActualMac = ConcurrentHashMap<String, String>()
    private val gattConnected = ConcurrentHashMap<String, Boolean>()
    private val gattConnecting = ConcurrentHashMap<String, Boolean>()
    private val gattAttemptStartedMs = ConcurrentHashMap<String, Long>()
    private val lastGattConnectAttemptMs = ConcurrentHashMap<String, Long>()
    private val lastGattRssiSuccessMs = ConcurrentHashMap<String, Long>()
    private val gattFailCount = ConcurrentHashMap<String, Int>()
    private val gattReadFailCount = ConcurrentHashMap<String, Int>()
    private val internalGattCloseMs = ConcurrentHashMap<String, Long>()
    private val probeStartedMs = ConcurrentHashMap<String, Long>()
    private val smoothers = ConcurrentHashMap<String, RssiSmoother>()
    private val latestReadings = ConcurrentHashMap<String, RssiReading>()

    @Volatile
    private var targetDevices: Map<String, String> = emptyMap() // address -> friendly name (watched connected + bound beacons)
    @Volatile
    private var gattEligibleAddresses: Set<String> = emptySet() // connected watched devices eligible for GATT attach
    @Volatile
    private var beaconAddresses: Set<String> = emptySet()
    @Volatile
    private var discoveredAliases: Map<String, String> = emptyMap() // alias BLE MAC -> primary target MAC
    @Volatile
    private var knownOtherAddresses: Set<String> = emptySet()
    @Volatile
    private var smoothingMode: RssiSmoothingMode = RssiSmoothingMode.BALANCED
    @Volatile
    private var sampleIntervalSeconds: Int = 2
    @Volatile
    private var enableGattChannel: Boolean = true
    @Volatile
    private var enableScanFallback: Boolean = true
    @Volatile
    private var enabled: Boolean = false
    @Volatile
    private var lastScanBurstMs: Long = 0L
    @Volatile
    private var scanning: Boolean = false
    @Volatile
    private var scanBurstHadMatch: Boolean = false
    @Volatile
    private var consecutiveEmptyScanBursts: Int = 0

    private var loopJob: Job? = null
    private var scanStopJob: Job? = null
    private var nearbyScanJob: Job? = null
    private var activeScanner: BluetoothLeScanner? = null
    private var nearbyScanner: BluetoothLeScanner? = null
    private var activeNearbyCallback: ScanCallback? = null

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val rawRssi = result.rssi
            if (rawRssi !in -120..-10) return
            val advAddr = result.device?.address?.uppercase()
            val advName = runCatching {
                result.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
                    ?: result.device?.name?.takeIf { it.isNotBlank() }
            }.getOrNull()?.trim()

            val aliasMatched = if (advAddr != null) discoveredAliases[advAddr] else null
            val matchedTargetAddr = aliasMatched ?: RssiTargetMatcher.matchTarget(
                advAddress = advAddr,
                advName = advName,
                targets = targetDevices,
                knownOtherAddresses = knownOtherAddresses
            ) ?: return

            scanBurstHadMatch = true
            consecutiveEmptyScanBursts = 0
            val sourceLabel = if (beaconAddresses.contains(matchedTargetAddr)) "BLE信标" else "BLE扫描"
            recordSample(matchedTargetAddr, rawRssi, sourceLabel)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            activeScanner = null
        }
    }

    fun configure(
        enabled: Boolean,
        targets: Map<String, String>,
        beaconTargets: Map<String, String> = emptyMap(),
        knownOtherAddresses: Set<String> = emptySet(),
        sampleIntervalSeconds: Int,
        smoothingMode: RssiSmoothingMode,
        enableGattChannel: Boolean = true,
        enableScanFallback: Boolean = true
    ) {
        val clampedInterval = sampleIntervalSeconds.coerceIn(1, 10)
        val intervalChanged = this.sampleIntervalSeconds != clampedInterval
        val normalizedConnected = targets.mapKeys { it.key.uppercase() }
        val normalizedBeacons = beaconTargets.mapKeys { it.key.uppercase() }
        val mergedTargets = normalizedConnected + normalizedBeacons
        val prevTargets = this.targetDevices
        val addedTargets = mergedTargets.keys - prevTargets.keys

        this.enabled = enabled
        this.targetDevices = mergedTargets
        this.gattEligibleAddresses = normalizedConnected.keys
        this.beaconAddresses = normalizedBeacons.keys
        this.knownOtherAddresses = knownOtherAddresses.map { it.uppercase() }.toSet()
        this.sampleIntervalSeconds = clampedInterval
        this.smoothingMode = smoothingMode
        this.enableGattChannel = enableGattChannel
        this.enableScanFallback = enableScanFallback

        if (!enabled || mergedTargets.isEmpty()) {
            stopMonitoringOnly()
            return
        }

        if (!enableGattChannel) {
            gattSessions.keys.toList().forEach { closeGatt(it, disconnectFirst = false) }
        }
        if (!enableScanFallback) {
            stopScanBurst()
        }

        // Clean up devices no longer in target set
        val stale = (gattSessions.keys + probeStartedMs.keys + latestReadings.keys)
            .filter { !mergedTargets.containsKey(it) }
            .distinct()
        stale.forEach { clearDevice(it) }

        val now = System.currentTimeMillis()
        addedTargets.forEach { addr ->
            probeStartedMs[addr] = now
            gattFailCount.remove(addr)
            lastGattConnectAttemptMs.remove(addr)
            consecutiveEmptyScanBursts = 0
        }

        if (loopJob == null || !loopJob!!.isActive || intervalChanged || addedTargets.isNotEmpty()) {
            startLoop()
        }
    }

    fun registerDiscoveredBleAlias(primaryAddress: String, bleAliasMac: String) {
        val primary = primaryAddress.uppercase()
        val alias = bleAliasMac.uppercase()
        if (primary == alias) return
        discoveredAliases = discoveredAliases + (alias to primary)
    }

    fun injectExternalReading(address: String, rawRssi: Int, source: String) {
        if (rawRssi !in -120..-10) return
        recordSample(address.uppercase(), rawRssi, source)
    }

    @SuppressLint("MissingPermission")
    fun startNearbyBleDiscovery(
        durationMs: Long = 10_000L,
        onUpdate: (List<NearbyBleDevice>, Boolean) -> Unit
    ) {
        stopNearbyBleDiscovery()
        if (!SystemContextHelper.hasBluetoothPermissions(context) ||
            !BluetoothDeviceInspector.isBluetoothEnabled(context)
        ) {
            onUpdate(emptyList(), false)
            return
        }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: run {
            onUpdate(emptyList(), false)
            return
        }
        val scanner = manager.adapter?.bluetoothLeScanner ?: run {
            onUpdate(emptyList(), false)
            return
        }

        val discovered = ConcurrentHashMap<String, NearbyBleDevice>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val rssi = result.rssi
                if (rssi !in -98..-10) return
                val addr = result.device?.address?.uppercase() ?: return
                val rawName = runCatching {
                    result.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
                        ?: result.device?.name?.takeIf { it.isNotBlank() }
                }.getOrNull()?.trim()
                val vendor = detectManufacturerVendor(result)
                val displayName = rawName ?: "$vendor (${addr.takeLast(5)})"
                val mfgData = result.scanRecord?.manufacturerSpecificData
                val mfgId = if (mfgData != null && mfgData.size() > 0) mfgData.keyAt(0) else null
                val mfgPrefix = if (mfgData != null && mfgData.size() > 0) {
                    mfgData.valueAt(0)?.take(4)?.joinToString("") { b -> String.format("%02X", b) }.orEmpty()
                } else ""
                val svcUuid = result.scanRecord?.serviceUuids?.firstOrNull()?.uuid?.toString()?.uppercase()
                val svcData = result.scanRecord?.serviceData
                val svcDataInfo = if (!svcData.isNullOrEmpty()) {
                    svcData.entries.joinToString(",") { (u, bytes) ->
                        val shortUuid = u.uuid.toString().uppercase().substring(4, 8)
                        val hex = bytes?.take(8)?.joinToString("") { b -> String.format("%02X", b) }.orEmpty()
                        "$shortUuid:$hex"
                    }
                } else ""
                val richVendor = if (mfgId == null && svcDataInfo.isNotBlank()) {
                    "ServiceData(${svcDataInfo.take(18)})"
                } else {
                    vendor
                }
                discovered[addr] = NearbyBleDevice(
                    address = addr,
                    name = rawName ?: "$richVendor (${addr.takeLast(5)})",
                    rssiDbm = rssi,
                    vendorLabel = richVendor,
                    lastSeenMs = System.currentTimeMillis(),
                    manufacturerId = mfgId,
                    manufacturerHexPrefix = mfgPrefix,
                    serviceUuid = svcUuid
                )
                val sorted = discovered.values
                    .sortedByDescending { it.rssiDbm }
                    .take(25)
                onUpdate(sorted, true)
            }

            override fun onScanFailed(errorCode: Int) {
                onUpdate(discovered.values.sortedByDescending { it.rssiDbm }.take(25), false)
            }
        }

        activeNearbyCallback = cb
        nearbyScanner = scanner
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        onUpdate(emptyList(), true)
        runCatching { scanner.startScan(null, settings, cb) }.onFailure {
            onUpdate(emptyList(), false)
            return
        }

        nearbyScanJob = scope.launch {
            delay(durationMs)
            stopNearbyBleDiscovery()
            onUpdate(discovered.values.sortedByDescending { it.rssiDbm }.take(25), false)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopNearbyBleDiscovery() {
        nearbyScanJob?.cancel()
        nearbyScanJob = null
        val cb = activeNearbyCallback
        if (cb != null) {
            runCatching { nearbyScanner?.stopScan(cb) }
        }
        activeNearbyCallback = null
        nearbyScanner = null
    }

    fun forceReprobe(address: String? = null) {
        loopJob?.cancel()
        loopJob = null
        stopScanBurst()
        val now = System.currentTimeMillis()
        val keys = if (address != null) listOf(address.uppercase()) else targetDevices.keys.toList()
        keys.forEach { addr ->
            closeGatt(addr, disconnectFirst = false)
            gattFailCount.remove(addr)
            lastGattConnectAttemptMs.remove(addr)
            probeStartedMs[addr] = now
        }
        lastScanBurstMs = 0L
        consecutiveEmptyScanBursts = 0
        if (enabled && targetDevices.isNotEmpty()) {
            startLoop()
        }
    }

    fun getLatestReading(address: String): RssiReading? {
        val reading = latestReadings[address.uppercase()] ?: return null
        val maxAgeMs = (sampleIntervalSeconds * 1000L * 6).coerceAtLeast(25_000L)
        return if (System.currentTimeMillis() - reading.timestampMs <= maxAgeMs) reading else null
    }

    fun getProbeState(address: String): RssiProbeState {
        val key = address.uppercase()
        if (!enabled || !targetDevices.containsKey(key)) return RssiProbeState.IDLE
        if (getLatestReading(key) != null) return RssiProbeState.LIVE
        val now = System.currentTimeMillis()
        val started = probeStartedMs[key] ?: now
        // Stay steadily in UNAVAILABLE after initial probe window so quiet background retries
        // do not flicker the UI every few seconds; any live reading transitions immediately to LIVE.
        return if ((now - started) < INITIAL_PROBE_WINDOW_MS) {
            RssiProbeState.PROBING
        } else {
            RssiProbeState.UNAVAILABLE
        }
    }

    fun wasRecentInternalGattClose(address: String, windowMs: Long = 4_000L): Boolean {
        val closedAt = internalGattCloseMs[address.uppercase()] ?: return false
        return (System.currentTimeMillis() - closedAt) in 0L..windowMs
    }

    fun isInternalGattProbeEvent(address: String, windowMs: Long = 4_000L): Boolean {
        val normalized = address.uppercase()
        if (wasRecentInternalGattClose(normalized, windowMs)) return true
        if (gattConnecting[normalized] == true) return true
        return gattActualMac.entries.any { (targetAddr, actualMac) ->
            actualMac == normalized && gattConnecting[targetAddr] == true
        }
    }

    fun clearDevice(address: String) {
        val key = address.uppercase()
        closeGatt(key, disconnectFirst = false)
        gattFailCount.remove(key)
        lastGattConnectAttemptMs.remove(key)
        lastGattRssiSuccessMs.remove(key)
        probeStartedMs.remove(key)
        smoothers.remove(key)
        latestReadings.remove(key)
    }

    fun stopAll() {
        stopMonitoringOnly()
        stopNearbyBleDiscovery()
    }

    private fun stopMonitoringOnly() {
        loopJob?.cancel()
        loopJob = null
        stopScanBurst()
        gattSessions.keys.toList().forEach { closeGatt(it, disconnectFirst = false) }
        activeGattAttemptId.clear()
        gattConnected.clear()
        gattConnecting.clear()
        gattAttemptStartedMs.clear()
        gattFailCount.clear()
        gattReadFailCount.clear()
        lastGattConnectAttemptMs.clear()
        lastGattRssiSuccessMs.clear()
        probeStartedMs.clear()
        smoothers.clear()
        latestReadings.clear()
        consecutiveEmptyScanBursts = 0
    }

    private fun startLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            while (isActive && enabled) {
                val targets = targetDevices
                if (targets.isEmpty() || !SystemContextHelper.hasBluetoothPermissions(context) ||
                    !BluetoothDeviceInspector.isBluetoothEnabled(context)
                ) {
                    stopScanBurst()
                    delay(sampleIntervalSeconds * 1000L)
                    continue
                }

                var needsScanFallback = false
                val now = System.currentTimeMillis()
                val staleGattThresholdMs = (sampleIntervalSeconds * 1000L * 3).coerceAtLeast(8_000L)

                for ((addr, name) in targets) {
                    if (enableGattChannel && gattEligibleAddresses.contains(addr)) {
                        pollGattDevice(addr, name, now)
                    }
                    val last = latestReadings[addr]
                    val freshGatt = last != null &&
                        (last.source == "GATT" || last.source == "Shizuku底层") &&
                        (now - last.timestampMs) <= staleGattThresholdMs
                    if (!freshGatt) {
                        needsScanFallback = true
                    }
                }

                // Bound beacons need steady scanning; pure Classic watches back off on empty bursts
                val hasBeacons = beaconAddresses.isNotEmpty()
                val scanCooldownMs = if (hasBeacons) {
                    (sampleIntervalSeconds * 1000L * 2).coerceIn(6_500L, 12_000L)
                } else {
                    when (consecutiveEmptyScanBursts) {
                        0, 1 -> 7_500L
                        2 -> 15_000L
                        3 -> 30_000L
                        else -> 60_000L
                    }
                }
                if (needsScanFallback && enableScanFallback && !scanning && (now - lastScanBurstMs) >= scanCooldownMs) {
                    launchScanBurst(targets)
                }

                delay(sampleIntervalSeconds * 1000L)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun pollGattDevice(address: String, targetName: String, now: Long) {
        val existingGatt = gattSessions[address]
        if (existingGatt != null && gattConnected[address] == true) {
            // Detect zombie GATT connections where readRemoteRssi() returns true but onReadRemoteRssi never succeeds
            val lastSuccess = lastGattRssiSuccessMs[address] ?: now
            val zombieTimeoutMs = (sampleIntervalSeconds * 1000L * 6).coerceAtLeast(20_000L)
            if (now - lastSuccess > zombieTimeoutMs) {
                closeGatt(address, disconnectFirst = false)
                gattFailCount[address] = (gattFailCount[address] ?: 0) + 1
                return
            }

            val readStarted = runCatching { existingGatt.readRemoteRssi() }.getOrDefault(false)
            if (!readStarted) {
                val fails = (gattReadFailCount[address] ?: 0) + 1
                gattReadFailCount[address] = fails
                if (fails >= 3) {
                    closeGatt(address, disconnectFirst = false)
                    gattFailCount[address] = (gattFailCount[address] ?: 0) + 1
                }
            }
            return
        }

        // Wait up to 12 seconds for an in-flight direct GATT connection before timing out
        if (gattConnecting[address] == true) {
            val started = gattAttemptStartedMs[address] ?: 0L
            if (now - started < 12_000L) {
                return
            }
            closeGatt(address, disconnectFirst = false)
            gattFailCount[address] = (gattFailCount[address] ?: 0) + 1
        }

        // Exponential backoff prevents 15-second connect/disconnect thrashing on Classic-only wearables
        val failCount = gattFailCount[address] ?: 0
        val backoffMs = when (failCount) {
            0 -> 0L
            1 -> 20_000L
            2 -> 45_000L
            3 -> 120_000L
            else -> 300_000L
        }
        val lastAttempt = lastGattConnectAttemptMs[address] ?: 0L
        if (failCount > 0 && (now - lastAttempt) < backoffMs) {
            return
        }

        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = manager.adapter ?: return

        // Prefer an already-active GATT BluetoothDevice (including secondary/RPA MAC matching watch name)
        val activeGattDevice = BluetoothDeviceInspector.findConnectedGattDevice(
            context = context,
            targetAddress = address,
            targetName = targetName,
            excludedAddresses = knownOtherAddresses
        )
        val device = activeGattDevice
            ?: runCatching { adapter.getRemoteDevice(address) }.getOrNull()
            ?: return

        closeGatt(address, disconnectFirst = false)
        val attemptId = nextAttemptId.incrementAndGet()
        val actualMac = device.address?.uppercase() ?: address
        activeGattAttemptId[address] = attemptId
        gattActualMac[address] = actualMac
        lastGattConnectAttemptMs[address] = now
        gattAttemptStartedMs[address] = now
        gattConnecting[address] = true

        val callback = object : BluetoothGattCallback() {
            @SuppressLint("MissingPermission")
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                // Use attemptId instead of gattSessions reference so fast callbacks firing BEFORE
                // connectGatt() returns are never mistakenly rejected and closed!
                if (activeGattAttemptId[address] != attemptId) {
                    runCatching { gatt.close() }
                    return
                }
                gattSessions.putIfAbsent(address, gatt)
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    gattConnecting[address] = false
                    gattConnected[address] = true
                    gattFailCount[address] = 0
                    gattReadFailCount[address] = 0
                    lastGattRssiSuccessMs[address] = System.currentTimeMillis()
                    runCatching { gatt.readRemoteRssi() }
                } else {
                    val wasConnected = gattConnected.remove(address) == true
                    gattConnecting[address] = false
                    activeGattAttemptId.remove(address, attemptId)
                    gattSessions.remove(address, gatt)
                    gattActualMac.remove(address)
                    lastGattRssiSuccessMs.remove(address)
                    val closedAt = System.currentTimeMillis()
                    internalGattCloseMs[address] = closedAt
                    internalGattCloseMs[actualMac] = closedAt
                    runCatching { gatt.close() }
                    if (!wasConnected) {
                        gattFailCount[address] = (gattFailCount[address] ?: 0) + 1
                    }
                }
            }

            override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
                if (activeGattAttemptId[address] != attemptId) return
                if (status == BluetoothGatt.GATT_SUCCESS && rssi in -120..-10) {
                    gattReadFailCount[address] = 0
                    lastGattRssiSuccessMs[address] = System.currentTimeMillis()
                    recordSample(address, rssi, "GATT")
                } else {
                    val fails = (gattReadFailCount[address] ?: 0) + 1
                    gattReadFailCount[address] = fails
                    if (fails >= 3) {
                        closeGatt(address, disconnectFirst = false)
                        gattFailCount[address] = (gattFailCount[address] ?: 0) + 1
                    }
                }
            }
        }

        // autoConnect = false attaches immediately to an existing BLE link (e.g. Huawei Health GATT)
        // instead of passively waiting forever for advertisements that an already-connected watch does not emit.
        val transport = if (failCount == 1 && activeGattDevice == null) {
            BluetoothDevice.TRANSPORT_AUTO
        } else {
            BluetoothDevice.TRANSPORT_LE
        }

        runCatching {
            @Suppress("DEPRECATION")
            val gatt = device.connectGatt(context, false, callback, transport)
            if (gatt != null) {
                if (activeGattAttemptId[address] == attemptId) {
                    gattSessions[address] = gatt
                } else {
                    // Attempt was already cancelled or failed before connectGatt() returned
                    runCatching { gatt.close() }
                }
            } else {
                activeGattAttemptId.remove(address, attemptId)
                gattConnecting[address] = false
                gattActualMac.remove(address)
                gattFailCount[address] = failCount + 1
            }
        }.onFailure {
            activeGattAttemptId.remove(address, attemptId)
            gattConnecting[address] = false
            gattActualMac.remove(address)
            gattFailCount[address] = failCount + 1
        }
    }

    @SuppressLint("MissingPermission")
    private fun launchScanBurst(targets: Map<String, String>) {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val scanner = manager.adapter?.bluetoothLeScanner ?: return
        lastScanBurstMs = System.currentTimeMillis()
        scanBurstHadMatch = false
        scanning = true
        activeScanner = scanner

        // SCAN_MODE_BALANCED (2s window) catches advertisements reliably within a 3.2s burst,
        // unlike SCAN_MODE_LOW_POWER (512ms / 5120ms = 10% duty cycle) which missed almost all packets.
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
            .build()

        // Android 8.1+ silently blocks unfiltered BLE scans when the screen is off.
        val screenInteractive = SystemContextHelper.isScreenInteractive(context)
        val filters: List<ScanFilter>? = if (screenInteractive) {
            null
        } else {
            buildScreenOffScanFilters(targets).ifEmpty { null }
        }

        runCatching {
            scanner.startScan(filters, settings, scanCallback)
        }.onFailure {
            scanning = false
            activeScanner = null
            return
        }

        scanStopJob?.cancel()
        scanStopJob = scope.launch {
            delay(3_200L)
            if (!scanBurstHadMatch) {
                consecutiveEmptyScanBursts = (consecutiveEmptyScanBursts + 1).coerceAtMost(5)
            }
            stopScanBurst()
        }
    }

    private fun buildScreenOffScanFilters(targets: Map<String, String>): List<ScanFilter> {
        val filters = mutableListOf<ScanFilter>()
        var addedHuaweiMfg = false
        for ((addr, name) in targets) {
            if (BluetoothAdapter.checkBluetoothAddress(addr)) {
                runCatching {
                    filters.add(ScanFilter.Builder().setDeviceAddress(addr).build())
                }
            }
            val cleanName = name.trim()
            if (cleanName.isNotBlank()) {
                runCatching {
                    filters.add(ScanFilter.Builder().setDeviceName(cleanName).build())
                }
            }
            if (!addedHuaweiMfg && (cleanName.contains("HUAWEI", ignoreCase = true) || cleanName.contains("HONOR", ignoreCase = true))) {
                runCatching {
                    // Huawei BLE manufacturer ID (0x027D); scanCallback still strictly validates via RssiTargetMatcher
                    filters.add(ScanFilter.Builder().setManufacturerData(0x027D, byteArrayOf()).build())
                    addedHuaweiMfg = true
                }
            }
        }
        return filters
    }

    @SuppressLint("MissingPermission")
    private fun stopScanBurst() {
        scanStopJob?.cancel()
        scanStopJob = null
        if (!scanning) return
        scanning = false
        runCatching { activeScanner?.stopScan(scanCallback) }
        activeScanner = null
    }

    @SuppressLint("MissingPermission")
    private fun closeGatt(address: String, disconnectFirst: Boolean) {
        activeGattAttemptId.remove(address)
        val wasConnected = gattConnected.remove(address) == true
        gattConnecting.remove(address)
        gattAttemptStartedMs.remove(address)
        gattReadFailCount.remove(address)
        lastGattRssiSuccessMs.remove(address)
        val actualMac = gattActualMac.remove(address)
        val gatt = gattSessions.remove(address) ?: return
        val now = System.currentTimeMillis()
        internalGattCloseMs[address] = now
        if (actualMac != null) {
            internalGattCloseMs[actualMac] = now
        }
        runCatching {
            if (disconnectFirst && wasConnected) {
                gatt.disconnect()
            }
            gatt.close()
        }
    }

    private fun recordSample(address: String, rawRssi: Int, source: String) {
        val now = System.currentTimeMillis()
        val smoother = smoothers.computeIfAbsent(address) { RssiSmoother() }
        val smoothed = smoother.push(rawRssi, smoothingMode, now)
        val reading = RssiReading(
            address = address,
            smoothedDbm = smoothed,
            rawDbm = rawRssi,
            source = source,
            timestampMs = now
        )
        latestReadings[address] = reading
        onReading(reading)
    }

    private fun detectManufacturerVendor(result: ScanResult): String {
        val mfg = result.scanRecord?.manufacturerSpecificData ?: return "通用 BLE"
        for (i in 0 until mfg.size()) {
            when (mfg.keyAt(i)) {
                0x027D -> return "华为 / 荣耀"
                0x004C -> return "Apple"
                0x038F -> return "小米"
                0x0075 -> return "三星"
                0x00E0 -> return "Google"
                0x0087 -> return "Garmin"
                0x0157 -> return "华米 / Amazfit"
            }
        }
        return "通用 BLE"
    }

    companion object {
        private const val INITIAL_PROBE_WINDOW_MS = 14_000L
    }
}
