package com.wristguard.app.data

enum class AudioSourceType(val label: String, val subtitle: String) {
    BUILTIN_SIREN("内置高穿透警报音", "程序实时合成高穿透声波，零依赖不失效"),
    SYSTEM_RINGTONE("系统铃声", "使用手机内置闹钟或来电铃声"),
    CUSTOM_AUDIO("本地音频文件", "自选手机里的 MP3 / WAV / OGG 音频"),
    TTS_VOICE("中文语音播报", "循环朗读自定义提醒语音（可配警报音交替）")
}

enum class SirenTone(val label: String) {
    DUAL_FREQUENCY_SIREN("双频防盗警报（穿透力最强）"),
    HIGH_PITCH_WHISTLE("尖锐高频蜂鸣哨音"),
    RADAR_PULSE("急促高频雷达脉冲")
}

enum class DismissMode(val label: String, val hint: String) {
    SINGLE_TAP("一键点击关闭", "点击按钮立刻停止警报"),
    LONG_PRESS("长按 1.5 秒关闭", "防止放口袋时误触关闭"),
    SLIDE("滑动滑块关闭", "向右滑到底部才能停止警报")
}

enum class VibrationPattern(val label: String) {
    STRONG_CONTINUOUS("强力连续重震"),
    SOS_MORSE("SOS 紧急求救脉冲"),
    RAPID_HEARTBEAT("极速高频震动")
}

enum class UnlockedBehavior(val label: String) {
    GENTLE_NOTIFICATION("仅发轻提醒通知（不响警报）"),
    IGNORE("完全忽略不提醒"),
    ALARM_ANYWAY("依然拉响全音量警报")
}

enum class RssiAlarmAction(val label: String, val subtitle: String) {
    FULL_ALARM("直接拉满音量全套警报", "持续低于阈值后直接触发最大音量与锁屏红屏"),
    GENTLE_WARNING("温和预警（断连再全音量）", "仅中音量提示音+短震+通知，彻底断连才拉满音量"),
    TWO_STAGE_ESCALATE("分级升级（推荐）", "先温和预警提醒，若信号持续未恢复自动升级为全音量警报")
}

enum class RssiSmoothingMode(val label: String, val windowSize: Int, val alpha: Float) {
    FAST("灵敏响应", 2, 0.65f),
    BALANCED("平衡抗干扰（推荐）", 4, 0.40f),
    STABLE("极稳防误报", 6, 0.25f)
}

enum class RssiProbeState {
    IDLE,
    LIVE,
    PROBING,
    UNAVAILABLE
}

enum class ShizukuStatus(val label: String) {
    NOT_INSTALLED("未安装 Shizuku"),
    NOT_RUNNING("Shizuku 服务未启动"),
    UNAUTHORIZED("已启动 · 待授权"),
    AUTHORIZED("已授权 · 连接中"),
    BOUND("已挂载 · 系统底层就绪")
}

enum class LogCategory(val label: String) {
    CONNECTION("蓝牙状态"),
    ALARM("警报触发"),
    SUPPRESSED("规则拦截"),
    KEEPALIVE("保活守护"),
    SYSTEM("系统控制")
}

