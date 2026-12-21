package com.wristguard.app.engine

import android.content.Context
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.UnlockedBehavior

sealed interface DisconnectDecision {
    data object TriggerAlarm : DisconnectDecision
    data class GentleNotify(val reason: String) : DisconnectDecision
    data class Suppress(val reason: String) : DisconnectDecision
}

object GuardRuleEvaluator {

    fun currentEnvironmentSuppression(context: Context, settings: GuardSettings): String? {
        val now = System.currentTimeMillis()
        if (!settings.isArmed) return "已手动暂停警戒"
        if (settings.isSnoozed(now)) {
            val minsLeft = ((settings.snoozeUntilMs - now) / 60_000L).coerceAtLeast(1L)
            return "小睡暂停中（剩余约 ${minsLeft} 分钟）"
        }
        if (settings.ignoreAirplaneMode && SystemContextHelper.isAirplaneModeOn(context)) {
            return "飞行模式自动暂停"
        }
        if (settings.pauseWhileCharging && SystemContextHelper.isCharging(context)) {
            return "充电状态自动暂停"
        }
        if (settings.enableQuietHours &&
            SystemContextHelper.isWithinQuietHours(settings.quietStartMinutes, settings.quietEndMinutes)
        ) {
            return "免打扰时段自动暂停"
        }
        if (settings.enableTrustedWifi && settings.trustedWifiSsids.isNotEmpty()) {
            val ssid = SystemContextHelper.getCurrentWifiSsid(context)
            if (ssid != null && settings.trustedWifiSsids.any { it.equals(ssid, ignoreCase = true) }) {
                return "已连可信 Wi-Fi ($ssid)"
            }
        }
        return null
    }

    fun evaluateDisconnect(
        context: Context,
        settings: GuardSettings,
        lastDismissedAtMs: Long,
        bluetoothAdapterEnabled: Boolean
    ): DisconnectDecision {
        val now = System.currentTimeMillis()
        if (!settings.isArmed) {
            return DisconnectDecision.Suppress("警戒总开关未开启")
        }
        if (settings.isSnoozed(now)) {
            return DisconnectDecision.Suppress("处于临时小睡暂停期间")
        }
        if (settings.ignoreManualBluetoothOff && !bluetoothAdapterEnabled) {
            return DisconnectDecision.Suppress("检测到手机蓝牙已主动关闭")
        }
        if (settings.ignoreAirplaneMode && SystemContextHelper.isAirplaneModeOn(context)) {
            return DisconnectDecision.Suppress("手机处于飞行模式")
        }
        if (settings.pauseWhileCharging && SystemContextHelper.isCharging(context)) {
            return DisconnectDecision.Suppress("手机正在充电（充电免打扰）")
        }
        if (settings.pauseDuringPhoneCall && SystemContextHelper.isInPhoneCall(context)) {
            return DisconnectDecision.Suppress("正在通话中（通话免打扰）")
        }
        if (settings.enableQuietHours &&
            SystemContextHelper.isWithinQuietHours(settings.quietStartMinutes, settings.quietEndMinutes)
        ) {
            return DisconnectDecision.Suppress("处于免打扰时间段内")
        }
        if (settings.enableTrustedWifi && settings.trustedWifiSsids.isNotEmpty()) {
            val ssid = SystemContextHelper.getCurrentWifiSsid(context)
            if (ssid != null && settings.trustedWifiSsids.any { it.equals(ssid, ignoreCase = true) }) {
                return DisconnectDecision.Suppress("连接在可信 Wi-Fi「$ssid」中")
            }
        }
        if (settings.alarmCooldownSeconds > 0 &&
            lastDismissedAtMs > 0L &&
            (now - lastDismissedAtMs) < settings.alarmCooldownSeconds * 1000L
        ) {
            return DisconnectDecision.Suppress("处于手动关闭后的冷却期内")
        }

        val locked = SystemContextHelper.isScreenLocked(context)
        if (!locked) {
            if (settings.onlyTriggerWhenLocked) {
                return DisconnectDecision.Suppress("当前处于解锁使用状态（已开启仅锁屏报警）")
            }
            return when (settings.unlockedBehavior) {
                UnlockedBehavior.IGNORE -> DisconnectDecision.Suppress("当前已解锁使用手机，自动忽略")
                UnlockedBehavior.GENTLE_NOTIFICATION -> DisconnectDecision.GentleNotify("手机已解锁，改为温和通知提醒")
                UnlockedBehavior.ALARM_ANYWAY -> DisconnectDecision.TriggerAlarm
            }
        }

        return DisconnectDecision.TriggerAlarm
    }
}
