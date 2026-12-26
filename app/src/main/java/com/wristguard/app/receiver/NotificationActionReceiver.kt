package com.wristguard.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.wristguard.app.WristGuardApp
import com.wristguard.app.data.LogCategory
import com.wristguard.app.service.GuardForegroundService
import com.wristguard.app.service.KeepAliveWatchdog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = WristGuardApp.instance
                when (action) {
                    ACTION_TOGGLE_ARMED -> {
                        var nowArmed = true
                        app.settingsRepository.updateSettings { s ->
                            nowArmed = !s.isArmed
                            s.copy(isArmed = nowArmed, snoozeUntilMs = 0L)
                        }
                        if (!nowArmed) {
                            app.alarmEngine.stopAlarm(manualDismiss = true, reason = "通知栏关闭警戒")
                        }
                        app.eventLogRepository.add(
                            LogCategory.SYSTEM,
                            if (nowArmed) "通知栏一键启用警戒" else "通知栏一键暂停警戒"
                        )
                        GuardForegroundService.sendCommand(context, GuardForegroundService.CMD_REFRESH)
                    }
                    ACTION_SNOOZE_30M -> {
                        val until = System.currentTimeMillis() + 30 * 60_000L
                        app.settingsRepository.updateSettings { s ->
                            s.copy(isArmed = true, snoozeUntilMs = until)
                        }
                        KeepAliveWatchdog.scheduleSnoozeResume(context, until)
                        app.eventLogRepository.add(LogCategory.SYSTEM, "通知栏触发临时小睡 30 分钟")
                        GuardForegroundService.sendCommand(context, GuardForegroundService.CMD_CANCEL_COUNTDOWN)
                    }
                    ACTION_CANCEL_SNOOZE -> {
                        app.settingsRepository.updateSettings { s ->
                            s.copy(isArmed = true, snoozeUntilMs = 0L)
                        }
                        app.eventLogRepository.add(LogCategory.SYSTEM, "通知栏提前结束小睡并恢复警戒")
                        GuardForegroundService.sendCommand(context, GuardForegroundService.CMD_REFRESH)
                    }
                    ACTION_STOP_ALARM -> {
                        app.alarmEngine.stopAlarm(manualDismiss = true, reason = "通知栏停止警报")
                        GuardForegroundService.sendCommand(context, GuardForegroundService.CMD_REFRESH)
                    }
                    ACTION_CANCEL_COUNTDOWN -> {
                        app.eventLogRepository.add(LogCategory.SYSTEM, "通知栏取消防抖倒计时")
                        GuardForegroundService.sendCommand(context, GuardForegroundService.CMD_CANCEL_COUNTDOWN)
                    }
                    ACTION_DISMISS_CASE_SESSION -> {
                        app.alarmEngine.stopEarbudCaseReminder(cancelNotification = true)
                        app.eventLogRepository.add(LogCategory.CASE_GUARD, "通知栏已忽略本次佩戴的耳机盒提醒")
                        GuardForegroundService.sendCommand(context, GuardForegroundService.CMD_DISMISS_CASE_SESSION)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE_ARMED = "com.wristguard.app.ACTION_TOGGLE_ARMED"
        const val ACTION_SNOOZE_30M = "com.wristguard.app.ACTION_SNOOZE_30M"
        const val ACTION_CANCEL_SNOOZE = "com.wristguard.app.ACTION_CANCEL_SNOOZE"
        const val ACTION_STOP_ALARM = "com.wristguard.app.ACTION_STOP_ALARM"
        const val ACTION_CANCEL_COUNTDOWN = "com.wristguard.app.ACTION_CANCEL_COUNTDOWN"
        const val ACTION_DISMISS_CASE_SESSION = "com.wristguard.app.ACTION_DISMISS_CASE_SESSION"
    }
}
