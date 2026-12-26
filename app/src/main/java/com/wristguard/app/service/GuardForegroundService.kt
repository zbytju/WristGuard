package com.wristguard.app.service

import android.annotation.SuppressLint
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.wristguard.app.WristGuardApp
import com.wristguard.app.data.BluetoothDeviceUiInfo
import com.wristguard.app.data.BoundBeaconUiInfo
import com.wristguard.app.data.CaseGuardPhase
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.GuardStateHolder
import com.wristguard.app.data.LogCategory
import com.wristguard.app.data.RssiAlarmAction
import com.wristguard.app.data.RssiProbeState
import com.wristguard.app.data.ShizukuStatus
import com.wristguard.app.engine.BluetoothDeviceInspector
import com.wristguard.app.engine.BluetoothRssiMonitor
import com.wristguard.app.engine.CaseSignalReading
import com.wristguard.app.engine.DisconnectDecision
import com.wristguard.app.engine.EarbudCaseDiffLogic
import com.wristguard.app.engine.EarbudCaseGuardManager
import com.wristguard.app.engine.GuardRuleEvaluator
import com.wristguard.app.engine.RssiAlarmStateTracker
import com.wristguard.app.engine.RssiEscalationPolicy
import com.wristguard.app.engine.RssiEvaluationOutcome
import com.wristguard.app.engine.RssiReading
import com.wristguard.app.engine.RssiTargetMatcher
import com.wristguard.app.engine.RssiWeakTrackerState
import com.wristguard.app.engine.SignificantMotionTracker
import com.wristguard.app.engine.SilentKeepAliveAudio
import com.wristguard.app.engine.SystemContextHelper
import com.wristguard.app.notification.GuardNotificationHelper
import com.wristguard.app.shizuku.ShizukuBluetoothManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

class GuardForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val app: WristGuardApp get() = WristGuardApp.instance

    @Volatile
    private var currentSettings: GuardSettings = GuardSettings()

    private val aclConnectedHint = ConcurrentHashMap<String, Long>()
    private val lastKnownConnected = ConcurrentHashMap<String, Boolean>()
    private val rssiTrackerStates = ConcurrentHashMap<String, RssiWeakTrackerState>()
    private val lastGentleWarningMs = ConcurrentHashMap<String, Long>()
    private val rssiSuppressedLogged = ConcurrentHashMap.newKeySet<String>()
    private val beaconLastSeenMs = ConcurrentHashMap<String, Long>()
    private val beaconLostTriggered = ConcurrentHashMap.newKeySet<String>()
    private val lastHandledLstoTimestamp = ConcurrentHashMap<String, String>()
    private val lastReconnectMs = ConcurrentHashMap<String, Long>()
    private val classicProbeInFlightAtMs = ConcurrentHashMap<String, Long>()
    private val classicProbeTimeouts = ConcurrentHashMap<String, Int>()
    private val hasSdpRepliedOnce = ConcurrentHashMap.newKeySet<String>()
    private val classicProbeRttMap = ConcurrentHashMap<String, Long>()
    private val lastClassicProbeAlertMs = ConcurrentHashMap<String, Long>()
    private val snapshotMutex = Mutex()

    @Volatile
    private var headsetProxy: BluetoothProfile? = null
    @Volatile
    private var a2dpProxy: BluetoothProfile? = null

    private var pollJob: Job? = null
    private var shizukuPollJob: Job? = null
    private var classicActiveProbeJob: Job? = null
    private var countdownJob: Job? = null
    private var delayedTestJob: Job? = null
    private var rssiEscalationJob: Job? = null
    private var caseGuardTickJob: Job? = null
    private val silentKeepAliveAudio = SilentKeepAliveAudio()
    private lateinit var rssiMonitor: BluetoothRssiMonitor
    private lateinit var shizukuManager: ShizukuBluetoothManager
    private lateinit var earbudCaseManager: EarbudCaseGuardManager
    private lateinit var significantMotionTracker: SignificantMotionTracker

    @Volatile
    private var activeCaseEarbudAddr: String? = null
    @Volatile
    private var activeCaseEarbudName: String? = null
    @Volatile
    private var caseEarbudConnectedAtMs: Long = 0L
    @Volatile
    private var caseSessionDismissed: Boolean = false
    @Volatile
    private var caseLastSeenMs: Long = 0L
    @Volatile
    private var caseLastStrongMs: Long = 0L
    @Volatile
    private var caseSmoothedRssi: Int? = null
    @Volatile
    private var caseSignalSource: String? = null
    @Volatile
    private var caseMissingSinceMs: Long = 0L
    @Volatile
    private var caseLastAlertMs: Long = 0L
    @Volatile
    private var closedCaseSeenNear: Boolean = false
    @Volatile
    private var lastCasePhase: CaseGuardPhase = CaseGuardPhase.DISABLED
    private val caseTickLock = Any()

    private val dynamicReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val act = intent?.action ?: return
            when (act) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    val addr = device.address?.uppercase() ?: return
                    aclConnectedHint[addr] = System.currentTimeMillis()
                    val name = BluetoothDeviceInspector.resolveDeviceName(this@GuardForegroundService, device, currentSettings.watchedNames)
                    scope.launch { handleDeviceConnected(addr, name, "ACL 广播") }
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    val addr = device.address?.uppercase() ?: return
                    val transport = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, BluetoothDevice.TRANSPORT_AUTO)
                    } else {
                        BluetoothDevice.TRANSPORT_AUTO
                    }
                    // Ignore LE ACL teardown triggered by our own RSSI GATT probe (including in-flight probe failures)
                    // while the watch remains connected via Classic BR/EDR or another active channel
                    if (::rssiMonitor.isInitialized &&
                        rssiMonitor.isInternalGattProbeEvent(addr) &&
                        transport != BluetoothDevice.TRANSPORT_BREDR &&
                        BluetoothDeviceInspector.isDeviceStillConnected(
                            this@GuardForegroundService,
                            addr,
                            getProfileConnectedAddresses()
                        )
                    ) {
                        return
                    }
                    val name = BluetoothDeviceInspector.resolveDeviceName(this@GuardForegroundService, device, currentSettings.watchedNames)
                    scope.launch { handleDeviceDisconnected(addr, name, "蓝牙 ACL 连接断开") }
                }

                BluetoothDevice.ACTION_ACL_DISCONNECT_REQUESTED -> {
                    if (currentSettings.enableClassicFastProbe) {
                        val device = extractBluetoothDevice(intent) ?: return
                        val addr = device.address?.uppercase() ?: return
                        val isWatched = currentSettings.monitorAllDevices ||
                            currentSettings.watchedAddresses.any { it.equals(addr, ignoreCase = true) }
                        if (isWatched) {
                            scope.launch {
                                delay(400L)
                                refreshSnapshot(triggerDisconnectDiff = true)
                            }
                        }
                    }
                }

                BluetoothDevice.ACTION_UUID -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    val addr = device.address?.uppercase() ?: return
                    val startedAt = classicProbeInFlightAtMs.remove(addr) ?: return
                    val rttMs = (System.currentTimeMillis() - startedAt).coerceIn(1L, 15_000L)
                    hasSdpRepliedOnce.add(addr)
                    classicProbeTimeouts[addr] = 0
                    classicProbeRttMap[addr] = rttMs
                    GuardStateHolder.update { it.copy(classicProbeRttMs = classicProbeRttMap.toMap()) }
                }

                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    val addr = device.address?.uppercase() ?: return
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    val name = BluetoothDeviceInspector.resolveDeviceName(this@GuardForegroundService, device, currentSettings.watchedNames)
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        aclConnectedHint[addr] = System.currentTimeMillis()
                        scope.launch { handleDeviceConnected(addr, name, "音频配置连接") }
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        scope.launch { handleDeviceDisconnected(addr, name, "蓝牙配置连接断开") }
                    }
                }

                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) {
                        aclConnectedHint.clear()
                        if (currentSettings.ignoreManualBluetoothOff) {
                            cancelCountdown("手机蓝牙已关闭")
                        }
                    }
                    scope.launch { refreshSnapshot(triggerDisconnectDiff = false) }
                }

                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_SCREEN_OFF,
                Intent.ACTION_USER_PRESENT,
                Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED,
                Intent.ACTION_AIRPLANE_MODE_CHANGED -> {
                    scope.launch { refreshSnapshot(triggerDisconnectDiff = false) }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        GuardStateHolder.update { it.copy(serviceRunning = true, lastHeartbeatMs = System.currentTimeMillis()) }

        rssiMonitor = BluetoothRssiMonitor(this) { reading ->
            scope.launch { handleRssiReading(reading) }
        }
        shizukuManager = ShizukuBluetoothManager(this) { status ->
            GuardStateHolder.update { it.copy(shizukuStatus = status) }
        }
        shizukuManager.registerListeners()
        significantMotionTracker = SignificantMotionTracker(this)

        earbudCaseManager = EarbudCaseGuardManager(
            context = this,
            onCaseReading = { reading -> scope.launch { handleCaseSignalReading(reading) } },
            onProbeUpdate = { upd ->
                GuardStateHolder.update { st ->
                    st.copy(
                        caseGuard = st.caseGuard.copy(
                            probeStep = upd.step,
                            probeRemainingSec = upd.remainingSec,
                            probeNearPacketTotal = upd.nearPacketTotal,
                            probeFarPacketTotal = upd.farPacketTotal,
                            probeSummary = upd.summary,
                            probeCandidates = upd.candidates
                        )
                    )
                }
            }
        )

        promoteToForeground()
        bindBluetoothProfileProxies()
        registerDynamicReceivers()

        scope.launch {
            app.settingsRepository.settingsFlow.collectLatest { settings ->
                val effectivePollSec = effectivePollIntervalSeconds(settings)
                val pollChanged = effectivePollIntervalSeconds(currentSettings) != effectivePollSec
                val shizukuToggleChanged = currentSettings.enableRssiShizukuChannel != settings.enableRssiShizukuChannel ||
                    currentSettings.enableRssiMonitor != settings.enableRssiMonitor
                currentSettings = settings

                KeepAliveWatchdog.scheduleAll(this@GuardForegroundService, settings)
                syncSilentAudioState(settings)

                if (settings.enableRssiShizukuChannel && settings.enableRssiMonitor) {
                    shizukuManager.bindIfAuthorized()
                    if (shizukuPollJob == null || !shizukuPollJob!!.isActive || shizukuToggleChanged) {
                        startShizukuPollingLoop()
                    }
                } else {
                    shizukuPollJob?.cancel()
                    shizukuPollJob = null
                    shizukuManager.unbind()
                }

                if (settings.enableClassicFastProbe) {
                    if (classicActiveProbeJob == null || !classicActiveProbeJob!!.isActive || pollChanged) {
                        startClassicActiveProbeLoop()
                    }
                } else {
                    classicActiveProbeJob?.cancel()
                    classicActiveProbeJob = null
                    classicProbeInFlightAtMs.clear()
                    classicProbeTimeouts.clear()
                    classicProbeRttMap.clear()
                    GuardStateHolder.update { it.copy(classicProbeRttMs = emptyMap()) }
                }

                if (!settings.isArmed || settings.isSnoozed() || !settings.enableRssiMonitor) {
                    rssiTrackerStates.clear()
                    rssiSuppressedLogged.clear()
                    cancelRssiWarning()
                } else {
                    val warnAddr = GuardStateHolder.state.value.rssiWarningDeviceAddress?.uppercase()
                    val watchedOrBeacon = warnAddr != null && (
                        settings.monitorAllDevices ||
                            settings.watchedAddresses.any { it.equals(warnAddr, ignoreCase = true) } ||
                            settings.rssiBeaconAddresses.any { it.equals(warnAddr, ignoreCase = true) }
                        )
                    if (warnAddr != null && !watchedOrBeacon) {
                        rssiTrackerStates.remove(warnAddr)
                        rssiSuppressedLogged.remove(warnAddr)
                        cancelRssiWarning()
                    }
                }
                if (!settings.isArmed || settings.isSnoozed()) {
                    cancelCountdown("警戒状态变更")
                }

                refreshSnapshot(triggerDisconnectDiff = false)
                if (pollJob == null || pollChanged) {
                    restartPollingLoop(effectivePollSec)
                }
            }
        }

        app.eventLogRepository.add(LogCategory.KEEPALIVE, "后台守护服务已启动", "常驻通知栏与实时蓝牙监听就绪")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteToForeground()
        GuardStateHolder.update { it.copy(serviceRunning = true, lastHeartbeatMs = System.currentTimeMillis()) }

        when (intent?.action) {
            CMD_REFRESH -> scope.launch { refreshSnapshot(triggerDisconnectDiff = false) }
            CMD_REPROBE_RSSI -> {
                if (::rssiMonitor.isInitialized) {
                    rssiMonitor.forceReprobe()
                }
                scope.launch { refreshSnapshot(triggerDisconnectDiff = false) }
            }
            CMD_START_NEARBY_BLE_SCAN -> {
                if (::rssiMonitor.isInitialized) {
                    rssiMonitor.startNearbyBleDiscovery(durationMs = 12_000L) { list, scanning ->
                        GuardStateHolder.update {
                            it.copy(nearbyBleDevices = list, isScanningNearbyBle = scanning)
                        }
                    }
                }
            }
            CMD_STOP_NEARBY_BLE_SCAN -> {
                if (::rssiMonitor.isInitialized) {
                    rssiMonitor.stopNearbyBleDiscovery()
                }
                GuardStateHolder.update { it.copy(isScanningNearbyBle = false) }
            }
            CMD_RUN_SHIZUKU_DIAGNOSTIC -> {
                scope.launch { runShizukuAnalysisOnce(logToEvents = true) }
            }
            CMD_REQUEST_SHIZUKU_BIND -> {
                if (::shizukuManager.isInitialized) {
                    shizukuManager.bindIfAuthorized()
                    GuardStateHolder.update { it.copy(shizukuStatus = shizukuManager.currentStatus()) }
                }
            }
            CMD_HEARTBEAT -> {
                GuardStateHolder.update { it.copy(lastHeartbeatMs = System.currentTimeMillis()) }
                scope.launch { refreshSnapshot(triggerDisconnectDiff = true) }
            }
            CMD_CANCEL_COUNTDOWN -> cancelCountdown("用户手动取消")
            CMD_TEST_ALARM_NOW -> {
                scope.launch {
                    val settings = app.settingsRepository.getCurrentSettings()
                    silentKeepAliveAudio.stop()
                    app.alarmEngine.triggerAlarm(
                        deviceAddress = "TEST:00:00:00:00:01",
                        deviceName = "测试警报（模拟手表断连）",
                        reason = "您手动触发了全套警报演练",
                        settings = settings,
                        isTest = true
                    )
                    updateNotification()
                }
            }
            CMD_TEST_ALARM_DELAYED -> {
                val delaySec = intent.getIntExtra(EXTRA_DELAY_SECONDS, 5).coerceIn(1, 30)
                startDelayedLockScreenTest(delaySec)
            }
            CMD_COMPANION_APPEARED -> {
                val addr = intent.getStringExtra(EXTRA_DEVICE_ADDRESS)?.uppercase()
                if (!addr.isNullOrBlank()) {
                    val name = currentSettings.watchedNames[addr] ?: "伴随设备 ($addr)"
                    scope.launch { handleDeviceConnected(addr, name, "CompanionDevice 硬件唤醒") }
                }
            }
            CMD_COMPANION_DISAPPEARED -> {
                val addr = intent.getStringExtra(EXTRA_DEVICE_ADDRESS)?.uppercase()
                if (!addr.isNullOrBlank()) {
                    val name = currentSettings.watchedNames[addr] ?: "伴随设备 ($addr)"
                    scope.launch { handleDeviceDisconnected(addr, name, "CompanionDevice 硬件断连信号") }
                }
            }
            CMD_CASE_PROBE_START_NEAR -> {
                if (::earbudCaseManager.isInitialized) {
                    app.eventLogRepository.add(LogCategory.CASE_GUARD, "启动耳机盒 BLE 差分探针 · 第一步（近场采样）")
                    earbudCaseManager.startNearProbe(durationSeconds = 10)
                }
            }
            CMD_CASE_PROBE_START_FAR -> {
                if (::earbudCaseManager.isInitialized) {
                    app.eventLogRepository.add(LogCategory.CASE_GUARD, "启动耳机盒 BLE 差分探针 · 第二步（远场对照）")
                    val excluded = currentSettings.caseTriggerEarbudAddresses + currentSettings.watchedAddresses
                    earbudCaseManager.startFarProbe(excludedEarbudAddresses = excluded, durationSeconds = 10)
                }
            }
            CMD_CASE_PROBE_RESET -> {
                if (::earbudCaseManager.isInitialized) {
                    earbudCaseManager.resetProbe()
                }
            }
            CMD_DISMISS_CASE_SESSION -> {
                caseSessionDismissed = true
                app.alarmEngine.stopEarbudCaseReminder(cancelNotification = true)
                scope.launch { evaluateEarbudCaseTickNow() }
            }
            CMD_TEST_CASE_ALERT -> {
                scope.launch {
                    val settings = app.settingsRepository.getCurrentSettings()
                    app.alarmEngine.triggerEarbudCaseReminder(
                        earbudName = activeCaseEarbudName ?: "蓝牙耳机",
                        detail = "这是一次耳机盒遗落语音提醒试听（蓝牙耳机内播报，不外放）",
                        settings = settings,
                        isTest = true
                    )
                }
            }
            CMD_TEST_CLOSED_CASE_ALERT -> {
                scope.launch {
                    val settings = app.settingsRepository.getCurrentSettings()
                    app.alarmEngine.triggerClosedCaseReminder(
                        detail = "这是一次合盖整盒防丢手机端提醒试听",
                        settings = settings,
                        isTest = true
                    )
                }
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Attempt immediate self-revival if swiped from recents on OEM ROMs
        app.eventLogRepository.add(LogCategory.KEEPALIVE, "检测到最近任务划掉", "已触发守护闹钟确保服务留存")
        KeepAliveWatchdog.scheduleNextAlarmWatchdog(this, 5)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        silentKeepAliveAudio.stop()
        if (::rssiMonitor.isInitialized) {
            rssiMonitor.stopAll()
        }
        if (::shizukuManager.isInitialized) {
            shizukuManager.unregisterAndUnbind()
        }
        if (::earbudCaseManager.isInitialized) {
            earbudCaseManager.stopAll()
        }
        if (::significantMotionTracker.isInitialized) {
            significantMotionTracker.stop()
        }
        pollJob?.cancel()
        shizukuPollJob?.cancel()
        classicActiveProbeJob?.cancel()
        countdownJob?.cancel()
        delayedTestJob?.cancel()
        rssiEscalationJob?.cancel()
        caseGuardTickJob?.cancel()
        runCatching { unregisterReceiver(dynamicReceiver) }
        releaseBluetoothProfileProxies()
        GuardStateHolder.update { it.copy(serviceRunning = false) }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground() {
        val notif = GuardNotificationHelper.buildPersistentNotification(
            this,
            currentSettings,
            GuardStateHolder.state.value
        )
        val hasBt = SystemContextHelper.hasBluetoothPermissions(this)
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (hasBt) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }

        runCatching {
            ServiceCompat.startForeground(
                this,
                GuardNotificationHelper.NOTIF_ID_PERSISTENT,
                notif,
                serviceType
            )
        }.onFailure {
            runCatching {
                startForeground(GuardNotificationHelper.NOTIF_ID_PERSISTENT, notif)
            }
        }
    }

    private fun registerDynamicReceivers() {
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECT_REQUESTED)
            addAction(BluetoothDevice.ACTION_UUID)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(this, dynamicReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    private fun restartPollingLoop(intervalSeconds: Int) {
        pollJob?.cancel()
        pollJob = scope.launch {
            val delayMs = intervalSeconds.coerceIn(2, 15) * 1000L
            while (isActive) {
                refreshSnapshot(triggerDisconnectDiff = true)
                syncSilentAudioState(currentSettings)
                delay(delayMs)
            }
        }
    }

    private suspend fun refreshSnapshot(triggerDisconnectDiff: Boolean) {
        val disconnectTransitions = mutableListOf<Pair<String, String>>()
        val reconnectTransitions = mutableListOf<Pair<String, String>>()

        snapshotMutex.withLock {
            val settings = currentSettings
            val btEnabled = BluetoothDeviceInspector.isBluetoothEnabled(this)
            val profileConnected = getProfileConnectedAddresses()
            val nowMs = System.currentTimeMillis()
            val rawDevices = BluetoothDeviceInspector.inspectDevices(
                context = this,
                settings = settings,
                aclConnectedHint = aclConnectedHint,
                profileConnectedHint = profileConnected,
                nowMs = nowMs
            )

            // Prune expired ACL hints for devices confirmed disconnected
            rawDevices.filter { !it.isConnected }.forEach { d ->
                aclConnectedHint.remove(d.address)
            }

            // Sync dual-channel RSSI monitor BEFORE reading probe states so newly watched devices report PROBING immediately
            val beaconTargets = if (settings.enableRssiMonitor && btEnabled) {
                settings.rssiBeaconAddresses
                    .map { it.uppercase() }
                    .associateWith { addr -> settings.rssiBeaconNames[addr] ?: "BLE 信标 ($addr)" }
            } else {
                emptyMap()
            }
            if (::rssiMonitor.isInitialized) {
                val rssiTargets = if (settings.enableRssiMonitor && btEnabled) {
                    rawDevices
                        .filter { (settings.monitorAllDevices || it.isWatched) && it.isConnected }
                        .associate { it.address to it.name }
                } else {
                    emptyMap()
                }
                val combinedTargetAddrs = rssiTargets.keys + beaconTargets.keys
                val otherKnownAddresses = rawDevices
                    .filter { d ->
                        if (combinedTargetAddrs.contains(d.address)) return@filter false
                        if (d.isBonded) return@filter true
                        RssiTargetMatcher.matchTarget(
                            advAddress = null,
                            advName = d.name,
                            targets = rssiTargets
                        ) == null
                    }
                    .map { it.address }
                    .toSet()
                rssiMonitor.configure(
                    enabled = settings.enableRssiMonitor && btEnabled,
                    targets = rssiTargets,
                    beaconTargets = beaconTargets,
                    knownOtherAddresses = otherKnownAddresses,
                    sampleIntervalSeconds = settings.rssiSampleIntervalSeconds,
                    smoothingMode = settings.rssiSmoothingMode,
                    enableGattChannel = settings.enableRssiGattChannel,
                    enableScanFallback = settings.rssiEnableScanFallback
                )
            }

            // Cache friendly names for watched devices
            rawDevices.filter { it.isWatched && it.name.isNotBlank() }.forEach { d ->
                if (settings.watchedNames[d.address] != d.name) {
                    app.settingsRepository.cacheWatchedName(d.address, d.name)
                }
            }

            // Detect silent BLE/ACL disconnects via state transition (true -> false)
            for (d in rawDevices) {
                val prev = lastKnownConnected[d.address]
                lastKnownConnected[d.address] = d.isConnected
                if (triggerDisconnectDiff && prev == true && !d.isConnected) {
                    disconnectTransitions.add(d.address to d.name)
                } else if (prev == false && d.isConnected) {
                    reconnectTransitions.add(d.address to d.name)
                }
            }

            val suppression = GuardRuleEvaluator.currentEnvironmentSuppression(this, settings)
            val wifiSsid = SystemContextHelper.getCurrentWifiSsid(this)
            val charging = SystemContextHelper.isCharging(this)
            val locked = SystemContextHelper.isScreenLocked(this)
            val companionAddrs = SystemContextHelper.getCompanionAssociatedAddresses(this)

            // Read latest RSSI right before publishing state so we don't clobber fresh callbacks
            val devices = rawDevices.map { d ->
                val r = if (::rssiMonitor.isInitialized && d.isConnected) rssiMonitor.getLatestReading(d.address) else null
                val probeState = if (::rssiMonitor.isInitialized && d.isConnected) {
                    rssiMonitor.getProbeState(d.address)
                } else {
                    RssiProbeState.IDLE
                }
                d.copy(
                    rssiDbm = r?.smoothedDbm,
                    rssiSource = r?.source,
                    rssiProbeState = probeState
                )
            }
            val boundBeaconList = settings.rssiBeaconAddresses
                .map { it.uppercase() }
                .sorted()
                .map { addr ->
                    val r = if (::rssiMonitor.isInitialized) rssiMonitor.getLatestReading(addr) else null
                    val lastSeen = r?.timestampMs ?: beaconLastSeenMs[addr] ?: 0L
                    val active = r != null && (nowMs - r.timestampMs) <= (settings.beaconLostTimeoutSeconds * 1000L)
                    BoundBeaconUiInfo(
                        address = addr,
                        name = settings.rssiBeaconNames[addr] ?: "BLE 信标 ($addr)",
                        rssiDbm = r?.smoothedDbm,
                        rssiSource = r?.source,
                        lastSeenMs = lastSeen,
                        isActive = active
                    )
                }

            val watchedDevices = if (settings.monitorAllDevices) devices else devices.filter { it.isWatched }
            val connectedWatched = watchedDevices.count { it.isConnected }

            GuardStateHolder.update {
                it.copy(
                    serviceRunning = true,
                    isBluetoothEnabled = btEnabled,
                    knownDevices = devices,
                    boundBeacons = boundBeaconList,
                    connectedWatchedCount = connectedWatched,
                    totalWatchedCount = watchedDevices.size,
                    suppressionStatus = suppression,
                    currentWifiSsid = wifiSsid,
                    isCharging = charging,
                    isScreenLocked = locked,
                    lastHeartbeatMs = System.currentTimeMillis(),
                    companionAssociatedAddresses = companionAddrs,
                    shizukuStatus = if (::shizukuManager.isInitialized) shizukuManager.currentStatus() else ShizukuStatus.NOT_INSTALLED
                )
            }
            updateNotification()
        }

        // Sync Earbud Charging-Case Guard (zero-power when trigger earbuds are disconnected)
        syncEarbudCaseFromSnapshot()

        // Check bound BLE beacons for signal-loss timeout
        checkBoundBeaconTimeouts()

        // Dispatch disconnect/reconnect handlers outside snapshotMutex to prevent re-entrant deadlocks
        for ((addr, name) in disconnectTransitions) {
            handleDeviceDisconnected(addr, name, "轮询检测到蓝牙连接已断开")
        }
        for ((addr, name) in reconnectTransitions) {
            handleDeviceConnected(addr, name, "轮询检测到重连")
        }
    }

    private suspend fun handleDeviceConnected(address: String, name: String, source: String) {
        val normalized = address.uppercase()
        lastKnownConnected[normalized] = true
        lastReconnectMs[normalized] = System.currentTimeMillis()
        classicProbeTimeouts.remove(normalized)
        classicProbeInFlightAtMs.remove(normalized)
        val settings = currentSettings

        val isWatched = settings.monitorAllDevices || settings.watchedAddresses.contains(normalized)
        if (!isWatched) {
            refreshSnapshot(triggerDisconnectDiff = false)
            return
        }

        app.eventLogRepository.add(LogCategory.CONNECTION, "设备已连接：$name", "$normalized · 来源：$source")

        // Cancel grace period countdown if this device reconnected
        val runtime = GuardStateHolder.state.value
        if (runtime.countdownDeviceAddress.equals(normalized, ignoreCase = true)) {
            cancelCountdown("$name 在防抖期内重连成功")
            app.eventLogRepository.add(LogCategory.CONNECTION, "防抖期内重连，已自动取消报警", name)
            app.alarmEngine.playReconnectConfirmation(settings)
        }

        // Auto-stop active alarm if this watched device reconnected
        if (settings.autoStopOnReconnect &&
            app.alarmEngine.isAlarmActive() &&
            !runtime.isTestAlarm &&
            runtime.activeAlarmDeviceAddress.equals(normalized, ignoreCase = true)
        ) {
            app.alarmEngine.stopAlarm(manualDismiss = false, reason = "$name 已重新连接")
            app.alarmEngine.playReconnectConfirmation(settings)
        }

        refreshSnapshot(triggerDisconnectDiff = false)
    }

    private suspend fun handleDeviceDisconnected(address: String, name: String, source: String) {
        val normalized = address.uppercase()
        val settings = currentSettings
        val isWatched = settings.monitorAllDevices || settings.watchedAddresses.contains(normalized)
        if (!isWatched) {
            if (!BluetoothDeviceInspector.isDeviceStillConnected(this, normalized, getProfileConnectedAddresses())) {
                aclConnectedHint.remove(normalized)
                lastKnownConnected[normalized] = false
            }
            refreshSnapshot(triggerDisconnectDiff = false)
            return
        }

        // Dual-mode safeguard (important for dual-mode smartwatches using both HFP + BLE)
        if (settings.requireAllChannelsDisconnected) {
            delay(650L)
            if (BluetoothDeviceInspector.isDeviceStillConnected(this, normalized, getProfileConnectedAddresses())) {
                lastKnownConnected[normalized] = true
                app.eventLogRepository.add(
                    LogCategory.SUPPRESSED,
                    "单通道抖动已忽略：$name",
                    "检测到另一蓝牙通道（BLE/HFP/ACL）仍保持在线"
                )
                refreshSnapshot(triggerDisconnectDiff = false)
                return
            }
        }

        aclConnectedHint.remove(normalized)
        lastKnownConnected[normalized] = false
        if (::rssiMonitor.isInitialized) {
            rssiMonitor.clearDevice(normalized)
        }
        rssiTrackerStates.remove(normalized)
        rssiSuppressedLogged.remove(normalized)
        if (GuardStateHolder.state.value.rssiWarningDeviceAddress.equals(normalized, ignoreCase = true)) {
            cancelRssiWarning()
        }
        app.eventLogRepository.add(LogCategory.CONNECTION, "监控设备断开：$name", "$normalized · $source")

        val btEnabled = BluetoothDeviceInspector.isBluetoothEnabled(this)
        when (
            val decision = GuardRuleEvaluator.evaluateDisconnect(
                context = this,
                settings = settings,
                lastDismissedAtMs = app.alarmEngine.lastManualDismissMs,
                bluetoothAdapterEnabled = btEnabled
            )
        ) {
            is DisconnectDecision.Suppress -> {
                app.eventLogRepository.add(LogCategory.SUPPRESSED, "已拦截警报：$name", decision.reason)
                refreshSnapshot(triggerDisconnectDiff = false)
            }
            is DisconnectDecision.GentleNotify -> {
                app.eventLogRepository.add(LogCategory.SUPPRESSED, "改为温和提醒：$name", decision.reason)
                GuardNotificationHelper.showGentleDisconnectNotification(this, name, decision.reason)
                refreshSnapshot(triggerDisconnectDiff = false)
            }
            DisconnectDecision.TriggerAlarm -> {
                if (app.alarmEngine.isAlarmActive()) return
                if (settings.gracePeriodSeconds <= 0) {
                    fireAlarmNow(normalized, name, source, settings)
                } else {
                    startGracePeriodCountdown(normalized, name, source, settings)
                }
            }
        }
    }

    private fun startGracePeriodCountdown(
        address: String,
        name: String,
        source: String,
        settings: GuardSettings
    ) {
        countdownJob?.cancel()
        countdownJob = scope.launch {
            for (sec in settings.gracePeriodSeconds downTo 1) {
                if (!isActive) return@launch
                // Check if reconnected mid-countdown
                if (BluetoothDeviceInspector.isDeviceStillConnected(
                        this@GuardForegroundService,
                        address,
                        getProfileConnectedAddresses()
                    )
                ) {
                    GuardStateHolder.update {
                        it.copy(countdownDeviceAddress = null, countdownDeviceName = null, countdownRemainingSec = 0)
                    }
                    app.eventLogRepository.add(LogCategory.CONNECTION, "防抖倒计时内已重连：$name", "警报自动取消")
                    updateNotification()
                    return@launch
                }
                GuardStateHolder.update {
                    it.copy(
                        countdownDeviceAddress = address,
                        countdownDeviceName = name,
                        countdownRemainingSec = sec
                    )
                }
                if (settings.showCountdownNotification) {
                    updateNotification()
                }
                delay(1000L)
            }

            // Final check before sounding max-volume alarm
            val latestSettings = app.settingsRepository.getCurrentSettings()
            val btEnabled = BluetoothDeviceInspector.isBluetoothEnabled(this@GuardForegroundService)
            if (BluetoothDeviceInspector.isDeviceStillConnected(
                    this@GuardForegroundService,
                    address,
                    getProfileConnectedAddresses()
                )
            ) {
                cancelCountdown("最终复检设备已重连")
                return@launch
            }
            when (
                val finalDecision = GuardRuleEvaluator.evaluateDisconnect(
                    context = this@GuardForegroundService,
                    settings = latestSettings,
                    lastDismissedAtMs = app.alarmEngine.lastManualDismissMs,
                    bluetoothAdapterEnabled = btEnabled
                )
            ) {
                is DisconnectDecision.Suppress -> {
                    cancelCountdown(finalDecision.reason)
                    app.eventLogRepository.add(LogCategory.SUPPRESSED, "倒计时结束但被规则拦截：$name", finalDecision.reason)
                }
                is DisconnectDecision.GentleNotify -> {
                    cancelCountdown(finalDecision.reason)
                    GuardNotificationHelper.showGentleDisconnectNotification(this@GuardForegroundService, name, finalDecision.reason)
                }
                DisconnectDecision.TriggerAlarm -> {
                    fireAlarmNow(address, name, "$source（防抖 ${latestSettings.gracePeriodSeconds} 秒未重连）", latestSettings)
                }
            }
        }
    }

    private fun fireAlarmNow(address: String, name: String, reason: String, settings: GuardSettings) {
        silentKeepAliveAudio.stop()
        app.alarmEngine.triggerAlarm(
            deviceAddress = address,
            deviceName = name,
            reason = reason,
            settings = settings,
            isTest = false
        )
        updateNotification()
    }

    private fun startDelayedLockScreenTest(delaySeconds: Int) {
        delayedTestJob?.cancel()
        delayedTestJob = scope.launch {
            app.eventLogRepository.add(LogCategory.SYSTEM, "已启动 ${delaySeconds} 秒锁屏模拟测试", "请立即按电源键锁屏体验效果")
            for (sec in delaySeconds downTo 1) {
                GuardStateHolder.update {
                    it.copy(
                        countdownDeviceAddress = "TEST:LOCK",
                        countdownDeviceName = "锁屏模拟测试（请锁屏）",
                        countdownRemainingSec = sec
                    )
                }
                updateNotification()
                delay(1000L)
            }
            val settings = app.settingsRepository.getCurrentSettings()
            silentKeepAliveAudio.stop()
            app.alarmEngine.triggerAlarm(
                deviceAddress = "TEST:LOCK",
                deviceName = "智能手表（模拟断连）",
                reason = "锁屏状态全音量防丢演练",
                settings = settings,
                isTest = true
            )
            updateNotification()
        }
    }

    private suspend fun handleRssiReading(reading: RssiReading) {
        val settings = currentSettings
        val addr = reading.address.uppercase()
        val now = System.currentTimeMillis()
        val isBoundBeacon = settings.rssiBeaconAddresses.any { it.equals(addr, ignoreCase = true) }

        // Ignore stale in-flight readings after a classic/GATT watched device has already disconnected
        if (!isBoundBeacon && lastKnownConnected[addr] == false) {
            return
        }

        if (isBoundBeacon) {
            beaconLastSeenMs[addr] = now
            val wasLost = beaconLostTriggered.remove(addr)
            if (wasLost) {
                val beaconName = settings.rssiBeaconNames[addr] ?: "BLE 信标 ($addr)"
                app.eventLogRepository.add(LogCategory.CONNECTION, "BLE 信标信号已恢复：$beaconName", "${reading.smoothedDbm} dBm")
                val rt = GuardStateHolder.state.value
                if (settings.autoStopOnReconnect &&
                    app.alarmEngine.isAlarmActive() &&
                    !rt.isTestAlarm &&
                    rt.activeAlarmDeviceAddress.equals(addr, ignoreCase = true)
                ) {
                    app.alarmEngine.stopAlarm(manualDismiss = false, reason = "$beaconName 信标信号已恢复")
                    app.alarmEngine.playReconnectConfirmation(settings)
                }
            }
        }

        // Immediately reflect live smoothed RSSI on UI device list & bound beacons
        GuardStateHolder.update { st ->
            val updatedList = st.knownDevices.map { d ->
                if (d.address.equals(addr, ignoreCase = true) && d.isConnected) {
                    d.copy(
                        rssiDbm = reading.smoothedDbm,
                        rssiSource = reading.source,
                        rssiProbeState = RssiProbeState.LIVE
                    )
                } else d
            }
            val updatedBeacons = st.boundBeacons.map { b ->
                if (b.address.equals(addr, ignoreCase = true)) {
                    b.copy(
                        rssiDbm = reading.smoothedDbm,
                        rssiSource = reading.source,
                        lastSeenMs = now,
                        isActive = true
                    )
                } else b
            }
            st.copy(knownDevices = updatedList, boundBeacons = updatedBeacons)
        }

        if (!settings.enableRssiMonitor || !settings.isArmed || settings.isSnoozed(now)) {
            updateNotification()
            return
        }

        val isWatched = settings.monitorAllDevices ||
            settings.watchedAddresses.any { it.equals(addr, ignoreCase = true) } ||
            isBoundBeacon
        if (!isWatched) return

        val deviceName = if (isBoundBeacon) {
            settings.rssiBeaconNames[addr] ?: "BLE 信标 ($addr)"
        } else {
            GuardStateHolder.state.value.knownDevices
                .firstOrNull { it.address.equals(addr, ignoreCase = true) }?.name
                ?: settings.watchedNames[addr]
                ?: "蓝牙设备 ($addr)"
        }

        val threshold = settings.rssiThresholdDbm
        val recoveryThreshold = (threshold + settings.rssiHysteresisDbm).coerceAtMost(-35)

        val prevTracker = rssiTrackerStates[addr] ?: RssiWeakTrackerState()
        val (nextTracker, outcome) = RssiAlarmStateTracker.evaluate(
            previous = prevTracker,
            smoothedDbm = reading.smoothedDbm,
            thresholdDbm = threshold,
            hysteresisDbm = settings.rssiHysteresisDbm,
            holdSeconds = settings.rssiHoldSeconds,
            sampleIntervalSeconds = settings.rssiSampleIntervalSeconds,
            nowMs = now,
            isScanFallback = (reading.source == "BLE扫描" || reading.source == "BLE信标")
        )
        rssiTrackerStates[addr] = nextTracker

        when (outcome) {
            is RssiEvaluationOutcome.Recovered -> {
                rssiSuppressedLogged.remove(addr)
                val runtime = GuardStateHolder.state.value

                if (runtime.rssiWarningDeviceAddress.equals(addr, ignoreCase = true)) {
                    cancelRssiWarning()
                    if (outcome.hadWarningOrDip) {
                        app.eventLogRepository.add(
                            LogCategory.CONNECTION,
                            "蓝牙信号已恢复安全强度：$deviceName",
                            "当前 ${reading.smoothedDbm} dBm（恢复线 ${recoveryThreshold} dBm）"
                        )
                    }
                }

                if (settings.rssiAutoStopOnRecovery &&
                    app.alarmEngine.isAlarmActive() &&
                    runtime.activeAlarmIsRssi &&
                    !runtime.isTestAlarm &&
                    runtime.activeAlarmDeviceAddress.equals(addr, ignoreCase = true)
                ) {
                    app.alarmEngine.stopAlarm(
                        manualDismiss = false,
                        reason = "信号已回升至 ${reading.smoothedDbm} dBm"
                    )
                    app.alarmEngine.playReconnectConfirmation(settings)
                }
                updateNotification()
                return
            }

            RssiEvaluationOutcome.Normal -> {
                rssiSuppressedLogged.remove(addr)
                if (GuardStateHolder.state.value.rssiWarningDeviceAddress.equals(addr, ignoreCase = true) &&
                    rssiEscalationJob?.isActive != true
                ) {
                    cancelRssiWarning()
                }
                updateNotification()
                return
            }

            RssiEvaluationOutcome.InHysteresisBand -> {
                updateNotification()
                return
            }

            is RssiEvaluationOutcome.Holding -> {
                GuardStateHolder.update {
                    it.copy(
                        rssiWarningDeviceAddress = addr,
                        rssiWarningDeviceName = deviceName,
                        rssiWarningDbm = reading.smoothedDbm,
                        rssiWarningStatusText = "信号偏弱 ${reading.smoothedDbm} dBm（持续 ${outcome.heldSeconds}/${outcome.requiredSeconds} 秒）"
                    )
                }
                updateNotification()
                return
            }

            RssiEvaluationOutcome.Triggered -> {
                // Held continuously below threshold -> evaluate rules
                if (settings.rssiRespectSuppressionRules) {
                    val decision = GuardRuleEvaluator.evaluateDisconnect(
                        context = this,
                        settings = settings,
                        lastDismissedAtMs = app.alarmEngine.lastManualDismissMs,
                        bluetoothAdapterEnabled = BluetoothDeviceInspector.isBluetoothEnabled(this)
                    )
                    when (decision) {
                        is DisconnectDecision.Suppress -> {
                            if (rssiSuppressedLogged.add(addr)) {
                                app.eventLogRepository.add(
                                    LogCategory.SUPPRESSED,
                                    "弱信号预警已拦截：$deviceName (${reading.smoothedDbm} dBm)",
                                    decision.reason
                                )
                            }
                            GuardStateHolder.update {
                                it.copy(
                                    rssiWarningDeviceAddress = addr,
                                    rssiWarningDeviceName = deviceName,
                                    rssiWarningDbm = reading.smoothedDbm,
                                    rssiWarningStatusText = "信号偏弱 ${reading.smoothedDbm} dBm（${decision.reason}）"
                                )
                            }
                            updateNotification()
                            return
                        }
                        is DisconnectDecision.GentleNotify -> {
                            triggerGentleRssiReminder(addr, deviceName, reading.smoothedDbm, settings, decision.reason)
                            return
                        }
                        DisconnectDecision.TriggerAlarm -> Unit
                    }
                }

                if (app.alarmEngine.isAlarmActive()) return

                val reason = "蓝牙信号持续弱于阈值（当前 ${reading.smoothedDbm} dBm < 阈值 ${threshold} dBm）"
                when (settings.rssiAlarmAction) {
                    RssiAlarmAction.FULL_ALARM -> {
                        rssiTrackerStates.remove(addr)
                        silentKeepAliveAudio.stop()
                        app.alarmEngine.triggerAlarm(
                            deviceAddress = addr,
                            deviceName = deviceName,
                            reason = reason,
                            settings = settings,
                            isTest = false,
                            isRssiTrigger = true
                        )
                        updateNotification()
                    }

                    RssiAlarmAction.GENTLE_WARNING -> {
                        triggerGentleRssiReminder(addr, deviceName, reading.smoothedDbm, settings, reason)
                    }

                    RssiAlarmAction.TWO_STAGE_ESCALATE -> {
                        if (rssiEscalationJob?.isActive == true) {
                            return
                        }
                        triggerGentleRssiReminder(
                            addr,
                            deviceName,
                            reading.smoothedDbm,
                            settings,
                            "阶段一温和预警：${settings.rssiEscalateAfterSeconds} 秒内未走近将升级全音量警报"
                        )
                        startRssiEscalationCountdown(addr, deviceName, settings)
                    }
                }
            }
        }
    }

    private fun triggerGentleRssiReminder(
        address: String,
        deviceName: String,
        dbm: Int,
        settings: GuardSettings,
        detail: String
    ) {
        val now = System.currentTimeMillis()
        val last = lastGentleWarningMs[address] ?: 0L
        GuardStateHolder.update {
            it.copy(
                rssiWarningDeviceAddress = address,
                rssiWarningDeviceName = deviceName,
                rssiWarningDbm = dbm,
                rssiWarningStatusText = "弱信号预警中（当前 $dbm dBm）"
            )
        }
        if (now - last >= 20_000L) {
            lastGentleWarningMs[address] = now
            app.eventLogRepository.add(LogCategory.ALARM, "弱信号温和预警：$deviceName ($dbm dBm)", detail)
            app.alarmEngine.playGentleRssiWarning(settings)
            GuardNotificationHelper.showGentleRssiNotification(this, "$deviceName ($dbm dBm)", detail)
        }
        updateNotification()
    }

    private fun startRssiEscalationCountdown(
        address: String,
        deviceName: String,
        settings: GuardSettings
    ) {
        val escalationStartedMs = System.currentTimeMillis()
        rssiEscalationJob?.cancel()
        rssiEscalationJob = scope.launch {
            val totalSec = settings.rssiEscalateAfterSeconds.coerceIn(3, 45)
            for (sec in totalSec downTo 1) {
                if (!isActive) return@launch
                val liveSettings = currentSettings
                val isBeacon = liveSettings.rssiBeaconAddresses.any { it.equals(address, ignoreCase = true) }
                val stillWatched = liveSettings.monitorAllDevices ||
                    liveSettings.watchedAddresses.any { it.equals(address, ignoreCase = true) } ||
                    isBeacon
                if (!liveSettings.isArmed ||
                    liveSettings.isSnoozed() ||
                    !liveSettings.enableRssiMonitor ||
                    liveSettings.rssiAlarmAction != RssiAlarmAction.TWO_STAGE_ESCALATE ||
                    !stillWatched
                ) {
                    rssiTrackerStates.remove(address)
                    cancelRssiWarning()
                    updateNotification()
                    return@launch
                }
                if (!isBeacon && !BluetoothDeviceInspector.isDeviceStillConnected(
                        this@GuardForegroundService,
                        address,
                        getProfileConnectedAddresses()
                    )
                ) {
                    rssiTrackerStates.remove(address)
                    cancelRssiWarning()
                    updateNotification()
                    return@launch
                }

                val nowMs = System.currentTimeMillis()
                val latest = rssiMonitor.getLatestReading(address)
                val isFresh = latest != null && RssiEscalationPolicy.isReadingFresh(
                    readingTimestampMs = latest.timestampMs,
                    nowMs = nowMs,
                    sampleIntervalSeconds = liveSettings.rssiSampleIntervalSeconds,
                    isScanFallback = (latest.source == "BLE扫描" || latest.source == "BLE信标")
                )
                // Never escalate blindly to full alarm if RSSI readings went stale/missing while device is still connected
                if (latest == null || !isFresh) {
                    rssiTrackerStates.remove(address)
                    cancelRssiWarning()
                    app.eventLogRepository.add(
                        LogCategory.SUPPRESSED,
                        "弱信号升级已取消：$deviceName",
                        "设备仍保持连接但 RSSI 读数中断或已过期，已避免误报"
                    )
                    updateNotification()
                    return@launch
                }

                val liveRecoveryThreshold = (liveSettings.rssiThresholdDbm + liveSettings.rssiHysteresisDbm).coerceAtMost(-35)
                if (latest.smoothedDbm >= liveRecoveryThreshold) {
                    rssiTrackerStates.remove(address)
                    cancelRssiWarning()
                    updateNotification()
                    return@launch
                }

                GuardStateHolder.update {
                    it.copy(
                        rssiWarningDeviceAddress = address,
                        rssiWarningDeviceName = deviceName,
                        rssiWarningDbm = latest.smoothedDbm,
                        rssiWarningStatusText = "弱信号预警（${latest.smoothedDbm} dBm），${sec} 秒后升级全音量警报"
                    )
                }
                updateNotification()
                delay(1000L)
            }

            val latestSettings = app.settingsRepository.getCurrentSettings()
            val isBeaconFinal = latestSettings.rssiBeaconAddresses.any { it.equals(address, ignoreCase = true) }
            val stillWatched = latestSettings.monitorAllDevices ||
                latestSettings.watchedAddresses.any { it.equals(address, ignoreCase = true) } ||
                isBeaconFinal
            if (!latestSettings.isArmed ||
                latestSettings.isSnoozed() ||
                !latestSettings.enableRssiMonitor ||
                latestSettings.rssiAlarmAction != RssiAlarmAction.TWO_STAGE_ESCALATE ||
                !stillWatched
            ) {
                rssiTrackerStates.remove(address)
                cancelRssiWarning()
                updateNotification()
                return@launch
            }
            if (!isBeaconFinal && !BluetoothDeviceInspector.isDeviceStillConnected(
                    this@GuardForegroundService,
                    address,
                    getProfileConnectedAddresses()
                )
            ) {
                rssiTrackerStates.remove(address)
                cancelRssiWarning()
                updateNotification()
                return@launch
            }

            val nowMs = System.currentTimeMillis()
            val latest = rssiMonitor.getLatestReading(address)
            val confirmedWeak = RssiEscalationPolicy.shouldEscalateAtCountdownEnd(
                reading = latest,
                escalationStartedMs = escalationStartedMs,
                nowMs = nowMs,
                thresholdDbm = latestSettings.rssiThresholdDbm,
                sampleIntervalSeconds = latestSettings.rssiSampleIntervalSeconds
            )
            if (latest == null || !confirmedWeak) {
                rssiTrackerStates.remove(address)
                cancelRssiWarning()
                app.eventLogRepository.add(
                    LogCategory.SUPPRESSED,
                    "弱信号升级已取消：$deviceName",
                    "倒计时期间未收到持续弱信号新读数，已避免误报"
                )
                updateNotification()
                return@launch
            }

            if (latestSettings.rssiRespectSuppressionRules) {
                val decision = GuardRuleEvaluator.evaluateDisconnect(
                    context = this@GuardForegroundService,
                    settings = latestSettings,
                    lastDismissedAtMs = app.alarmEngine.lastManualDismissMs,
                    bluetoothAdapterEnabled = BluetoothDeviceInspector.isBluetoothEnabled(this@GuardForegroundService)
                )
                if (decision !is DisconnectDecision.TriggerAlarm) {
                    cancelRssiWarning()
                    if (decision is DisconnectDecision.GentleNotify) {
                        GuardNotificationHelper.showGentleRssiNotification(
                            this@GuardForegroundService,
                            "$deviceName (${latest.smoothedDbm} dBm)",
                            decision.reason
                        )
                    }
                    updateNotification()
                    return@launch
                }
            }

            if (!app.alarmEngine.isAlarmActive()) {
                rssiTrackerStates.remove(address)
                silentKeepAliveAudio.stop()
                app.alarmEngine.triggerAlarm(
                    deviceAddress = address,
                    deviceName = deviceName,
                    reason = "蓝牙信号持续过弱未恢复（${latest.smoothedDbm} dBm < ${latestSettings.rssiThresholdDbm} dBm），已自动升级全音量警报",
                    settings = latestSettings,
                    isTest = false,
                    isRssiTrigger = true
                )
                updateNotification()
            }
        }
    }

    private fun effectivePollIntervalSeconds(settings: GuardSettings): Int {
        return if (settings.enableClassicFastProbe) {
            minOf(settings.pollIntervalSeconds, settings.classicProbeIntervalSeconds).coerceIn(2, 15)
        } else {
            settings.pollIntervalSeconds.coerceIn(2, 15)
        }
    }

    private fun startShizukuPollingLoop() {
        shizukuPollJob?.cancel()
        shizukuPollJob = scope.launch {
            while (isActive) {
                val settings = currentSettings
                if (settings.enableRssiShizukuChannel && settings.enableRssiMonitor) {
                    runShizukuAnalysisOnce(logToEvents = false)
                }
                // High-frequency 2s polling catches BT controller Approach LSTO BEFORE 20s LSTO disconnect
                val intervalMs = (settings.rssiSampleIntervalSeconds * 1000L).coerceIn(2_000L, 5_000L)
                delay(intervalMs)
            }
        }
    }

    private fun startClassicActiveProbeLoop() {
        classicActiveProbeJob?.cancel()
        classicActiveProbeJob = scope.launch {
            while (isActive) {
                val settings = currentSettings
                val intervalSec = settings.classicProbeIntervalSeconds.coerceIn(4, 12)
                if (settings.enableClassicFastProbe &&
                    settings.isArmed &&
                    !settings.isSnoozed() &&
                    BluetoothDeviceInspector.isBluetoothEnabled(this@GuardForegroundService) &&
                    SystemContextHelper.hasBluetoothPermissions(this@GuardForegroundService)
                ) {
                    runClassicActiveSdpProbeOnce(settings)
                }
                delay(intervalSec * 1000L)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runClassicActiveSdpProbeOnce(settings: GuardSettings) {
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter ?: return
        val targets = GuardStateHolder.state.value.knownDevices
            .filter { (settings.monitorAllDevices || it.isWatched) && it.isConnected && it.rssiDbm == null }
        if (targets.isEmpty()) return

        val now = System.currentTimeMillis()
        for (dev in targets) {
            val addr = dev.address.uppercase()
            // Check if previous in-flight SDP probe timed out (>4.2s with no ACTION_UUID response)
            val prevStarted = classicProbeInFlightAtMs[addr]
            if (prevStarted != null && now - prevStarted >= 4_200L) {
                classicProbeInFlightAtMs.remove(addr)
                val timeouts = (classicProbeTimeouts[addr] ?: 0) + 1
                classicProbeTimeouts[addr] = timeouts
                if (hasSdpRepliedOnce.contains(addr) && timeouts >= 2) {
                    handleClassicProbeTimeout(addr, dev.name, timeouts, settings)
                }
            }

            // Issue lightweight over-the-air SDP probe to wake link from SNIFF sleep and test live reachability
            if (!classicProbeInFlightAtMs.containsKey(addr)) {
                val remote = runCatching { adapter.getRemoteDevice(addr) }.getOrNull() ?: continue
                val started = runCatching { remote.fetchUuidsWithSdp() }.getOrDefault(false)
                if (started) {
                    classicProbeInFlightAtMs[addr] = System.currentTimeMillis()
                }
            }
        }
    }

    private fun handleClassicProbeTimeout(
        address: String,
        deviceName: String,
        consecutiveTimeouts: Int,
        settings: GuardSettings
    ) {
        if (!settings.isArmed || settings.isSnoozed() || app.alarmEngine.isAlarmActive()) return
        val now = System.currentTimeMillis()
        val lastAlert = lastClassicProbeAlertMs[address] ?: 0L
        if (now - lastAlert < 20_000L) return
        lastClassicProbeAlertMs[address] = now

        val btEnabled = BluetoothDeviceInspector.isBluetoothEnabled(this)
        val decision = if (settings.rssiRespectSuppressionRules) {
            GuardRuleEvaluator.evaluateDisconnect(
                context = this,
                settings = settings,
                lastDismissedAtMs = app.alarmEngine.lastManualDismissMs,
                bluetoothAdapterEnabled = btEnabled
            )
        } else {
            DisconnectDecision.TriggerAlarm
        }

        val reason = "经典蓝牙主动探活连续 $consecutiveTimeouts 次无响应（疑似走远/隔墙信号失联）"
        when (decision) {
            is DisconnectDecision.Suppress -> {
                app.eventLogRepository.add(LogCategory.SUPPRESSED, "经典探活预警已拦截：$deviceName", decision.reason)
                return
            }
            is DisconnectDecision.GentleNotify -> {
                triggerGentleRssiReminder(
                    address = address,
                    deviceName = deviceName,
                    dbm = settings.rssiThresholdDbm,
                    settings = settings,
                    detail = "$reason · ${decision.reason}"
                )
                return
            }
            DisconnectDecision.TriggerAlarm -> Unit
        }

        app.eventLogRepository.add(LogCategory.ALARM, "经典蓝牙主动探活超时预警：$deviceName", reason)
        when (settings.rssiAlarmAction) {
            RssiAlarmAction.FULL_ALARM -> {
                silentKeepAliveAudio.stop()
                app.alarmEngine.triggerAlarm(
                    deviceAddress = address,
                    deviceName = deviceName,
                    reason = reason,
                    settings = settings,
                    isTest = false,
                    isRssiTrigger = true
                )
                updateNotification()
            }
            RssiAlarmAction.GENTLE_WARNING,
            RssiAlarmAction.TWO_STAGE_ESCALATE -> {
                triggerGentleRssiReminder(
                    address = address,
                    deviceName = deviceName,
                    dbm = settings.rssiThresholdDbm,
                    settings = settings,
                    detail = "$reason（若继续走远彻底断连将立刻拉响全音量警报）"
                )
            }
        }
    }

    private suspend fun runShizukuAnalysisOnce(logToEvents: Boolean) {
        if (!::shizukuManager.isInitialized) return
        if (logToEvents) {
            GuardStateHolder.update {
                it.copy(
                    isRunningShizukuDiagnostic = true,
                    shizukuDiagnosticSummary = "正在通过 Shizuku 读取系统蓝牙底层栈..."
                )
            }
        }
        try {
            val status = shizukuManager.currentStatus()
            GuardStateHolder.update { it.copy(shizukuStatus = status) }
            if (status != ShizukuStatus.BOUND) {
                if (status == ShizukuStatus.AUTHORIZED) {
                    shizukuManager.bindIfAuthorized()
                }
                if (logToEvents) {
                    GuardStateHolder.update {
                        it.copy(shizukuDiagnosticSummary = "Shizuku 当前状态：${status.label}（请先点左侧「连接 Shizuku」授权）")
                    }
                }
                return
            }

            val settings = currentSettings
            val targets = GuardStateHolder.state.value.knownDevices
                .filter { (settings.monitorAllDevices || it.isWatched) && it.isConnected }
                .associate { it.address to it.name }
            if (targets.isEmpty()) {
                if (logToEvents) {
                    GuardStateHolder.update { it.copy(shizukuDiagnosticSummary = "当前没有已连接的监控设备可供诊断（请先在首页勾选手表）") }
                }
                return
            }

            val analysis = shizukuManager.analyzeTargets(targets, minBqrEventMs = lastReconnectMs.toMap())
            if (analysis == null) {
                if (logToEvents) {
                    GuardStateHolder.update {
                        it.copy(shizukuDiagnosticSummary = "读取蓝牙底层栈失败，请确认 Shizuku 后台服务仍在运行")
                    }
                }
                return
            }
            GuardStateHolder.update { it.copy(shizukuDiagnosticSummary = analysis.diagnosticSummary) }
            if (logToEvents) {
                app.eventLogRepository.add(LogCategory.SYSTEM, "Shizuku 蓝牙底层诊断完成", analysis.diagnosticSummary)
            }

            for ((addr, probe) in analysis.perTarget) {
                probe.discoveredBleAddresses.forEach { alias ->
                    if (::rssiMonitor.isInitialized) {
                        rssiMonitor.registerDiscoveredBleAlias(addr, alias)
                    }
                }
                if (probe.rssiDbm != null && ::rssiMonitor.isInitialized) {
                    rssiMonitor.injectExternalReading(addr, probe.rssiDbm, "Shizuku底层")
                }
                if (probe.approachLstoDetected && settings.enableShizukuLstoEarlyAlarm) {
                    handleShizukuApproachLsto(
                        address = addr,
                        deviceName = targets[addr] ?: settings.watchedNames[addr] ?: addr,
                        rssiDbm = probe.rssiDbm,
                        eventTimestamp = probe.approachLstoTimestamp,
                        settings = settings
                    )
                }
            }
        } finally {
            if (logToEvents) {
                GuardStateHolder.update { it.copy(isRunningShizukuDiagnostic = false) }
            }
        }
    }

    private fun handleShizukuApproachLsto(
        address: String,
        deviceName: String,
        rssiDbm: Int?,
        eventTimestamp: String?,
        settings: GuardSettings
    ) {
        if (!settings.isArmed || settings.isSnoozed()) return
        val eventKey = eventTimestamp ?: "${System.currentTimeMillis() / 15_000L}"
        val prevKey = lastHandledLstoTimestamp.put(address, eventKey)
        if (prevKey == eventKey) return

        val dbmText = rssiDbm?.let { "$it dBm" } ?: "信号极弱"
        val btEnabled = BluetoothDeviceInspector.isBluetoothEnabled(this)
        val decision = if (settings.rssiRespectSuppressionRules) {
            GuardRuleEvaluator.evaluateDisconnect(
                context = this,
                settings = settings,
                lastDismissedAtMs = app.alarmEngine.lastManualDismissMs,
                bluetoothAdapterEnabled = btEnabled
            )
        } else {
            DisconnectDecision.TriggerAlarm
        }

        when (decision) {
            is DisconnectDecision.Suppress -> {
                app.eventLogRepository.add(
                    LogCategory.SUPPRESSED,
                    "芯片 Approach LSTO 预警已拦截：$deviceName ($dbmText)",
                    decision.reason
                )
                return
            }
            is DisconnectDecision.GentleNotify -> {
                triggerGentleRssiReminder(
                    address = address,
                    deviceName = deviceName,
                    dbm = rssiDbm ?: settings.rssiThresholdDbm,
                    settings = settings,
                    detail = "蓝牙芯片预断连信号 (Approach LSTO · $dbmText) · ${decision.reason}"
                )
                return
            }
            DisconnectDecision.TriggerAlarm -> Unit
        }

        if (app.alarmEngine.isAlarmActive()) return

        val reason = "蓝牙芯片检测到即将超时断连（Approach LSTO · $dbmText）"
        app.eventLogRepository.add(LogCategory.ALARM, "触发 Shizuku Approach LSTO 提前预警：$deviceName", reason)
        when (settings.rssiAlarmAction) {
            RssiAlarmAction.FULL_ALARM -> {
                silentKeepAliveAudio.stop()
                app.alarmEngine.triggerAlarm(
                    deviceAddress = address,
                    deviceName = deviceName,
                    reason = reason,
                    settings = settings,
                    isTest = false,
                    isRssiTrigger = true
                )
                updateNotification()
            }
            RssiAlarmAction.GENTLE_WARNING,
            RssiAlarmAction.TWO_STAGE_ESCALATE -> {
                triggerGentleRssiReminder(
                    address = address,
                    deviceName = deviceName,
                    dbm = rssiDbm ?: settings.rssiThresholdDbm,
                    settings = settings,
                    detail = "$reason（若继续走远彻底断连将立刻拉响全音量警报）"
                )
            }
        }
    }

    private suspend fun checkBoundBeaconTimeouts() {
        val settings = currentSettings
        if (!settings.enableRssiMonitor || !settings.enableBeaconLostAlarm || !settings.isArmed || settings.isSnoozed()) {
            return
        }
        val now = System.currentTimeMillis()
        val timeoutMs = settings.beaconLostTimeoutSeconds.coerceIn(10, 60) * 1000L
        for (rawAddr in settings.rssiBeaconAddresses) {
            val addr = rawAddr.uppercase()
            val lastSeen = beaconLastSeenMs[addr] ?: continue
            if (now - lastSeen < timeoutMs) continue
            if (!beaconLostTriggered.add(addr)) continue

            val beaconName = settings.rssiBeaconNames[addr] ?: "BLE 信标 ($addr)"
            val btEnabled = BluetoothDeviceInspector.isBluetoothEnabled(this)
            val decision = if (settings.rssiRespectSuppressionRules) {
                GuardRuleEvaluator.evaluateDisconnect(
                    context = this,
                    settings = settings,
                    lastDismissedAtMs = app.alarmEngine.lastManualDismissMs,
                    bluetoothAdapterEnabled = btEnabled
                )
            } else {
                DisconnectDecision.TriggerAlarm
            }

            when (decision) {
                is DisconnectDecision.Suppress -> {
                    app.eventLogRepository.add(LogCategory.SUPPRESSED, "信标失联预警已拦截：$beaconName", decision.reason)
                }
                is DisconnectDecision.GentleNotify -> {
                    app.eventLogRepository.add(LogCategory.SUPPRESSED, "信标失联改为温和提醒：$beaconName", decision.reason)
                    GuardNotificationHelper.showGentleRssiNotification(this, "$beaconName 信号消失", decision.reason)
                }
                DisconnectDecision.TriggerAlarm -> {
                    if (!app.alarmEngine.isAlarmActive()) {
                        fireAlarmNow(addr, "$beaconName (BLE信标)", "连续 ${settings.beaconLostTimeoutSeconds} 秒未收到信标广播信号", settings)
                    }
                }
            }
        }
    }

    private fun cancelRssiWarning() {
        rssiEscalationJob?.cancel()
        rssiEscalationJob = null
        GuardStateHolder.update {
            it.copy(
                rssiWarningDeviceAddress = null,
                rssiWarningDeviceName = null,
                rssiWarningDbm = null,
                rssiWarningStatusText = null
            )
        }
    }

    private fun cancelCountdown(reason: String) {
        countdownJob?.cancel()
        countdownJob = null
        delayedTestJob?.cancel()
        delayedTestJob = null
        cancelRssiWarning()
        GuardStateHolder.update {
            it.copy(countdownDeviceAddress = null, countdownDeviceName = null, countdownRemainingSec = 0)
        }
        updateNotification()
    }

    private fun syncEarbudCaseFromSnapshot() {
        val settings = currentSettings
        val state = GuardStateHolder.state.value
        val triggerSet = settings.caseTriggerEarbudAddresses.map { it.uppercase() }.toSet()
        val connectedEarbud: BluetoothDeviceUiInfo? = if (state.isBluetoothEnabled && triggerSet.isNotEmpty()) {
            state.knownDevices.firstOrNull { d ->
                d.isConnected && triggerSet.contains(d.address.uppercase())
            }
        } else {
            null
        }

        val prevAddr = activeCaseEarbudAddr
        val nextAddr = if (settings.enableCaseGuard) connectedEarbud?.address?.uppercase() else null

        if (nextAddr != prevAddr) {
            if (nextAddr != null) {
                activeCaseEarbudAddr = nextAddr
                activeCaseEarbudName = connectedEarbud?.name ?: "蓝牙耳机"
                caseEarbudConnectedAtMs = System.currentTimeMillis()
                caseSessionDismissed = false
                caseMissingSinceMs = 0L
                caseLastAlertMs = 0L
                caseSmoothedRssi = null
                caseSignalSource = null
                caseLastSeenMs = 0L
                caseLastStrongMs = 0L
                closedCaseSeenNear = false
                if (::earbudCaseManager.isInitialized) {
                    earbudCaseManager.resetSessionSmoother()
                }
                app.eventLogRepository.add(
                    LogCategory.CASE_GUARD,
                    "耳机已连接，激活戴耳机查盒守护：${activeCaseEarbudName}",
                    "宽限期 ${settings.caseConnectGraceSeconds} 秒，开始探测耳机盒 BLE 信号"
                )
            } else {
                if (prevAddr != null) {
                    app.eventLogRepository.add(
                        LogCategory.CASE_GUARD,
                        if (settings.enableClosedCaseGuard) {
                            "耳机已断开，切换至合盖整盒防丢守护"
                        } else {
                            "耳机已断开，暂停耳机盒扫描（零耗电待机）"
                        },
                        activeCaseEarbudName ?: prevAddr
                    )
                }
                activeCaseEarbudAddr = null
                activeCaseEarbudName = null
                caseEarbudConnectedAtMs = 0L
                caseSessionDismissed = false
                caseMissingSinceMs = 0L
                caseLastAlertMs = 0L
                caseSmoothedRssi = null
                caseSignalSource = null
                caseLastSeenMs = 0L
                caseLastStrongMs = 0L
                closedCaseSeenNear = false
                if (::earbudCaseManager.isInitialized) {
                    earbudCaseManager.resetSessionSmoother()
                }
                GuardNotificationHelper.cancelEarbudCaseAlertNotification(this)
            }
        }

        val needsTickLoop = (activeCaseEarbudAddr != null && settings.enableCaseGuard) ||
            (activeCaseEarbudAddr == null && settings.enableClosedCaseGuard && state.isBluetoothEnabled)

        if (needsTickLoop) {
            if (caseGuardTickJob == null || !caseGuardTickJob!!.isActive) {
                startCaseGuardTickLoop()
            }
        } else {
            caseGuardTickJob?.cancel()
            caseGuardTickJob = null
            closedCaseSeenNear = false
            if (::earbudCaseManager.isInitialized) {
                earbudCaseManager.stopMonitoring()
            }
        }

        evaluateEarbudCaseTickNow()
    }

    private fun startCaseGuardTickLoop() {
        caseGuardTickJob?.cancel()
        caseGuardTickJob = scope.launch {
            while (isActive) {
                val s = currentSettings
                val inWearingMode = activeCaseEarbudAddr != null && s.enableCaseGuard
                val inClosedMode = activeCaseEarbudAddr == null && s.enableClosedCaseGuard
                if (!inWearingMode && !inClosedMode) break
                evaluateEarbudCaseTickNow()
                delay(if (inWearingMode) 1_000L else 2_000L)
            }
        }
    }

    private fun handleCaseSignalReading(reading: CaseSignalReading) {
        val settings = currentSettings
        val inClosedMode = activeCaseEarbudAddr == null && settings.enableClosedCaseGuard
        caseLastSeenMs = reading.timestampMs
        caseSmoothedRssi = reading.smoothedDbm
        caseSignalSource = reading.source

        val activeThreshold = if (inClosedMode) settings.closedCaseRssiThresholdDbm else settings.caseRssiThresholdDbm
        val recoveryLine = (activeThreshold + 5).coerceAtMost(-35)
        if (reading.smoothedDbm >= activeThreshold) {
            caseLastStrongMs = reading.timestampMs
            if (inClosedMode && !closedCaseSeenNear) {
                closedCaseSeenNear = true
                app.eventLogRepository.add(
                    LogCategory.CASE_GUARD,
                    "检测到合盖耳机盒在身，自动激活整盒防丢布防",
                    "${reading.smoothedDbm} dBm（${reading.source}）"
                )
            }
        }
        if (reading.smoothedDbm >= recoveryLine) {
            if (inClosedMode && caseSessionDismissed) {
                caseSessionDismissed = false
            }
            if (caseMissingSinceMs > 0L) {
                caseMissingSinceMs = 0L
                caseLastAlertMs = 0L
                GuardNotificationHelper.cancelEarbudCaseAlertNotification(this)
                app.eventLogRepository.add(
                    LogCategory.CASE_GUARD,
                    if (inClosedMode) "合盖耳机盒已回到身边范围" else "耳机盒信号已恢复在身范围",
                    "${reading.smoothedDbm} dBm（${reading.source}）"
                )
            }
        }
        evaluateEarbudCaseTickNow()
    }

    private fun evaluateEarbudCaseTickNow() {
        val phaseChanged: Boolean
        val triggerAlertDetail: String?
        val triggerInClosedMode: Boolean
        val alertSettings: GuardSettings
        synchronized(caseTickLock) {
            val settings = currentSettings
            alertSettings = settings
            val state = GuardStateHolder.state.value
            val nowMs = System.currentTimeMillis()
            val inWearingMode = activeCaseEarbudAddr != null && settings.enableCaseGuard
            val inClosedMode = activeCaseEarbudAddr == null && settings.enableClosedCaseGuard
            triggerInClosedMode = inClosedMode

            val skipWifi = if (inClosedMode) settings.closedCaseSkipOnTrustedWifi else settings.caseSkipOnTrustedWifi
            val suppressedReason = if (skipWifi && settings.trustedWifiSsids.isNotEmpty()) {
                val ssid = state.currentWifiSsid
                if (!ssid.isNullOrBlank() && settings.trustedWifiSsids.any { it.equals(ssid, ignoreCase = true) }) {
                    "已连接信任 Wi-Fi ($ssid)"
                } else null
            } else {
                null
            }

            val phoneMovedRecently = if (::significantMotionTracker.isInitialized) {
                significantMotionTracker.hasMovedRecently(nowMs)
            } else {
                true
            }

            val decision = if (inClosedMode) {
                EarbudCaseDiffLogic.evaluateClosedCaseTick(
                    settings = settings,
                    bluetoothEnabled = state.isBluetoothEnabled,
                    suppressedReason = suppressedReason,
                    hasBeenSeenNear = closedCaseSeenNear,
                    dismissedForSession = caseSessionDismissed,
                    lastCaseSeenMs = caseLastSeenMs,
                    smoothedCaseRssi = caseSmoothedRssi,
                    caseSignalSource = caseSignalSource,
                    prevMissingSinceMs = caseMissingSinceMs,
                    lastAlertMs = caseLastAlertMs,
                    nowMs = nowMs,
                    phoneMovedRecently = phoneMovedRecently
                )
            } else {
                EarbudCaseDiffLogic.evaluateTick(
                    settings = settings,
                    bluetoothEnabled = state.isBluetoothEnabled,
                    suppressedReason = suppressedReason,
                    activeEarbudAddress = activeCaseEarbudAddr,
                    activeEarbudName = activeCaseEarbudName,
                    earbudConnectedAtMs = caseEarbudConnectedAtMs,
                    dismissedForSession = caseSessionDismissed,
                    lastCaseSeenMs = caseLastSeenMs,
                    lastCaseStrongMs = caseLastStrongMs,
                    smoothedCaseRssi = caseSmoothedRssi,
                    caseSignalSource = caseSignalSource,
                    prevMissingSinceMs = caseMissingSinceMs,
                    lastAlertMs = caseLastAlertMs,
                    nowMs = nowMs,
                    phoneMovedRecently = phoneMovedRecently
                )
            }

            caseMissingSinceMs = decision.missingSinceMs

            val shouldScan = decision.phase == CaseGuardPhase.GRACE_PERIOD ||
                decision.phase == CaseGuardPhase.PROTECTED_NEAR ||
                decision.phase == CaseGuardPhase.VERIFYING_MISSING ||
                decision.phase == CaseGuardPhase.ALERTING ||
                decision.phase == CaseGuardPhase.CLOSED_WAITING_SEEN ||
                decision.phase == CaseGuardPhase.CLOSED_PROTECTED_NEAR ||
                decision.phase == CaseGuardPhase.CLOSED_VERIFYING_MISSING ||
                decision.phase == CaseGuardPhase.CLOSED_ALERTING ||
                (inClosedMode && decision.phase == CaseGuardPhase.DISMISSED_SESSION)

            if (::significantMotionTracker.isInitialized) {
                significantMotionTracker.setActive(shouldScan && settings.caseMotionAntiFalseAlarm)
            }

            if (::earbudCaseManager.isInitialized) {
                earbudCaseManager.syncMonitoring(
                    shouldRun = shouldScan,
                    settings = settings,
                    boostSensitivity = decision.shouldBoostScan,
                    allowTriggerEarbudClosedAdv = inClosedMode
                )
            }

            if (decision.shouldTriggerAlert) {
                caseLastAlertMs = nowMs
                triggerAlertDetail = decision.statusDetail
            } else {
                triggerAlertDetail = null
            }

            phaseChanged = lastCasePhase != decision.phase
            lastCasePhase = decision.phase

            GuardStateHolder.update { st ->
                st.copy(
                    caseGuard = st.caseGuard.copy(
                        phase = decision.phase,
                        activeEarbudAddress = activeCaseEarbudAddr,
                        activeEarbudName = activeCaseEarbudName,
                        caseRssiDbm = if (caseLastSeenMs > 0L && (nowMs - caseLastSeenMs) <= 36_000L) caseSmoothedRssi else null,
                        caseSignalSource = caseSignalSource,
                        caseLastSeenMs = caseLastSeenMs,
                        statusDetail = decision.statusDetail
                    )
                )
            }
        }

        if (triggerAlertDetail != null) {
            if (triggerInClosedMode) {
                app.alarmEngine.triggerClosedCaseReminder(
                    detail = triggerAlertDetail,
                    settings = alertSettings,
                    isTest = false
                )
            } else {
                app.alarmEngine.triggerEarbudCaseReminder(
                    earbudName = activeCaseEarbudName ?: "蓝牙耳机",
                    detail = triggerAlertDetail,
                    settings = alertSettings,
                    isTest = false
                )
            }
        }
        if (phaseChanged) {
            updateNotification()
        }
    }

    private fun bindBluetoothProfileProxies() {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = manager.adapter ?: return
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                when (profile) {
                    BluetoothProfile.HEADSET -> headsetProxy = proxy
                    BluetoothProfile.A2DP -> a2dpProxy = proxy
                }
                scope.launch { refreshSnapshot(triggerDisconnectDiff = false) }
            }

            override fun onServiceDisconnected(profile: Int) {
                when (profile) {
                    BluetoothProfile.HEADSET -> headsetProxy = null
                    BluetoothProfile.A2DP -> a2dpProxy = null
                }
            }
        }
        runCatching { adapter.getProfileProxy(this, listener, BluetoothProfile.HEADSET) }
        runCatching { adapter.getProfileProxy(this, listener, BluetoothProfile.A2DP) }
    }

    private fun releaseBluetoothProfileProxies() {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter
        headsetProxy?.let { p -> runCatching { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, p) } }
        a2dpProxy?.let { p -> runCatching { adapter?.closeProfileProxy(BluetoothProfile.A2DP, p) } }
        headsetProxy = null
        a2dpProxy = null
    }

    @SuppressLint("MissingPermission")
    private fun getProfileConnectedAddresses(): Set<String> {
        if (!SystemContextHelper.hasBluetoothPermissions(this)) return emptySet()
        val addrs = mutableSetOf<String>()
        runCatching {
            headsetProxy?.connectedDevices?.forEach { d -> d.address?.uppercase()?.let(addrs::add) }
        }
        runCatching {
            a2dpProxy?.connectedDevices?.forEach { d -> d.address?.uppercase()?.let(addrs::add) }
        }
        return addrs
    }

    private fun syncSilentAudioState(settings: GuardSettings) {
        if (settings.enableSilentAudioKeepAlive && !app.alarmEngine.isAlarmActive()) {
            silentKeepAliveAudio.start()
        } else {
            silentKeepAliveAudio.stop()
        }
    }

    private fun updateNotification() {
        GuardNotificationHelper.updatePersistentNotification(
            this,
            currentSettings,
            GuardStateHolder.state.value
        )
    }

    @Suppress("DEPRECATION")
    private fun extractBluetoothDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    companion object {
        @Volatile
        var isRunning: Boolean = false
            private set

        const val CMD_REFRESH = "com.wristguard.app.CMD_REFRESH"
        const val CMD_REPROBE_RSSI = "com.wristguard.app.CMD_REPROBE_RSSI"
        const val CMD_START_NEARBY_BLE_SCAN = "com.wristguard.app.CMD_START_NEARBY_BLE_SCAN"
        const val CMD_STOP_NEARBY_BLE_SCAN = "com.wristguard.app.CMD_STOP_NEARBY_BLE_SCAN"
        const val CMD_RUN_SHIZUKU_DIAGNOSTIC = "com.wristguard.app.CMD_RUN_SHIZUKU_DIAGNOSTIC"
        const val CMD_REQUEST_SHIZUKU_BIND = "com.wristguard.app.CMD_REQUEST_SHIZUKU_BIND"
        const val CMD_HEARTBEAT = "com.wristguard.app.CMD_HEARTBEAT"
        const val CMD_CANCEL_COUNTDOWN = "com.wristguard.app.CMD_CANCEL_COUNTDOWN"
        const val CMD_TEST_ALARM_NOW = "com.wristguard.app.CMD_TEST_ALARM_NOW"
        const val CMD_TEST_ALARM_DELAYED = "com.wristguard.app.CMD_TEST_ALARM_DELAYED"
        const val CMD_COMPANION_APPEARED = "com.wristguard.app.CMD_COMPANION_APPEARED"
        const val CMD_COMPANION_DISAPPEARED = "com.wristguard.app.CMD_COMPANION_DISAPPEARED"
        const val CMD_CASE_PROBE_START_NEAR = "com.wristguard.app.CMD_CASE_PROBE_START_NEAR"
        const val CMD_CASE_PROBE_START_FAR = "com.wristguard.app.CMD_CASE_PROBE_START_FAR"
        const val CMD_CASE_PROBE_RESET = "com.wristguard.app.CMD_CASE_PROBE_RESET"
        const val CMD_DISMISS_CASE_SESSION = "com.wristguard.app.CMD_DISMISS_CASE_SESSION"
        const val CMD_TEST_CASE_ALERT = "com.wristguard.app.CMD_TEST_CASE_ALERT"
        const val CMD_TEST_CLOSED_CASE_ALERT = "com.wristguard.app.CMD_TEST_CLOSED_CASE_ALERT"
        const val EXTRA_DELAY_SECONDS = "extra_delay_seconds"
        const val EXTRA_DEVICE_ADDRESS = "extra_device_address"

        fun start(context: Context, reason: String = "manual") {
            val intent = Intent(context, GuardForegroundService::class.java).apply {
                action = CMD_REFRESH
                putExtra("start_reason", reason)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun sendCommand(context: Context, action: String, block: (Intent.() -> Unit)? = null) {
            val intent = Intent(context, GuardForegroundService::class.java).apply {
                this.action = action
                block?.invoke(this)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}
