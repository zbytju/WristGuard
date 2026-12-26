package com.wristguard.app.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.wristguard.app.MainActivity
import com.wristguard.app.R
import com.wristguard.app.data.GuardRuntimeState
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.receiver.NotificationActionReceiver
import com.wristguard.app.ui.alarm.LockScreenAlarmActivity

object GuardNotificationHelper {

    const val CHANNEL_PERSISTENT = "guard_persistent_channel"
    const val CHANNEL_ALARM = "guard_alarm_channel"
    const val CHANNEL_GENTLE = "guard_gentle_channel"

    const val NOTIF_ID_PERSISTENT = 1001
    const val NOTIF_ID_ALARM = 1002
    const val NOTIF_ID_GENTLE = 1003
    const val NOTIF_ID_CASE_ALERT = 1004

    @Volatile
    private var lastPersistentRenderKey: String = ""

    private data class PersistentRenderSpec(
        val title: String,
        val subtitle: String,
        val isRinging: Boolean,
        val actionMode: String
    ) {
        fun key(): String = "$title|$subtitle|$isRinging|$actionMode"
    }

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val persistent = NotificationChannel(
            CHANNEL_PERSISTENT,
            "常驻后台守护状态栏",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持机守卫常驻后台并在通知栏提供一键开关警报能力"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }

        val alarm = NotificationChannel(
            CHANNEL_ALARM,
            "蓝牙断连紧急防丢警报",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "锁屏强提醒与紧急防丢警报通道"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
            enableVibration(false) // Managed precisely by AlarmEngine
            setSound(null, null)   // Managed precisely by AlarmEngine
        }

        val gentle = NotificationChannel(
            CHANNEL_GENTLE,
            "温和断连与状态提示",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "手机解锁状态断连或防抖倒计时提示"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        nm.createNotificationChannel(persistent)
        nm.createNotificationChannel(alarm)
        nm.createNotificationChannel(gentle)
    }

    private fun computePersistentSpec(
        settings: GuardSettings,
        state: GuardRuntimeState
    ): PersistentRenderSpec {
        val now = System.currentTimeMillis()
        val snoozed = settings.isSnoozed(now)
        val isRinging = state.activeAlarmDeviceName != null
        val isCountdown = state.countdownDeviceName != null && state.countdownRemainingSec > 0

        val watchedOnline = state.knownDevices
            .filter { (settings.monitorAllDevices || it.isWatched) && it.isConnected }

        val title = when {
            isRinging -> "⚠️ 防丢警报响铃中：${state.activeAlarmDeviceName}"
            isCountdown -> "⏳ ${state.countdownDeviceName} 断开，${state.countdownRemainingSec}秒后报警"
            state.rssiWarningStatusText != null && settings.isArmed && !snoozed ->
                "📶 ${state.rssiWarningDeviceName ?: "手表"} · ${state.rssiWarningStatusText}"
            !settings.isArmed -> "机守卫 · 警报已关闭（后台守护中）"
            snoozed -> {
                val mins = ((settings.snoozeUntilMs - now) / 60_000L).coerceAtLeast(1L)
                "机守卫 · 小睡暂停中（余 ${mins} 分钟）"
            }
            !state.isBluetoothEnabled -> "机守卫 · 手机蓝牙未开启"
            watchedOnline.size == 1 -> {
                val d = watchedOnline.first()
                val rssiSuffix = d.rssiDbm?.let { " · ${it} dBm" } ?: ""
                "机守卫 · 已布防（${d.name}${rssiSuffix}）"
            }
            watchedOnline.size > 1 -> "机守卫 · 已布防（${watchedOnline.size} 台设备在线）"
            settings.enableCaseGuard && state.caseGuard.activeEarbudName != null ->
                "机守卫 · 耳机盒守护中（${state.caseGuard.activeEarbudName}）"
            settings.enableClosedCaseGuard && state.caseGuard.phase == com.wristguard.app.data.CaseGuardPhase.CLOSED_PROTECTED_NEAR ->
                "机守卫 · 合盖整盒守护中（${state.caseGuard.caseRssiDbm?.let { "${it} dBm" } ?: "在身"}）"
            settings.watchedAddresses.isEmpty() && !settings.monitorAllDevices -> "机守卫 · 请选择要监控的设备"
            else -> "机守卫 · 已布防（等待监控设备连接）"
        }

        val subtitle = when {
            isRinging -> "点击立即停止警报，或让手表重新靠近手机"
            isCountdown -> "设备若在倒计时内重连将自动取消报警"
            state.suppressionStatus != null && settings.isArmed && !snoozed ->
                "当前规则暂停：${state.suppressionStatus}"
            !settings.isArmed -> "点下方「启用警戒」即可随时恢复断连报警"
            settings.showDetailedNotification -> {
                val modeText = if (settings.monitorAllDevices) "全部设备" else "已监控 ${settings.watchedAddresses.size} 台"
                val rssiText = if (settings.enableRssiMonitor) " · 弱信号<${settings.rssiThresholdDbm}dBm" else ""
                val caseText = when {
                    settings.enableCaseGuard && state.caseGuard.activeEarbudName != null ->
                        " · 耳机盒:${state.caseGuard.phase.label}"
                    settings.enableClosedCaseGuard ->
                        " · 合盖盒:${state.caseGuard.phase.label}"
                    else -> ""
                }
                "$modeText · 防抖${settings.gracePeriodSeconds}秒$rssiText$caseText"
            }
            else -> "实时监听蓝牙断连中"
        }

        val actionMode = when {
            isRinging -> "RINGING"
            isCountdown -> "COUNTDOWN"
            !settings.isArmed -> "DISARMED"
            snoozed -> "SNOOZED"
            else -> "ARMED"
        }

        return PersistentRenderSpec(title = title, subtitle = subtitle, isRinging = isRinging, actionMode = actionMode)
    }

    fun buildPersistentNotification(
        context: Context,
        settings: GuardSettings,
        state: GuardRuntimeState
    ): Notification {
        val spec = computePersistentSpec(settings, state)
        lastPersistentRenderKey = spec.key()
        return buildPersistentNotificationFromSpec(context, spec)
    }

    private fun buildPersistentNotificationFromSpec(
        context: Context,
        spec: PersistentRenderSpec
    ): Notification {
        ensureChannels(context)

        val openAppIntent = PendingIntent.getActivity(
            context,
            10,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_PERSISTENT)
            .setSmallIcon(if (spec.isRinging) R.drawable.ic_stat_alarm else R.drawable.ic_stat_shield)
            .setContentTitle(spec.title)
            .setContentText(spec.subtitle)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        when (spec.actionMode) {
            "RINGING" -> {
                builder.addAction(
                    0,
                    "立即停止警报",
                    actionPendingIntent(context, NotificationActionReceiver.ACTION_STOP_ALARM, 101)
                )
            }
            "COUNTDOWN" -> {
                builder.addAction(
                    0,
                    "取消本次报警",
                    actionPendingIntent(context, NotificationActionReceiver.ACTION_CANCEL_COUNTDOWN, 102)
                )
                builder.addAction(
                    0,
                    "暂停警戒",
                    actionPendingIntent(context, NotificationActionReceiver.ACTION_TOGGLE_ARMED, 103)
                )
            }
            "DISARMED" -> {
                builder.addAction(
                    0,
                    "启用警戒",
                    actionPendingIntent(context, NotificationActionReceiver.ACTION_TOGGLE_ARMED, 104)
                )
            }
            "SNOOZED" -> {
                builder.addAction(
                    0,
                    "恢复警戒",
                    actionPendingIntent(context, NotificationActionReceiver.ACTION_CANCEL_SNOOZE, 105)
                )
                builder.addAction(
                    0,
                    "关闭警戒",
                    actionPendingIntent(context, NotificationActionReceiver.ACTION_TOGGLE_ARMED, 106)
                )
            }
            else -> {
                builder.addAction(
                    0,
                    "暂停警戒",
                    actionPendingIntent(context, NotificationActionReceiver.ACTION_TOGGLE_ARMED, 107)
                )
                builder.addAction(
                    0,
                    "小睡30分",
                    actionPendingIntent(context, NotificationActionReceiver.ACTION_SNOOZE_30M, 108)
                )
            }
        }

        return builder.build()
    }

    fun updatePersistentNotification(
        context: Context,
        settings: GuardSettings,
        state: GuardRuntimeState
    ) {
        val spec = computePersistentSpec(settings, state)
        val key = spec.key()
        if (key == lastPersistentRenderKey) return
        lastPersistentRenderKey = key
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.notify(NOTIF_ID_PERSISTENT, buildPersistentNotificationFromSpec(context, spec))
        }
    }

