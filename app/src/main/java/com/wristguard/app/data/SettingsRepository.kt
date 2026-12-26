package com.wristguard.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject

private val Context.guardDataStore: DataStore<Preferences> by preferencesDataStore(name = "wristguard_prefs")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val IS_ARMED = booleanPreferencesKey("is_armed")
        val SNOOZE_UNTIL_MS = longPreferencesKey("snooze_until_ms")
        val WATCHED_ADDRESSES = stringSetPreferencesKey("watched_addresses")
        val WATCHED_NAMES_JSON = stringPreferencesKey("watched_names_json")
        val MONITOR_ALL_DEVICES = booleanPreferencesKey("monitor_all_devices")

        val AUDIO_SOURCE_TYPE = stringPreferencesKey("audio_source_type")
        val SIREN_TONE = stringPreferencesKey("siren_tone")
        val SYSTEM_RINGTONE_URI = stringPreferencesKey("system_ringtone_uri")
        val SYSTEM_RINGTONE_TITLE = stringPreferencesKey("system_ringtone_title")
        val CUSTOM_AUDIO_URI = stringPreferencesKey("custom_audio_uri")
        val CUSTOM_AUDIO_TITLE = stringPreferencesKey("custom_audio_title")
        val TTS_TEXT = stringPreferencesKey("tts_text")
        val TTS_RATE = floatPreferencesKey("tts_rate")
        val TTS_ALTERNATE_SIREN = booleanPreferencesKey("tts_alternate_siren")
        val TARGET_VOLUME_PERCENT = intPreferencesKey("target_volume_percent")
        val OVERRIDE_DND_SILENT = booleanPreferencesKey("override_dnd_silent")
        val RESTORE_VOLUME = booleanPreferencesKey("restore_volume")
        val FORCE_SPEAKERPHONE = booleanPreferencesKey("force_speakerphone")
        val VOLUME_RAMP_SECONDS = intPreferencesKey("volume_ramp_seconds")
        val MAX_ALARM_DURATION_SECONDS = intPreferencesKey("max_alarm_duration_seconds")

        val SHOW_LOCK_SCREEN_POPUP = booleanPreferencesKey("show_lock_screen_popup")
        val DISMISS_MODE = stringPreferencesKey("dismiss_mode")
        val ENABLE_VIBRATION = booleanPreferencesKey("enable_vibration")
        val VIBRATION_PATTERN = stringPreferencesKey("vibration_pattern")
        val ENABLE_FLASHLIGHT_STROBE = booleanPreferencesKey("enable_flashlight_strobe")
        val AUTO_STOP_ON_RECONNECT = booleanPreferencesKey("auto_stop_on_reconnect")
        val RECONNECT_FEEDBACK_BEEP = booleanPreferencesKey("reconnect_feedback_beep")

        val GRACE_PERIOD_SECONDS = intPreferencesKey("grace_period_seconds")
        val SHOW_COUNTDOWN_NOTIFICATION = booleanPreferencesKey("show_countdown_notification")
        val UNLOCKED_BEHAVIOR = stringPreferencesKey("unlocked_behavior")
        val ONLY_TRIGGER_WHEN_LOCKED = booleanPreferencesKey("only_trigger_when_locked")
        val IGNORE_MANUAL_BT_OFF = booleanPreferencesKey("ignore_manual_bt_off")
        val IGNORE_AIRPLANE_MODE = booleanPreferencesKey("ignore_airplane_mode")
        val PAUSE_WHILE_CHARGING = booleanPreferencesKey("pause_while_charging")
        val PAUSE_DURING_CALL = booleanPreferencesKey("pause_during_call")
        val ENABLE_TRUSTED_WIFI = booleanPreferencesKey("enable_trusted_wifi")
        val TRUSTED_WIFI_SSIDS = stringSetPreferencesKey("trusted_wifi_ssids")
        val ENABLE_QUIET_HOURS = booleanPreferencesKey("enable_quiet_hours")
        val QUIET_START_MINUTES = intPreferencesKey("quiet_start_minutes")
        val QUIET_END_MINUTES = intPreferencesKey("quiet_end_minutes")
        val ALARM_COOLDOWN_SECONDS = intPreferencesKey("alarm_cooldown_seconds")

        val ENABLE_RSSI_MONITOR = booleanPreferencesKey("enable_rssi_monitor")
        val RSSI_THRESHOLD_DBM = intPreferencesKey("rssi_threshold_dbm")
        val RSSI_HOLD_SECONDS = intPreferencesKey("rssi_hold_seconds")
        val RSSI_HYSTERESIS_DBM = intPreferencesKey("rssi_hysteresis_dbm")
        val RSSI_SAMPLE_INTERVAL_SECONDS = intPreferencesKey("rssi_sample_interval_seconds")
        val RSSI_SMOOTHING_MODE = stringPreferencesKey("rssi_smoothing_mode")
        val RSSI_ALARM_ACTION = stringPreferencesKey("rssi_alarm_action")
        val RSSI_ESCALATE_AFTER_SECONDS = intPreferencesKey("rssi_escalate_after_seconds")
        val RSSI_AUTO_STOP_ON_RECOVERY = booleanPreferencesKey("rssi_auto_stop_on_recovery")
        val ENABLE_RSSI_GATT_CHANNEL = booleanPreferencesKey("enable_rssi_gatt_channel")
        val RSSI_ENABLE_SCAN_FALLBACK = booleanPreferencesKey("rssi_enable_scan_fallback")
        val ENABLE_RSSI_SHIZUKU_CHANNEL = booleanPreferencesKey("enable_rssi_shizuku_channel")
        val ENABLE_SHIZUKU_LSTO_EARLY_ALARM = booleanPreferencesKey("enable_shizuku_lsto_early_alarm")
        val ENABLE_CLASSIC_FAST_PROBE = booleanPreferencesKey("enable_classic_fast_probe")
        val CLASSIC_PROBE_INTERVAL_SECONDS = intPreferencesKey("classic_probe_interval_seconds")
        val RSSI_BEACON_ADDRESSES = stringSetPreferencesKey("rssi_beacon_addresses")
        val RSSI_BEACON_NAMES_JSON = stringPreferencesKey("rssi_beacon_names_json")
        val ENABLE_BEACON_LOST_ALARM = booleanPreferencesKey("enable_beacon_lost_alarm")
        val BEACON_LOST_TIMEOUT_SECONDS = intPreferencesKey("beacon_lost_timeout_seconds")
        val RSSI_RESPECT_SUPPRESSION_RULES = booleanPreferencesKey("rssi_respect_suppression_rules")

        val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val POLL_INTERVAL_SECONDS = intPreferencesKey("poll_interval_seconds")
        val REQUIRE_ALL_CHANNELS_DISCONNECTED = booleanPreferencesKey("require_all_channels_disconnected")
        val ENABLE_WATCHDOG_ALARM = booleanPreferencesKey("enable_watchdog_alarm")
        val WATCHDOG_INTERVAL_MINUTES = intPreferencesKey("watchdog_interval_minutes")
        val ENABLE_SILENT_AUDIO_KEEPALIVE = booleanPreferencesKey("enable_silent_audio_keepalive")
        val ENABLE_NLS_WATCHDOG = booleanPreferencesKey("enable_nls_watchdog")
        val ENABLE_ACCESSIBILITY_WATCHDOG = booleanPreferencesKey("enable_accessibility_watchdog")
        val SHOW_DETAILED_NOTIFICATION = booleanPreferencesKey("show_detailed_notification")

        // Earbud charging case guard
        val ENABLE_CASE_GUARD = booleanPreferencesKey("enable_case_guard")
        val CASE_TRIGGER_EARBUD_ADDRESSES = stringSetPreferencesKey("case_trigger_earbud_addresses")
        val CASE_TRIGGER_EARBUD_NAMES_JSON = stringPreferencesKey("case_trigger_earbud_names_json")
        val CASE_DETECTION_TRACK = stringPreferencesKey("case_detection_track")
        val CASE_BEACON_ADDRESS = stringPreferencesKey("case_beacon_address")
        val CASE_BEACON_NAME = stringPreferencesKey("case_beacon_name")
        val CASE_NATIVE_ADDRESS = stringPreferencesKey("case_native_address")
        val CASE_NATIVE_MFG_ID = intPreferencesKey("case_native_mfg_id")
        val CASE_NATIVE_MFG_PREFIX_HEX = stringPreferencesKey("case_native_mfg_prefix_hex")
        val CASE_NATIVE_SERVICE_UUID = stringPreferencesKey("case_native_service_uuid")
        val CASE_NATIVE_LABEL = stringPreferencesKey("case_native_label")
        val CASE_CONNECT_GRACE_SECONDS = intPreferencesKey("case_connect_grace_seconds")
        val CASE_MISSING_TIMEOUT_SECONDS = intPreferencesKey("case_missing_timeout_seconds")
        val CASE_RSSI_THRESHOLD_DBM = intPreferencesKey("case_rssi_threshold_dbm")
        val CASE_ALERT_MODE = stringPreferencesKey("case_alert_mode")
        val CASE_ALERT_TTS_TEXT = stringPreferencesKey("case_alert_tts_text")
        val CASE_ALERT_REPEAT_COUNT = intPreferencesKey("case_alert_repeat_count")
        val CASE_ALERT_COOLDOWN_SECONDS = intPreferencesKey("case_alert_cooldown_seconds")
        val CASE_SKIP_ON_TRUSTED_WIFI = booleanPreferencesKey("case_skip_on_trusted_wifi")
        val CASE_MOTION_ANTI_FALSE_ALARM = booleanPreferencesKey("case_motion_anti_false_alarm")

        val ENABLE_CLOSED_CASE_GUARD = booleanPreferencesKey("enable_closed_case_guard")
        val CLOSED_CASE_MISSING_TIMEOUT_SECONDS = intPreferencesKey("closed_case_missing_timeout_seconds")
        val CLOSED_CASE_RSSI_THRESHOLD_DBM = intPreferencesKey("closed_case_rssi_threshold_dbm")
        val CLOSED_CASE_ALERT_MODE = stringPreferencesKey("closed_case_alert_mode")
        val CLOSED_CASE_SKIP_ON_TRUSTED_WIFI = booleanPreferencesKey("closed_case_skip_on_trusted_wifi")
        val CLOSED_CASE_ALERT_COOLDOWN_SECONDS = intPreferencesKey("closed_case_alert_cooldown_seconds")
    }

    val settingsFlow: Flow<GuardSettings> = context.guardDataStore.data.map { prefs ->
        mapPrefsToSettings(prefs)
    }

    suspend fun getCurrentSettings(): GuardSettings = settingsFlow.first()

    suspend fun updateSettings(transform: (GuardSettings) -> GuardSettings) {
        context.guardDataStore.edit { prefs ->
            val current = mapPrefsToSettings(prefs)
            val updated = transform(current)
            writeSettingsToPrefs(prefs, updated)
        }
    }

    suspend fun addWatchedDevice(address: String, name: String) {
        updateSettings { s ->
            val normalized = address.uppercase()
            val newSet = s.watchedAddresses.map { it.uppercase() }.toMutableSet()
            val newNames = s.watchedNames.mapKeys { it.key.uppercase() }.toMutableMap()
            newSet.add(normalized)
            if (name.isNotBlank()) newNames[normalized] = name
            s.copy(watchedAddresses = newSet, watchedNames = newNames)
        }
    }

    suspend fun addRssiBeacon(address: String, name: String) {
        updateSettings { s ->
            val normalized = address.uppercase()
            val newSet = s.rssiBeaconAddresses.map { it.uppercase() }.toMutableSet()
            val newNames = s.rssiBeaconNames.mapKeys { it.key.uppercase() }.toMutableMap()
            newSet.add(normalized)
            if (name.isNotBlank()) newNames[normalized] = name
            s.copy(rssiBeaconAddresses = newSet, rssiBeaconNames = newNames)
        }
    }

    suspend fun removeRssiBeacon(address: String) {
        updateSettings { s ->
            val normalized = address.uppercase()
            val newSet = s.rssiBeaconAddresses.map { it.uppercase() }.filter { it != normalized }.toSet()
            s.copy(rssiBeaconAddresses = newSet)
        }
    }

    suspend fun toggleWatchedDevice(address: String, name: String) {
        updateSettings { s ->
            val normalized = address.uppercase()
            val newSet = s.watchedAddresses.map { it.uppercase() }.toMutableSet()
            val newNames = s.watchedNames.mapKeys { it.key.uppercase() }.toMutableMap()
            if (newSet.contains(normalized)) {
                newSet.remove(normalized)
            } else {
                newSet.add(normalized)
                if (name.isNotBlank()) newNames[normalized] = name
            }
            s.copy(watchedAddresses = newSet, watchedNames = newNames)
        }
    }

    suspend fun cacheWatchedName(address: String, name: String) {
        if (name.isBlank()) return
        val normalized = address.uppercase()
        updateSettings { s ->
            if (s.watchedNames[normalized] == name) s
            else s.copy(watchedNames = s.watchedNames + (normalized to name))
        }
    }

    suspend fun toggleCaseTriggerEarbud(address: String, name: String) {
        updateSettings { s ->
            val normalized = address.uppercase()
            val newSet = s.caseTriggerEarbudAddresses.map { it.uppercase() }.toMutableSet()
            val newNames = s.caseTriggerEarbudNames.mapKeys { it.key.uppercase() }.toMutableMap()
            if (newSet.contains(normalized)) {
                newSet.remove(normalized)
            } else {
                newSet.add(normalized)
                if (name.isNotBlank()) newNames[normalized] = name
            }
            s.copy(caseTriggerEarbudAddresses = newSet, caseTriggerEarbudNames = newNames)
        }
    }

    suspend fun bindCaseBeacon(address: String, name: String) {
        updateSettings { s ->
            s.copy(
                caseBeaconAddress = address.uppercase(),
                caseBeaconName = name.ifBlank { "耳机盒 BLE 信标 (${address.takeLast(5)})" }
            )
        }
    }

    suspend fun clearCaseBeacon() {
        updateSettings { s ->
            s.copy(caseBeaconAddress = "", caseBeaconName = "")
        }
    }

    suspend fun bindCaseNativeSignature(
        address: String,
        mfgId: Int?,
        mfgPrefixHex: String,
        serviceUuid: String?,
        label: String
    ) {
        updateSettings { s ->
            s.copy(
                caseNativeAddress = address.uppercase(),
                caseNativeMfgId = mfgId ?: -1,
                caseNativeMfgPrefixHex = mfgPrefixHex.uppercase(),
                caseNativeServiceUuid = serviceUuid?.uppercase().orEmpty(),
                caseNativeLabel = label.ifBlank { "耳机盒原生 BLE 指纹" }
            )
        }
    }

    suspend fun clearCaseNativeSignature() {
        updateSettings { s ->
            s.copy(
                caseNativeAddress = "",
                caseNativeMfgId = -1,
                caseNativeMfgPrefixHex = "",
                caseNativeServiceUuid = "",
                caseNativeLabel = ""
            )
        }
    }

    private fun mapPrefsToSettings(prefs: Preferences): GuardSettings {
        val defaults = GuardSettings()
        return GuardSettings(
            isArmed = prefs[Keys.IS_ARMED] ?: defaults.isArmed,
            snoozeUntilMs = prefs[Keys.SNOOZE_UNTIL_MS] ?: defaults.snoozeUntilMs,
            watchedAddresses = (prefs[Keys.WATCHED_ADDRESSES] ?: defaults.watchedAddresses)
                .map { it.uppercase() }
                .toSet(),
            watchedNames = parseNamesMap(prefs[Keys.WATCHED_NAMES_JSON])
                .mapKeys { it.key.uppercase() },
            monitorAllDevices = prefs[Keys.MONITOR_ALL_DEVICES] ?: defaults.monitorAllDevices,

            audioSourceType = enumOrDefault(prefs[Keys.AUDIO_SOURCE_TYPE], defaults.audioSourceType),
            sirenTone = enumOrDefault(prefs[Keys.SIREN_TONE], defaults.sirenTone),
            systemRingtoneUri = prefs[Keys.SYSTEM_RINGTONE_URI] ?: defaults.systemRingtoneUri,
            systemRingtoneTitle = prefs[Keys.SYSTEM_RINGTONE_TITLE] ?: defaults.systemRingtoneTitle,
            customAudioUri = prefs[Keys.CUSTOM_AUDIO_URI] ?: defaults.customAudioUri,
            customAudioTitle = prefs[Keys.CUSTOM_AUDIO_TITLE] ?: defaults.customAudioTitle,
            ttsText = prefs[Keys.TTS_TEXT] ?: defaults.ttsText,
            ttsRate = prefs[Keys.TTS_RATE] ?: defaults.ttsRate,
            ttsAlternateWithSiren = prefs[Keys.TTS_ALTERNATE_SIREN] ?: defaults.ttsAlternateWithSiren,
            targetVolumePercent = prefs[Keys.TARGET_VOLUME_PERCENT] ?: defaults.targetVolumePercent,
            overrideDndAndSilent = prefs[Keys.OVERRIDE_DND_SILENT] ?: defaults.overrideDndAndSilent,
            restoreVolumeAfterStop = prefs[Keys.RESTORE_VOLUME] ?: defaults.restoreVolumeAfterStop,
            forceSpeakerphone = prefs[Keys.FORCE_SPEAKERPHONE] ?: defaults.forceSpeakerphone,
            volumeRampSeconds = prefs[Keys.VOLUME_RAMP_SECONDS] ?: defaults.volumeRampSeconds,
            maxAlarmDurationSeconds = prefs[Keys.MAX_ALARM_DURATION_SECONDS] ?: defaults.maxAlarmDurationSeconds,

            showLockScreenPopup = prefs[Keys.SHOW_LOCK_SCREEN_POPUP] ?: defaults.showLockScreenPopup,
            dismissMode = enumOrDefault(prefs[Keys.DISMISS_MODE], defaults.dismissMode),
            enableVibration = prefs[Keys.ENABLE_VIBRATION] ?: defaults.enableVibration,
            vibrationPattern = enumOrDefault(prefs[Keys.VIBRATION_PATTERN], defaults.vibrationPattern),
            enableFlashlightStrobe = prefs[Keys.ENABLE_FLASHLIGHT_STROBE] ?: defaults.enableFlashlightStrobe,
            autoStopOnReconnect = prefs[Keys.AUTO_STOP_ON_RECONNECT] ?: defaults.autoStopOnReconnect,
            reconnectFeedbackBeep = prefs[Keys.RECONNECT_FEEDBACK_BEEP] ?: defaults.reconnectFeedbackBeep,

            gracePeriodSeconds = prefs[Keys.GRACE_PERIOD_SECONDS] ?: defaults.gracePeriodSeconds,
            showCountdownNotification = prefs[Keys.SHOW_COUNTDOWN_NOTIFICATION] ?: defaults.showCountdownNotification,
            unlockedBehavior = enumOrDefault(prefs[Keys.UNLOCKED_BEHAVIOR], defaults.unlockedBehavior),
            onlyTriggerWhenLocked = prefs[Keys.ONLY_TRIGGER_WHEN_LOCKED] ?: defaults.onlyTriggerWhenLocked,
            ignoreManualBluetoothOff = prefs[Keys.IGNORE_MANUAL_BT_OFF] ?: defaults.ignoreManualBluetoothOff,
            ignoreAirplaneMode = prefs[Keys.IGNORE_AIRPLANE_MODE] ?: defaults.ignoreAirplaneMode,
            pauseWhileCharging = prefs[Keys.PAUSE_WHILE_CHARGING] ?: defaults.pauseWhileCharging,
            pauseDuringPhoneCall = prefs[Keys.PAUSE_DURING_CALL] ?: defaults.pauseDuringPhoneCall,
            enableTrustedWifi = prefs[Keys.ENABLE_TRUSTED_WIFI] ?: defaults.enableTrustedWifi,
            trustedWifiSsids = prefs[Keys.TRUSTED_WIFI_SSIDS] ?: defaults.trustedWifiSsids,
            enableQuietHours = prefs[Keys.ENABLE_QUIET_HOURS] ?: defaults.enableQuietHours,
            quietStartMinutes = prefs[Keys.QUIET_START_MINUTES] ?: defaults.quietStartMinutes,
            quietEndMinutes = prefs[Keys.QUIET_END_MINUTES] ?: defaults.quietEndMinutes,
            alarmCooldownSeconds = prefs[Keys.ALARM_COOLDOWN_SECONDS] ?: defaults.alarmCooldownSeconds,

            enableRssiMonitor = prefs[Keys.ENABLE_RSSI_MONITOR] ?: defaults.enableRssiMonitor,
            rssiThresholdDbm = prefs[Keys.RSSI_THRESHOLD_DBM] ?: defaults.rssiThresholdDbm,
            rssiHoldSeconds = prefs[Keys.RSSI_HOLD_SECONDS] ?: defaults.rssiHoldSeconds,
            rssiHysteresisDbm = prefs[Keys.RSSI_HYSTERESIS_DBM] ?: defaults.rssiHysteresisDbm,
            rssiSampleIntervalSeconds = prefs[Keys.RSSI_SAMPLE_INTERVAL_SECONDS] ?: defaults.rssiSampleIntervalSeconds,
            rssiSmoothingMode = enumOrDefault(prefs[Keys.RSSI_SMOOTHING_MODE], defaults.rssiSmoothingMode),
            rssiAlarmAction = enumOrDefault(prefs[Keys.RSSI_ALARM_ACTION], defaults.rssiAlarmAction),
            rssiEscalateAfterSeconds = prefs[Keys.RSSI_ESCALATE_AFTER_SECONDS] ?: defaults.rssiEscalateAfterSeconds,
            rssiAutoStopOnRecovery = prefs[Keys.RSSI_AUTO_STOP_ON_RECOVERY] ?: defaults.rssiAutoStopOnRecovery,
            enableRssiGattChannel = prefs[Keys.ENABLE_RSSI_GATT_CHANNEL] ?: defaults.enableRssiGattChannel,
            rssiEnableScanFallback = prefs[Keys.RSSI_ENABLE_SCAN_FALLBACK] ?: defaults.rssiEnableScanFallback,
            enableRssiShizukuChannel = prefs[Keys.ENABLE_RSSI_SHIZUKU_CHANNEL] ?: defaults.enableRssiShizukuChannel,
            enableShizukuLstoEarlyAlarm = prefs[Keys.ENABLE_SHIZUKU_LSTO_EARLY_ALARM]
                ?: defaults.enableShizukuLstoEarlyAlarm,
            enableClassicFastProbe = prefs[Keys.ENABLE_CLASSIC_FAST_PROBE] ?: defaults.enableClassicFastProbe,
            classicProbeIntervalSeconds = prefs[Keys.CLASSIC_PROBE_INTERVAL_SECONDS]
                ?: defaults.classicProbeIntervalSeconds,
            rssiBeaconAddresses = prefs[Keys.RSSI_BEACON_ADDRESSES] ?: defaults.rssiBeaconAddresses,
            rssiBeaconNames = parseNamesMap(prefs[Keys.RSSI_BEACON_NAMES_JSON]),
            enableBeaconLostAlarm = prefs[Keys.ENABLE_BEACON_LOST_ALARM] ?: defaults.enableBeaconLostAlarm,
            beaconLostTimeoutSeconds = prefs[Keys.BEACON_LOST_TIMEOUT_SECONDS] ?: defaults.beaconLostTimeoutSeconds,
            rssiRespectSuppressionRules = prefs[Keys.RSSI_RESPECT_SUPPRESSION_RULES]
                ?: defaults.rssiRespectSuppressionRules,

            autoStartOnBoot = prefs[Keys.AUTO_START_ON_BOOT] ?: defaults.autoStartOnBoot,
            pollIntervalSeconds = prefs[Keys.POLL_INTERVAL_SECONDS] ?: defaults.pollIntervalSeconds,
            requireAllChannelsDisconnected = prefs[Keys.REQUIRE_ALL_CHANNELS_DISCONNECTED]
                ?: defaults.requireAllChannelsDisconnected,
            enableWatchdogAlarm = prefs[Keys.ENABLE_WATCHDOG_ALARM] ?: defaults.enableWatchdogAlarm,
            watchdogIntervalMinutes = prefs[Keys.WATCHDOG_INTERVAL_MINUTES] ?: defaults.watchdogIntervalMinutes,
            enableSilentAudioKeepAlive = prefs[Keys.ENABLE_SILENT_AUDIO_KEEPALIVE]
                ?: defaults.enableSilentAudioKeepAlive,
            enableNotificationListenerWatchdog = prefs[Keys.ENABLE_NLS_WATCHDOG]
                ?: defaults.enableNotificationListenerWatchdog,
            enableAccessibilityWatchdog = prefs[Keys.ENABLE_ACCESSIBILITY_WATCHDOG]
                ?: defaults.enableAccessibilityWatchdog,
            showDetailedNotification = prefs[Keys.SHOW_DETAILED_NOTIFICATION] ?: defaults.showDetailedNotification,

            enableCaseGuard = prefs[Keys.ENABLE_CASE_GUARD] ?: defaults.enableCaseGuard,
            caseTriggerEarbudAddresses = (prefs[Keys.CASE_TRIGGER_EARBUD_ADDRESSES] ?: defaults.caseTriggerEarbudAddresses)
                .map { it.uppercase() }
                .toSet(),
            caseTriggerEarbudNames = parseNamesMap(prefs[Keys.CASE_TRIGGER_EARBUD_NAMES_JSON])
                .mapKeys { it.key.uppercase() },
            caseDetectionTrack = enumOrDefault(prefs[Keys.CASE_DETECTION_TRACK], defaults.caseDetectionTrack),
            caseBeaconAddress = (prefs[Keys.CASE_BEACON_ADDRESS] ?: defaults.caseBeaconAddress).uppercase(),
            caseBeaconName = prefs[Keys.CASE_BEACON_NAME] ?: defaults.caseBeaconName,
            caseNativeAddress = (prefs[Keys.CASE_NATIVE_ADDRESS] ?: defaults.caseNativeAddress).uppercase(),
            caseNativeMfgId = prefs[Keys.CASE_NATIVE_MFG_ID] ?: defaults.caseNativeMfgId,
            caseNativeMfgPrefixHex = (prefs[Keys.CASE_NATIVE_MFG_PREFIX_HEX] ?: defaults.caseNativeMfgPrefixHex).uppercase(),
            caseNativeServiceUuid = (prefs[Keys.CASE_NATIVE_SERVICE_UUID] ?: defaults.caseNativeServiceUuid).uppercase(),
            caseNativeLabel = prefs[Keys.CASE_NATIVE_LABEL] ?: defaults.caseNativeLabel,
            caseConnectGraceSeconds = prefs[Keys.CASE_CONNECT_GRACE_SECONDS] ?: defaults.caseConnectGraceSeconds,
            caseMissingTimeoutSeconds = prefs[Keys.CASE_MISSING_TIMEOUT_SECONDS] ?: defaults.caseMissingTimeoutSeconds,
            caseRssiThresholdDbm = prefs[Keys.CASE_RSSI_THRESHOLD_DBM] ?: defaults.caseRssiThresholdDbm,
            caseAlertMode = enumOrDefault(prefs[Keys.CASE_ALERT_MODE], defaults.caseAlertMode),
            caseAlertTtsText = prefs[Keys.CASE_ALERT_TTS_TEXT] ?: defaults.caseAlertTtsText,
            caseAlertRepeatCount = prefs[Keys.CASE_ALERT_REPEAT_COUNT] ?: defaults.caseAlertRepeatCount,
            caseAlertCooldownSeconds = prefs[Keys.CASE_ALERT_COOLDOWN_SECONDS] ?: defaults.caseAlertCooldownSeconds,
            caseSkipOnTrustedWifi = prefs[Keys.CASE_SKIP_ON_TRUSTED_WIFI] ?: defaults.caseSkipOnTrustedWifi,
            caseMotionAntiFalseAlarm = prefs[Keys.CASE_MOTION_ANTI_FALSE_ALARM] ?: defaults.caseMotionAntiFalseAlarm,

            enableClosedCaseGuard = prefs[Keys.ENABLE_CLOSED_CASE_GUARD] ?: defaults.enableClosedCaseGuard,
            closedCaseMissingTimeoutSeconds = prefs[Keys.CLOSED_CASE_MISSING_TIMEOUT_SECONDS]
                ?: defaults.closedCaseMissingTimeoutSeconds,
            closedCaseRssiThresholdDbm = prefs[Keys.CLOSED_CASE_RSSI_THRESHOLD_DBM]
                ?: defaults.closedCaseRssiThresholdDbm,
            closedCaseAlertMode = enumOrDefault(prefs[Keys.CLOSED_CASE_ALERT_MODE], defaults.closedCaseAlertMode),
            closedCaseSkipOnTrustedWifi = prefs[Keys.CLOSED_CASE_SKIP_ON_TRUSTED_WIFI]
                ?: defaults.closedCaseSkipOnTrustedWifi,
            closedCaseAlertCooldownSeconds = prefs[Keys.CLOSED_CASE_ALERT_COOLDOWN_SECONDS]
                ?: defaults.closedCaseAlertCooldownSeconds
        )
    }

    private fun writeSettingsToPrefs(prefs: MutablePreferences, s: GuardSettings) {
        prefs[Keys.IS_ARMED] = s.isArmed
        prefs[Keys.SNOOZE_UNTIL_MS] = s.snoozeUntilMs
        prefs[Keys.WATCHED_ADDRESSES] = s.watchedAddresses.map { it.uppercase() }.toSet()
        prefs[Keys.WATCHED_NAMES_JSON] = encodeNamesMap(s.watchedNames.mapKeys { it.key.uppercase() })
        prefs[Keys.MONITOR_ALL_DEVICES] = s.monitorAllDevices

        prefs[Keys.AUDIO_SOURCE_TYPE] = s.audioSourceType.name
        prefs[Keys.SIREN_TONE] = s.sirenTone.name
        prefs[Keys.SYSTEM_RINGTONE_URI] = s.systemRingtoneUri
        prefs[Keys.SYSTEM_RINGTONE_TITLE] = s.systemRingtoneTitle
        prefs[Keys.CUSTOM_AUDIO_URI] = s.customAudioUri
        prefs[Keys.CUSTOM_AUDIO_TITLE] = s.customAudioTitle
        prefs[Keys.TTS_TEXT] = s.ttsText
        prefs[Keys.TTS_RATE] = s.ttsRate
        prefs[Keys.TTS_ALTERNATE_SIREN] = s.ttsAlternateWithSiren
        prefs[Keys.TARGET_VOLUME_PERCENT] = s.targetVolumePercent.coerceIn(10, 100)
        prefs[Keys.OVERRIDE_DND_SILENT] = s.overrideDndAndSilent
        prefs[Keys.RESTORE_VOLUME] = s.restoreVolumeAfterStop
        prefs[Keys.FORCE_SPEAKERPHONE] = s.forceSpeakerphone
        prefs[Keys.VOLUME_RAMP_SECONDS] = s.volumeRampSeconds.coerceIn(0, 30)
        prefs[Keys.MAX_ALARM_DURATION_SECONDS] = s.maxAlarmDurationSeconds.coerceAtLeast(0)

        prefs[Keys.SHOW_LOCK_SCREEN_POPUP] = s.showLockScreenPopup
        prefs[Keys.DISMISS_MODE] = s.dismissMode.name
        prefs[Keys.ENABLE_VIBRATION] = s.enableVibration
        prefs[Keys.VIBRATION_PATTERN] = s.vibrationPattern.name
        prefs[Keys.ENABLE_FLASHLIGHT_STROBE] = s.enableFlashlightStrobe
        prefs[Keys.AUTO_STOP_ON_RECONNECT] = s.autoStopOnReconnect
        prefs[Keys.RECONNECT_FEEDBACK_BEEP] = s.reconnectFeedbackBeep

        prefs[Keys.GRACE_PERIOD_SECONDS] = s.gracePeriodSeconds.coerceIn(0, 60)
        prefs[Keys.SHOW_COUNTDOWN_NOTIFICATION] = s.showCountdownNotification
        prefs[Keys.UNLOCKED_BEHAVIOR] = s.unlockedBehavior.name
        prefs[Keys.ONLY_TRIGGER_WHEN_LOCKED] = s.onlyTriggerWhenLocked
        prefs[Keys.IGNORE_MANUAL_BT_OFF] = s.ignoreManualBluetoothOff
        prefs[Keys.IGNORE_AIRPLANE_MODE] = s.ignoreAirplaneMode
        prefs[Keys.PAUSE_WHILE_CHARGING] = s.pauseWhileCharging
        prefs[Keys.PAUSE_DURING_CALL] = s.pauseDuringPhoneCall
        prefs[Keys.ENABLE_TRUSTED_WIFI] = s.enableTrustedWifi
        prefs[Keys.TRUSTED_WIFI_SSIDS] = s.trustedWifiSsids
        prefs[Keys.ENABLE_QUIET_HOURS] = s.enableQuietHours
        prefs[Keys.QUIET_START_MINUTES] = s.quietStartMinutes
        prefs[Keys.QUIET_END_MINUTES] = s.quietEndMinutes
        prefs[Keys.ALARM_COOLDOWN_SECONDS] = s.alarmCooldownSeconds.coerceIn(0, 180)

        prefs[Keys.ENABLE_RSSI_MONITOR] = s.enableRssiMonitor
        prefs[Keys.RSSI_THRESHOLD_DBM] = s.rssiThresholdDbm.coerceIn(-100, -45)
        prefs[Keys.RSSI_HOLD_SECONDS] = s.rssiHoldSeconds.coerceIn(1, 30)
        prefs[Keys.RSSI_HYSTERESIS_DBM] = s.rssiHysteresisDbm.coerceIn(2, 15)
        prefs[Keys.RSSI_SAMPLE_INTERVAL_SECONDS] = s.rssiSampleIntervalSeconds.coerceIn(1, 10)
        prefs[Keys.RSSI_SMOOTHING_MODE] = s.rssiSmoothingMode.name
        prefs[Keys.RSSI_ALARM_ACTION] = s.rssiAlarmAction.name
        prefs[Keys.RSSI_ESCALATE_AFTER_SECONDS] = s.rssiEscalateAfterSeconds.coerceIn(3, 45)
        prefs[Keys.RSSI_AUTO_STOP_ON_RECOVERY] = s.rssiAutoStopOnRecovery
        prefs[Keys.ENABLE_RSSI_GATT_CHANNEL] = s.enableRssiGattChannel
        prefs[Keys.RSSI_ENABLE_SCAN_FALLBACK] = s.rssiEnableScanFallback
        prefs[Keys.ENABLE_RSSI_SHIZUKU_CHANNEL] = s.enableRssiShizukuChannel
        prefs[Keys.ENABLE_SHIZUKU_LSTO_EARLY_ALARM] = s.enableShizukuLstoEarlyAlarm
        prefs[Keys.ENABLE_CLASSIC_FAST_PROBE] = s.enableClassicFastProbe
        prefs[Keys.CLASSIC_PROBE_INTERVAL_SECONDS] = s.classicProbeIntervalSeconds.coerceIn(3, 15)
        prefs[Keys.RSSI_BEACON_ADDRESSES] = s.rssiBeaconAddresses
        prefs[Keys.RSSI_BEACON_NAMES_JSON] = encodeNamesMap(s.rssiBeaconNames)
        prefs[Keys.ENABLE_BEACON_LOST_ALARM] = s.enableBeaconLostAlarm
        prefs[Keys.BEACON_LOST_TIMEOUT_SECONDS] = s.beaconLostTimeoutSeconds.coerceIn(10, 60)
        prefs[Keys.RSSI_RESPECT_SUPPRESSION_RULES] = s.rssiRespectSuppressionRules

        prefs[Keys.AUTO_START_ON_BOOT] = s.autoStartOnBoot
        prefs[Keys.POLL_INTERVAL_SECONDS] = s.pollIntervalSeconds.coerceIn(2, 15)
        prefs[Keys.REQUIRE_ALL_CHANNELS_DISCONNECTED] = s.requireAllChannelsDisconnected
        prefs[Keys.ENABLE_WATCHDOG_ALARM] = s.enableWatchdogAlarm
        prefs[Keys.WATCHDOG_INTERVAL_MINUTES] = s.watchdogIntervalMinutes.coerceIn(5, 60)
        prefs[Keys.ENABLE_SILENT_AUDIO_KEEPALIVE] = s.enableSilentAudioKeepAlive
        prefs[Keys.ENABLE_NLS_WATCHDOG] = s.enableNotificationListenerWatchdog
        prefs[Keys.ENABLE_ACCESSIBILITY_WATCHDOG] = s.enableAccessibilityWatchdog
        prefs[Keys.SHOW_DETAILED_NOTIFICATION] = s.showDetailedNotification

        prefs[Keys.ENABLE_CASE_GUARD] = s.enableCaseGuard
        prefs[Keys.CASE_TRIGGER_EARBUD_ADDRESSES] = s.caseTriggerEarbudAddresses.map { it.uppercase() }.toSet()
        prefs[Keys.CASE_TRIGGER_EARBUD_NAMES_JSON] = encodeNamesMap(s.caseTriggerEarbudNames.mapKeys { it.key.uppercase() })
        prefs[Keys.CASE_DETECTION_TRACK] = s.caseDetectionTrack.name
        prefs[Keys.CASE_BEACON_ADDRESS] = s.caseBeaconAddress.uppercase()
        prefs[Keys.CASE_BEACON_NAME] = s.caseBeaconName
        prefs[Keys.CASE_NATIVE_ADDRESS] = s.caseNativeAddress.uppercase()
        prefs[Keys.CASE_NATIVE_MFG_ID] = s.caseNativeMfgId
        prefs[Keys.CASE_NATIVE_MFG_PREFIX_HEX] = s.caseNativeMfgPrefixHex.uppercase()
        prefs[Keys.CASE_NATIVE_SERVICE_UUID] = s.caseNativeServiceUuid.uppercase()
        prefs[Keys.CASE_NATIVE_LABEL] = s.caseNativeLabel
        prefs[Keys.CASE_CONNECT_GRACE_SECONDS] = s.caseConnectGraceSeconds.coerceIn(0, 60)
        prefs[Keys.CASE_MISSING_TIMEOUT_SECONDS] = s.caseMissingTimeoutSeconds.coerceIn(6, 60)
        prefs[Keys.CASE_RSSI_THRESHOLD_DBM] = s.caseRssiThresholdDbm.coerceIn(-100, -45)
        prefs[Keys.CASE_ALERT_MODE] = s.caseAlertMode.name
        prefs[Keys.CASE_ALERT_TTS_TEXT] = s.caseAlertTtsText
        prefs[Keys.CASE_ALERT_REPEAT_COUNT] = s.caseAlertRepeatCount.coerceIn(1, 5)
        prefs[Keys.CASE_ALERT_COOLDOWN_SECONDS] = s.caseAlertCooldownSeconds.coerceIn(30, 600)
        prefs[Keys.CASE_SKIP_ON_TRUSTED_WIFI] = s.caseSkipOnTrustedWifi
        prefs[Keys.CASE_MOTION_ANTI_FALSE_ALARM] = s.caseMotionAntiFalseAlarm

        prefs[Keys.ENABLE_CLOSED_CASE_GUARD] = s.enableClosedCaseGuard
        prefs[Keys.CLOSED_CASE_MISSING_TIMEOUT_SECONDS] = s.closedCaseMissingTimeoutSeconds.coerceIn(10, 90)
        prefs[Keys.CLOSED_CASE_RSSI_THRESHOLD_DBM] = s.closedCaseRssiThresholdDbm.coerceIn(-98, -55)
        prefs[Keys.CLOSED_CASE_ALERT_MODE] = s.closedCaseAlertMode.name
        prefs[Keys.CLOSED_CASE_SKIP_ON_TRUSTED_WIFI] = s.closedCaseSkipOnTrustedWifi
        prefs[Keys.CLOSED_CASE_ALERT_COOLDOWN_SECONDS] = s.closedCaseAlertCooldownSeconds.coerceIn(30, 600)
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T {
        if (raw.isNullOrBlank()) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }

    private fun parseNamesMap(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            val result = mutableMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                result[k] = obj.optString(k, "")
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun encodeNamesMap(map: Map<String, String>): String {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }
}
