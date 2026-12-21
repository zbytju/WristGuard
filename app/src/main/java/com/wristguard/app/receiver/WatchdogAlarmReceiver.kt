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

class WatchdogAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = WristGuardApp.instance
                val settings = app.settingsRepository.getCurrentSettings()
                when (action) {
                    ACTION_WATCHDOG_TICK -> {
                        if (!GuardForegroundService.isRunning) {
                            app.eventLogRepository.add(
                                LogCategory.KEEPALIVE,
                                "AlarmManager 定时守护拉活服务",
                                "间隔 ${settings.watchdogIntervalMinutes} 分钟"
                            )
                            GuardForegroundService.start(context, "alarm_watchdog")
                        } else {
                            GuardForegroundService.sendCommand(context, GuardForegroundService.CMD_HEARTBEAT)
                        }
                        if (settings.enableWatchdogAlarm) {
                            KeepAliveWatchdog.scheduleNextAlarmWatchdog(context, settings.watchdogIntervalMinutes)
                        }
                    }
                    ACTION_SNOOZE_EXPIRED -> {
                        app.settingsRepository.updateSettings { it.copy(snoozeUntilMs = 0L) }
                        app.eventLogRepository.add(LogCategory.SYSTEM, "临时小睡到期，已自动恢复警戒")
                        GuardForegroundService.start(context, "snooze_expired")
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_WATCHDOG_TICK = "com.wristguard.app.ACTION_WATCHDOG_TICK"
        const val ACTION_SNOOZE_EXPIRED = "com.wristguard.app.ACTION_SNOOZE_EXPIRED"
    }
}
