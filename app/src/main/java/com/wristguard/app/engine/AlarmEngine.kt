package com.wristguard.app.engine

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import com.wristguard.app.data.AudioSourceType
import com.wristguard.app.data.CaseAlertMode
import com.wristguard.app.data.ClosedCaseAlertMode
import com.wristguard.app.data.EventLogRepository
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.GuardStateHolder
import com.wristguard.app.data.LogCategory
import com.wristguard.app.data.SirenTone
import com.wristguard.app.data.VibrationPattern
import com.wristguard.app.notification.GuardNotificationHelper
import com.wristguard.app.ui.alarm.LockScreenAlarmActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

class AlarmEngine(
    private val context: Context,
    private val eventLogRepository: EventLogRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val active = AtomicBoolean(false)

    private var currentSettings: GuardSettings? = null
    private var mediaPlayer: MediaPlayer? = null
    private var sirenThread: Thread? = null
    private var tts: TextToSpeech? = null
    private var ttsJob: Job? = null
    private var rampJob: Job? = null
    private var flashJob: Job? = null
    private var timeoutJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var caseReminderJob: Job? = null
    private var caseTts: TextToSpeech? = null
    private var caseFocusRequest: AudioFocusRequest? = null

    private var savedAlarmVolume: Int? = null
    private var savedRingerMode: Int? = null
    private var savedInterruptionFilter: Int? = null
    private var savedAudioMode: Int? = null
    private var savedSpeakerphone: Boolean? = null

    @Volatile
    var lastManualDismissMs: Long = 0L
        private set

    fun isAlarmActive(): Boolean = active.get()

    fun triggerAlarm(
        deviceAddress: String,
        deviceName: String,
        reason: String,
        settings: GuardSettings,
        isTest: Boolean = false,
        isRssiTrigger: Boolean = false
    ) {
        if (!active.compareAndSet(false, true)) {
            return
        }
        currentSettings = settings
        val startedAt = System.currentTimeMillis()
        GuardStateHolder.update {
            it.copy(
                activeAlarmDeviceAddress = deviceAddress,
                activeAlarmDeviceName = deviceName,
                activeAlarmReason = reason,
                activeAlarmSinceMs = startedAt,
                activeAlarmIsRssi = isRssiTrigger,
                isTestAlarm = isTest,
                countdownDeviceAddress = null,
                countdownDeviceName = null,
                countdownRemainingSec = 0,
                rssiWarningDeviceAddress = null,
                rssiWarningDeviceName = null,
                rssiWarningDbm = null,
                rssiWarningStatusText = null
            )
        }
        eventLogRepository.add(
            LogCategory.ALARM,
            if (isTest) "触发测试警报：$deviceName" else "拉响防丢警报：$deviceName",
            reason
        )

        acquireWakeLocks()
        prepareAudioAndVolume(settings)
        startAudioSource(settings)

        if (settings.enableVibration) {
            startVibration(settings.vibrationPattern)
        }
        if (settings.enableFlashlightStrobe) {
            startFlashlightStrobe()
        }

        // Show high-priority full-screen alarm notification (wakes lock screen on Android 14/15/16)
        GuardNotificationHelper.showAlarmNotification(context, deviceName, reason, isRssiTrigger = isRssiTrigger)

        if (settings.showLockScreenPopup) {
            launchLockScreenActivity(deviceName, reason, isTest)
        }

        if (settings.maxAlarmDurationSeconds > 0) {
            timeoutJob?.cancel()
            timeoutJob = scope.launch {
                delay(settings.maxAlarmDurationSeconds * 1000L)
                if (active.get()) {
                    eventLogRepository.add(
                        LogCategory.ALARM,
                        "警报达到最大持续时长（${settings.maxAlarmDurationSeconds}秒）自动停止",
                        deviceName
                    )
                    stopAlarm(manualDismiss = false)
                }
            }
        }
    }

    fun stopAlarm(manualDismiss: Boolean, reason: String = if (manualDismiss) "手动关闭" else "自动停止") {
        if (!active.compareAndSet(true, false)) {
            GuardNotificationHelper.cancelAlarmNotification(context)
            return
        }
        if (manualDismiss) {
            lastManualDismissMs = System.currentTimeMillis()
        }

        val settings = currentSettings
        val activeName = GuardStateHolder.state.value.activeAlarmDeviceName ?: "设备"
        eventLogRepository.add(LogCategory.ALARM, "警报已停止（$reason）", activeName)

        timeoutJob?.cancel()
        timeoutJob = null
        rampJob?.cancel()
        rampJob = null
        ttsJob?.cancel()
        ttsJob = null
        flashJob?.cancel()
        flashJob = null

        stopAudioPlayback()
        stopVibration()
        setTorchSafe(false)
        restoreAudioAndVolume(settings)
        releaseWakeLocks()

        GuardNotificationHelper.cancelAlarmNotification(context)
        GuardStateHolder.update {
            it.copy(
                activeAlarmDeviceAddress = null,
                activeAlarmDeviceName = null,
                activeAlarmReason = null,
                activeAlarmSinceMs = 0L,
                activeAlarmIsRssi = false,
                isTestAlarm = false
            )
        }

        // Notify LockScreenAlarmActivity if open
        context.sendBroadcast(
            Intent(ACTION_DISMISS_LOCKSCREEN_UI).setPackage(context.packageName)
        )
    }

    fun playGentleRssiWarning(settings: GuardSettings) {
        if (active.get()) return
        scope.launch {
            if (settings.enableVibration) {
                runCatching {
                    getVibrator()?.vibrate(
                        VibrationEffect.createWaveform(longArrayOf(0, 180, 110, 180, 110, 260), -1)
                    )
                }
            }
            runCatching {
                playShortToneBurst(freqHz = 1480.0, durationMs = 180, volumeScale = 0.65f)
                delay(90)
                playShortToneBurst(freqHz = 1975.0, durationMs = 220, volumeScale = 0.72f)
            }
        }
    }

    fun playReconnectConfirmation(settings: GuardSettings) {
        if (!settings.reconnectFeedbackBeep) return
        scope.launch {
            runCatching {
                val vibrator = getVibrator()
                vibrator?.vibrate(
                    VibrationEffect.createWaveform(longArrayOf(0, 80, 70, 120), -1)
                )
            }
            runCatching {
                playShortToneBurst(freqHz = 1760.0, durationMs = 130, volumeScale = 0.55f)
                delay(70)
                playShortToneBurst(freqHz = 2349.0, durationMs = 170, volumeScale = 0.6f)
            }
        }
    }

    /**
     * In-ear Bluetooth reminder for missing earbud charging case:
     * Uses USAGE_ASSISTANCE_NAVIGATION_GUIDANCE + AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK so audio routes
     * directly into connected Bluetooth earbuds while smoothly ducking background music (no speaker blast).
     */
    fun triggerEarbudCaseReminder(
        earbudName: String,
        detail: String,
        settings: GuardSettings,
        isTest: Boolean = false
    ) {
        if (settings.caseAlertMode == CaseAlertMode.FULL_SPEAKER_ALARM && !isTest) {
            triggerAlarm(
                deviceAddress = "CASE_GUARD",
                deviceName = "$earbudName · 耳机盒",
                reason = detail,
                settings = settings,
                isTest = false,
                isRssiTrigger = true
            )
            return
        }

        eventLogRepository.add(
            LogCategory.CASE_GUARD,
            if (isTest) "试听耳机盒遗落语音提醒" else "触发耳机盒遗落提醒：$earbudName",
            detail
        )

        GuardNotificationHelper.showEarbudCaseAlertNotification(
            context = context,
            title = if (isTest) "耳机盒提醒试听" else "⚠️ 未检测到耳机盒！",
            detail = detail
        )

        val vibrator = getVibrator()
        if (settings.enableVibration) {
            runCatching {
                val pattern = if (settings.caseAlertMode == CaseAlertMode.EARBUD_TTS_AND_POPUP) {
                    longArrayOf(0, 450, 180, 450, 180, 550)
                } else {
                    longArrayOf(0, 180, 100, 220)
                }
                vibrator?.vibrate(VibrationEffect.createWaveform(pattern, -1))
            }
        }

        if (settings.caseAlertMode == CaseAlertMode.EARBUD_TTS_AND_POPUP && !isTest) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            runCatching {
                @Suppress("DEPRECATION")
                val wl = pm?.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "JiShouWei::CaseAlertWake"
                )
                wl?.acquire(6_000L)
            }
            launchLockScreenActivity(
                deviceName = "$earbudName · 耳机盒疑似遗落",
                reason = detail,
                isTest = false
            )
        }

        stopEarbudCaseReminder(cancelNotification = false)

        val speakText = settings.caseAlertTtsText.ifBlank { "注意，未检测到您的耳机盒，请检查是否忘带！" }
        val repeatCount = if (isTest) 1 else settings.caseAlertRepeatCount.coerceIn(1, 5)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .build()
        caseFocusRequest = focusReq
        runCatching { am?.requestAudioFocus(focusReq) }

        caseTts = TextToSpeech(context) { status ->
            caseReminderJob?.cancel()
            caseReminderJob = scope.launch {
                try {
                    // Pleasant dual-chime routed over Bluetooth media/guidance stream into earbuds
                    playGuidanceToneBurst(freqHz = 880.0, durationMs = 140, volumeScale = 0.50f, attrs = attrs)
                    delay(70)
                    playGuidanceToneBurst(freqHz = 1174.66, durationMs = 180, volumeScale = 0.55f, attrs = attrs)
                    delay(140)

                    if (status == TextToSpeech.SUCCESS) {
                        val engine = caseTts
                        if (engine != null) {
                            engine.setAudioAttributes(attrs)
                            engine.language = Locale.SIMPLIFIED_CHINESE
                            engine.setSpeechRate(1.08f)
                            val params = Bundle().apply {
                                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
                                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                            }
                            for (i in 1..repeatCount) {
                                if (!isActive) break
                                engine.speak(
                                    speakText,
                                    TextToSpeech.QUEUE_FLUSH,
                                    params,
                                    "case_tts_${System.currentTimeMillis()}_$i"
                                )
                                delay(3_600L)
                            }
                        }
                    } else {
                        // Fallback soft triple chime if TTS engine is unavailable
                        for (i in 1..2) {
                            if (!isActive) break
                            playGuidanceToneBurst(freqHz = 1318.5, durationMs = 200, volumeScale = 0.58f, attrs = attrs)
                            delay(250)
                        }
                    }
                } finally {
                    delay(400)
                    runCatching { caseFocusRequest?.let { am?.abandonAudioFocusRequest(it) } }
                    caseFocusRequest = null
                    runCatching { caseTts?.shutdown() }
                    caseTts = null
                }
            }
        }
    }

    fun stopEarbudCaseReminder(cancelNotification: Boolean = true) {
        caseReminderJob?.cancel()
        caseReminderJob = null
        runCatching {
            caseTts?.stop()
            caseTts?.shutdown()
        }
        caseTts = null
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        runCatching { caseFocusRequest?.let { am?.abandonAudioFocusRequest(it) } }
        caseFocusRequest = null
        if (cancelNotification) {
            GuardNotificationHelper.cancelEarbudCaseAlertNotification(context)
        }
    }

    /**
     * Phone-side reminder for whole-case anti-lost when earbuds are inside the closed case (not worn).
     */
    fun triggerClosedCaseReminder(
        detail: String,
        settings: GuardSettings,
        isTest: Boolean = false
    ) {
        if (settings.closedCaseAlertMode == ClosedCaseAlertMode.PHONE_FULL_ALARM && !isTest) {
            triggerAlarm(
                deviceAddress = "CLOSED_CASE_GUARD",
                deviceName = "合盖耳机盒（整盒防丢）",
                reason = detail,
                settings = settings,
                isTest = false,
                isRssiTrigger = true
            )
            return
        }

        eventLogRepository.add(
            LogCategory.CASE_GUARD,
            if (isTest) "试听合盖整盒防丢提醒" else "触发合盖整盒遗落提醒",
            detail
        )

        GuardNotificationHelper.showEarbudCaseAlertNotification(
            context = context,
            title = if (isTest) "合盖整盒防丢提醒试听" else "⚠️ 耳机盒（整盒）疑似遗落！",
            detail = detail
        )

        if (settings.enableVibration) {
            runCatching {
                getVibrator()?.vibrate(
                    VibrationEffect.createWaveform(longArrayOf(0, 260, 120, 260, 120, 320), -1)
                )
            }
        }

        if (settings.closedCaseAlertMode == ClosedCaseAlertMode.PHONE_NOTIFY_AND_CHIME || isTest) {
            scope.launch {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                runCatching {
                    playGuidanceToneBurst(freqHz = 1046.5, durationMs = 150, volumeScale = 0.60f, attrs = attrs)
                    delay(80)
                    playGuidanceToneBurst(freqHz = 1318.5, durationMs = 160, volumeScale = 0.65f, attrs = attrs)
                    delay(80)
                    playGuidanceToneBurst(freqHz = 1567.98, durationMs = 220, volumeScale = 0.70f, attrs = attrs)
                }
            }
        }
    }

    private fun playGuidanceToneBurst(
        freqHz: Double,
        durationMs: Int,
        volumeScale: Float,
        attrs: AudioAttributes
    ) {
        val sampleRate = 22050
        val count = (sampleRate * durationMs) / 1000
        if (count <= 0) return
        val samples = ShortArray(count)
        val fadeSamples = (sampleRate * 0.012).toInt().coerceAtLeast(1)
        for (i in 0 until count) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > count - fadeSamples -> (count - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val angle = 2.0 * PI * i * freqHz / sampleRate
            samples[i] = (sin(angle) * env * volumeScale * Short.MAX_VALUE).toInt().toShort()
        }
        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(samples.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(samples, 0, samples.size)
            track.play()
            Thread.sleep(durationMs.toLong() + 20L)
        } catch (_: Throwable) {
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireWakeLocks() {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "WristGuard::AlarmEngineWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(15 * 60 * 1000L)
            }
            // Brief screen wakeup lock so lockscreen reliably illuminates across OEM ROMs
            val screenWake = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "WristGuard::AlarmScreenWake"
            )
            screenWake.acquire(8_000L)
        }
    }

    private fun releaseWakeLocks() {
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = null
        }
    }

    @Suppress("DEPRECATION")
    private fun prepareAudioAndVolume(settings: GuardSettings) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
        savedRingerMode = am.ringerMode
        savedAudioMode = am.mode
        savedSpeakerphone = am.isSpeakerphoneOn

        if (settings.overrideDndAndSilent && nm != null && nm.isNotificationPolicyAccessGranted) {
            runCatching {
                savedInterruptionFilter = nm.currentInterruptionFilter
                if (nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                }
                if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
                    am.ringerMode = AudioManager.RINGER_MODE_NORMAL
                }
            }
        }

        if (settings.forceSpeakerphone) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val speaker = am.availableCommunicationDevices
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (speaker != null) {
                        am.setCommunicationDevice(speaker)
                    }
                }
                am.isSpeakerphoneOn = true
            }
        }

        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val targetVol = ((maxVol * settings.targetVolumePercent) / 100f)
            .toInt()
            .coerceIn(1, maxVol)

        if (settings.volumeRampSeconds > 0) {
            val startVol = (maxVol * 0.35f).toInt().coerceIn(1, targetVol)
            runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, startVol, 0) }
            rampJob?.cancel()
            rampJob = scope.launch {
                val steps = (settings.volumeRampSeconds * 2).coerceAtLeast(1)
                val stepDelay = (settings.volumeRampSeconds * 1000L) / steps
                for (i in 1..steps) {
                    if (!active.get() || !isActive) break
                    delay(stepDelay)
                    val vol = startVol + (((targetVol - startVol) * i) / steps)
                    runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, vol.coerceIn(1, maxVol), 0) }
                }
            }
        } else {
            runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, targetVol, 0) }
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreAudioAndVolume(settings: GuardSettings?) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        if (am != null) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    am.clearCommunicationDevice()
                }
                savedSpeakerphone?.let { am.isSpeakerphoneOn = it }
                savedAudioMode?.let { am.mode = it }
            }
            if (settings?.restoreVolumeAfterStop != false) {
                runCatching {
                    savedAlarmVolume?.let { am.setStreamVolume(AudioManager.STREAM_ALARM, it, 0) }
                }
                if (nm != null && nm.isNotificationPolicyAccessGranted) {
                    runCatching {
                        savedRingerMode?.let { am.ringerMode = it }
                        savedInterruptionFilter?.let { nm.setInterruptionFilter(it) }
                    }
                }
            }
        }
        savedAlarmVolume = null
        savedRingerMode = null
        savedInterruptionFilter = null
        savedAudioMode = null
        savedSpeakerphone = null
    }

    private fun startAudioSource(settings: GuardSettings) {
        when (settings.audioSourceType) {
            AudioSourceType.BUILTIN_SIREN -> startSynthesizedSiren(settings.sirenTone)
            AudioSourceType.SYSTEM_RINGTONE -> {
                val uri = settings.systemRingtoneUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                if (uri == null || !startMediaPlayerUri(uri)) {
                    startSynthesizedSiren(settings.sirenTone)
                }
            }
            AudioSourceType.CUSTOM_AUDIO -> {
                val uri = settings.customAudioUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
                if (uri == null || !startMediaPlayerUri(uri)) {
                    eventLogRepository.add(LogCategory.ALARM, "本地音频读取失败，已自动切回内置警报音", settings.customAudioTitle)
                    startSynthesizedSiren(settings.sirenTone)
                }
            }
            AudioSourceType.TTS_VOICE -> startTtsLoop(settings)
        }
    }

    private fun startMediaPlayerUri(uri: Uri): Boolean {
        return runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val mp = MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
            mediaPlayer = mp
            true
        }.getOrDefault(false)
    }

    private fun startSynthesizedSiren(tone: SirenTone) {
        sirenThread?.interrupt()
        sirenThread = Thread({
            val sampleRate = 22050
            val chunkSamples = sampleRate / 10 // 100ms chunks
            val buffer = ShortArray(chunkSamples)
            var track: AudioTrack? = null
            try {
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(chunkSamples * 2)

                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                track.play()
                var sampleIndex = 0L
                var phase = 0.0
                var envGain = 0.0
                val envStep = 1.0 / (sampleRate * 0.008) // 8ms smooth fade-in/out to prevent speaker pop clicks

                while (active.get() && !Thread.currentThread().isInterrupted) {
                    for (i in 0 until chunkSamples) {
                        val t = sampleIndex.toDouble() / sampleRate
                        val (freq, targetAmp) = when (tone) {
                            SirenTone.DUAL_FREQUENCY_SIREN -> {
                                // Smooth sweeping 2100Hz <-> 3200Hz with 0.16s breathing pause every 1.4s
                                // Keeps SmartPA cool (speaker-safe) while remaining sharply attention-grabbing
                                val cycle = t % 1.56
                                if (cycle < 1.40) {
                                    val sweep = 0.5 + 0.5 * sin(2.0 * PI * 1.8 * t)
                                    Pair(2100.0 + 1100.0 * sweep, 0.84)
                                } else {
                                    Pair(0.0, 0.0)
                                }
                            }
                            SirenTone.HIGH_PITCH_WHISTLE -> {
                                val cycle = t % 0.62
                                when {
                                    cycle < 0.22 -> Pair(2850.0, 0.82)
                                    cycle < 0.29 -> Pair(0.0, 0.0)
                                    cycle < 0.51 -> Pair(3200.0, 0.82)
                                    else -> Pair(0.0, 0.0)
                                }
                            }
                            SirenTone.RADAR_PULSE -> {
                                val cycle = t % 1.0
                                val on = cycle < 0.12 || (cycle in 0.18..0.30) || (cycle in 0.36..0.48)
                                if (on) Pair(2600.0, 0.85) else Pair(0.0, 0.0)
                            }
                        }
                        envGain = if (targetAmp > 0.0) {
                            (envGain + envStep).coerceAtMost(targetAmp)
                        } else {
                            (envGain - envStep).coerceAtLeast(0.0)
                        }
                        if (envGain > 0.001 && freq > 0.0) {
                            phase += 2.0 * PI * freq / sampleRate
                            if (phase > 2.0 * PI) phase -= 2.0 * PI
                            // Gentle odd harmonic with -1.5dBFS headroom to avoid speaker clipping/thermal overload
                            val raw = 0.85 * sin(phase) + 0.15 * sin(phase * 3.0)
                            buffer[i] = (raw * envGain * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
                        } else {
                            buffer[i] = 0
                        }
                        sampleIndex++
                    }
                    track.write(buffer, 0, buffer.size)
                }
            } catch (_: Throwable) {
                // Stopped cleanly
            } finally {
                runCatching { track?.stop() }
                runCatching { track?.release() }
            }
        }, "WristGuard-Siren").apply {
            isDaemon = true
            start()
        }
    }

    private fun startTtsLoop(settings: GuardSettings) {
        val speakText = settings.ttsText.ifBlank { "警告！您的智能手表已断开连接，请检查是否忘带手机！" }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        tts?.shutdown()
        tts = TextToSpeech(context) { status ->
            if (!active.get()) return@TextToSpeech
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                engine.setAudioAttributes(attrs)
                engine.language = Locale.SIMPLIFIED_CHINESE
                engine.setSpeechRate(settings.ttsRate.coerceIn(0.6f, 2.0f))

                ttsJob?.cancel()
                ttsJob = scope.launch {
                    val params = Bundle().apply {
                        putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ALARM)
                        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                    }
                    while (active.get() && isActive) {
                        if (settings.ttsAlternateWithSiren) {
                            playShortToneBurst(2600.0, 260, 0.92f)
                            delay(90)
                            playShortToneBurst(3200.0, 260, 0.92f)
                            delay(150)
                        }
                        if (!active.get()) break
                        engine.speak(speakText, TextToSpeech.QUEUE_FLUSH, params, "wg_tts_${System.currentTimeMillis()}")
                        delay(4200L)
                    }
                }
            } else {
                // Fallback to built-in siren if TTS engine fails to init
                startSynthesizedSiren(settings.sirenTone)
            }
        }
    }

    private fun playShortToneBurst(freqHz: Double, durationMs: Int, volumeScale: Float) {
        val sampleRate = 22050
        val count = (sampleRate * durationMs) / 1000
        if (count <= 0) return
        val samples = ShortArray(count)
        for (i in 0 until count) {
            val angle = 2.0 * PI * i * freqHz / sampleRate
            samples[i] = (sin(angle) * volumeScale * Short.MAX_VALUE).toInt().toShort()
        }
        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(samples.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(samples, 0, samples.size)
            track.play()
            Thread.sleep(durationMs.toLong() + 20L)
        } catch (_: Throwable) {
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }

    private fun stopAudioPlayback() {
        sirenThread?.interrupt()
        sirenThread = null

        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null

        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }

    private fun startVibration(pattern: VibrationPattern) {
        val vibrator = getVibrator() ?: return
        val timings = when (pattern) {
            VibrationPattern.STRONG_CONTINUOUS -> longArrayOf(0, 700, 200, 700, 200)
            VibrationPattern.SOS_MORSE -> longArrayOf(
                0, 150, 100, 150, 100, 150, 250,
                450, 100, 450, 100, 450, 250,
                150, 100, 150, 100, 150, 500
            )
            VibrationPattern.RAPID_HEARTBEAT -> longArrayOf(0, 120, 80, 120, 80, 120, 300)
        }
        runCatching {
            val effect = VibrationEffect.createWaveform(timings, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = android.os.VibrationAttributes.Builder()
                    .setUsage(android.os.VibrationAttributes.USAGE_ALARM)
                    .build()
                vibrator.vibrate(effect, attrs)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(
                    effect,
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
                )
            }
        }
    }

    private fun stopVibration() {
        runCatching { getVibrator()?.cancel() }
    }

    @Suppress("DEPRECATION")
    private fun getVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun startFlashlightStrobe() {
        flashJob?.cancel()
        flashJob = scope.launch {
            var on = false
            try {
                while (active.get() && isActive) {
                    on = !on
                    setTorchSafe(on)
                    delay(180L)
                }
            } finally {
                setTorchSafe(false)
            }
        }
    }

    private fun setTorchSafe(enabled: Boolean) {
        runCatching {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            val backFlashId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            } ?: return
            cm.setTorchMode(backFlashId, enabled)
        }
    }

    private fun launchLockScreenActivity(deviceName: String, reason: String, isTest: Boolean) {
        runCatching {
            val intent = Intent(context, LockScreenAlarmActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_USER_ACTION
                )
                putExtra(LockScreenAlarmActivity.EXTRA_DEVICE_NAME, deviceName)
                putExtra(LockScreenAlarmActivity.EXTRA_REASON, reason)
                putExtra(LockScreenAlarmActivity.EXTRA_IS_TEST, isTest)
            }
            context.startActivity(intent)
        }
    }

    companion object {
        const val ACTION_DISMISS_LOCKSCREEN_UI = "com.wristguard.app.ACTION_DISMISS_LOCKSCREEN_UI"
    }
}