data class GuardSettings(
    // Core arming
    val isArmed: Boolean = true,
    val snoozeUntilMs: Long = 0L,
    val watchedAddresses: Set<String> = emptySet(),
    val watchedNames: Map<String, String> = emptyMap(),
    val monitorAllDevices: Boolean = false,

    // Alarm audio
    val audioSourceType: AudioSourceType = AudioSourceType.BUILTIN_SIREN,
    val sirenTone: SirenTone = SirenTone.DUAL_FREQUENCY_SIREN,
    val systemRingtoneUri: String = "",
    val systemRingtoneTitle: String = "系统默认闹钟",
    val customAudioUri: String = "",
    val customAudioTitle: String = "未选择本地音频",
    val ttsText: String = "警告！您的智能手表已断开连接，请检查是否忘带手机！",
    val ttsRate: Float = 1.15f,
    val ttsAlternateWithSiren: Boolean = true,
    val targetVolumePercent: Int = 100,
    val overrideDndAndSilent: Boolean = true,
    val restoreVolumeAfterStop: Boolean = true,
    val forceSpeakerphone: Boolean = true,
    val volumeRampSeconds: Int = 0,
    val maxAlarmDurationSeconds: Int = 180,

    // Lock screen & sensory
    val showLockScreenPopup: Boolean = true,
    val dismissMode: DismissMode = DismissMode.LONG_PRESS,
    val enableVibration: Boolean = true,
    val vibrationPattern: VibrationPattern = VibrationPattern.STRONG_CONTINUOUS,
    val enableFlashlightStrobe: Boolean = false,
    val autoStopOnReconnect: Boolean = true,
    val reconnectFeedbackBeep: Boolean = true,

    // Anti-false-alarm & smart scenes
    val gracePeriodSeconds: Int = 8,
    val showCountdownNotification: Boolean = true,
    val unlockedBehavior: UnlockedBehavior = UnlockedBehavior.GENTLE_NOTIFICATION,
    val onlyTriggerWhenLocked: Boolean = false,
    val ignoreManualBluetoothOff: Boolean = true,
    val ignoreAirplaneMode: Boolean = true,
    val pauseWhileCharging: Boolean = false,
    val pauseDuringPhoneCall: Boolean = true,
    val enableTrustedWifi: Boolean = false,
    val trustedWifiSsids: Set<String> = emptySet(),
    val enableQuietHours: Boolean = false,
    val quietStartMinutes: Int = 23 * 60,
    val quietEndMinutes: Int = 7 * 60,
    val alarmCooldownSeconds: Int = 30,

    // Bluetooth signal strength (RSSI) proximity alarm & 4 independent channels
    val enableRssiMonitor: Boolean = true,
    val rssiThresholdDbm: Int = -82,
    val rssiHoldSeconds: Int = 6,
    val rssiHysteresisDbm: Int = 5,
    val rssiSampleIntervalSeconds: Int = 2,
    val rssiSmoothingMode: RssiSmoothingMode = RssiSmoothingMode.BALANCED,
    val rssiAlarmAction: RssiAlarmAction = RssiAlarmAction.TWO_STAGE_ESCALATE,
    val rssiEscalateAfterSeconds: Int = 10,
    val rssiAutoStopOnRecovery: Boolean = true,
    val enableRssiGattChannel: Boolean = true,
    val rssiEnableScanFallback: Boolean = true,
    val enableRssiShizukuChannel: Boolean = true,
    val enableShizukuLstoEarlyAlarm: Boolean = true,
    val enableClassicFastProbe: Boolean = true,
    val classicProbeIntervalSeconds: Int = 3,
    val rssiBeaconAddresses: Set<String> = emptySet(),
    val rssiBeaconNames: Map<String, String> = emptyMap(),
    val enableBeaconLostAlarm: Boolean = true,
    val beaconLostTimeoutSeconds: Int = 20,
    val rssiRespectSuppressionRules: Boolean = true,

    // Extreme keep-alive & Bluetooth detection tuning
    val autoStartOnBoot: Boolean = true,
    val pollIntervalSeconds: Int = 3,
    val requireAllChannelsDisconnected: Boolean = true,
    val enableWatchdogAlarm: Boolean = true,
    val watchdogIntervalMinutes: Int = 15,
    val enableSilentAudioKeepAlive: Boolean = false,
    val enableNotificationListenerWatchdog: Boolean = true,
    val enableAccessibilityWatchdog: Boolean = true,
    val showDetailedNotification: Boolean = true
) {
    fun isSnoozed(nowMs: Long = System.currentTimeMillis()): Boolean = snoozeUntilMs > nowMs
}

data class BluetoothDeviceUiInfo(
    val address: String,
    val name: String,
    val typeLabel: String,
    val isBonded: Boolean,
    val isConnected: Boolean,
    val isGattConnected: Boolean,
    val isWatched: Boolean,
    val isWatchLikely: Boolean,
    val rssiDbm: Int? = null,
    val rssiSource: String? = null,
    val rssiProbeState: RssiProbeState = RssiProbeState.IDLE
)

data class NearbyBleDevice(
    val address: String,
    val name: String,
    val rssiDbm: Int,
    val vendorLabel: String,
    val lastSeenMs: Long
)

data class BoundBeaconUiInfo(
    val address: String,
    val name: String,
    val rssiDbm: Int? = null,
    val rssiSource: String? = null,
    val lastSeenMs: Long = 0L,
    val isActive: Boolean = false
)

data class GuardRuntimeState(
    val serviceRunning: Boolean = false,
    val isBluetoothEnabled: Boolean = true,
    val knownDevices: List<BluetoothDeviceUiInfo> = emptyList(),
    val boundBeacons: List<BoundBeaconUiInfo> = emptyList(),
    val nearbyBleDevices: List<NearbyBleDevice> = emptyList(),
    val isScanningNearbyBle: Boolean = false,
    val shizukuStatus: ShizukuStatus = ShizukuStatus.NOT_INSTALLED,
    val shizukuDiagnosticSummary: String? = null,
    val isRunningShizukuDiagnostic: Boolean = false,
    val classicProbeRttMs: Map<String, Long> = emptyMap(),
    val connectedWatchedCount: Int = 0,
    val totalWatchedCount: Int = 0,
    val countdownDeviceAddress: String? = null,
    val countdownDeviceName: String? = null,
    val countdownRemainingSec: Int = 0,
    val rssiWarningDeviceAddress: String? = null,
    val rssiWarningDeviceName: String? = null,
    val rssiWarningDbm: Int? = null,
    val rssiWarningStatusText: String? = null,
    val activeAlarmDeviceAddress: String? = null,
    val activeAlarmDeviceName: String? = null,
    val activeAlarmReason: String? = null,
    val activeAlarmSinceMs: Long = 0L,
    val activeAlarmIsRssi: Boolean = false,
    val isTestAlarm: Boolean = false,
    val suppressionStatus: String? = null,
    val currentWifiSsid: String? = null,
    val isCharging: Boolean = false,
    val isScreenLocked: Boolean = false,
    val lastHeartbeatMs: Long = 0L,
    val notificationListenerBound: Boolean = false,
    val accessibilityServiceBound: Boolean = false,
    val companionAssociatedAddresses: Set<String> = emptySet()
)

data class EventLogEntry(
    val id: Long,
    val timestampMs: Long,
    val category: LogCategory,
    val title: String,
    val detail: String
)