    fun showAlarmNotification(
        context: Context,
        deviceName: String,
        reason: String,
        isRssiTrigger: Boolean = false
    ) {
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val fullScreenIntent = PendingIntent.getActivity(
            context,
            201,
            Intent(context, LockScreenAlarmActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(LockScreenAlarmActivity.EXTRA_DEVICE_NAME, deviceName)
                putExtra(LockScreenAlarmActivity.EXTRA_REASON, reason)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = actionPendingIntent(context, NotificationActionReceiver.ACTION_STOP_ALARM, 202)
        val title = if (isRssiTrigger) {
            "⚠️ 弱信号防丢警报：$deviceName 信号过弱！"
        } else {
            "⚠️ 防丢警报：$deviceName 已断开！"
        }

        val notif = NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(title)
            .setContentText("$reason · 请检查手机是否忘带")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(fullScreenIntent, true)
            .setContentIntent(fullScreenIntent)
            .addAction(0, "立即停止警报", stopIntent)
            .build()

        runCatching { nm.notify(NOTIF_ID_ALARM, notif) }
    }

    fun cancelAlarmNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.cancel(NOTIF_ID_ALARM) }
    }

    fun showGentleDisconnectNotification(context: Context, deviceName: String, detail: String) {
        showGentleNotification(context, "设备断开提醒：$deviceName", detail)
    }

    fun showGentleRssiNotification(context: Context, deviceName: String, detail: String) {
        showGentleNotification(context, "弱信号提醒：$deviceName", detail)
    }

    fun showEarbudCaseAlertNotification(context: Context, title: String, detail: String) {
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val openApp = PendingIntent.getActivity(
            context,
            302,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val dismissSession = actionPendingIntent(
            context,
            NotificationActionReceiver.ACTION_DISMISS_CASE_SESSION,
            303
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_GENTLE)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .addAction(0, "我知道了（本次佩戴忽略）", dismissSession)
            .build()
        runCatching { nm.notify(NOTIF_ID_CASE_ALERT, notif) }
    }

    fun cancelEarbudCaseAlertNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.cancel(NOTIF_ID_CASE_ALERT) }
    }

    private fun showGentleNotification(context: Context, title: String, detail: String) {
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val openApp = PendingIntent.getActivity(
            context,
            301,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_GENTLE)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(title)
            .setContentText(detail)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()
        runCatching { nm.notify(NOTIF_ID_GENTLE, notif) }
    }

    private fun actionPendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
