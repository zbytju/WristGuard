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

class SystemEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = WristGuardApp.instance
                val settings = app.settingsRepository.getCurrentSettings()
                when (action) {
                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_LOCKED_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED,
                    "android.intent.action.QUICKBOOT_POWERON",
                    "com.htc.intent.action.QUICKBOOT_POWERON" -> {
                        if (settings.autoStartOnBoot) {
                            app.eventLogRepository.add(LogCategory.KEEPALIVE, "系统开机/更新自启触发", action)
                            GuardForegroundService.start(context, "boot_or_replace")
                            KeepAliveWatchdog.scheduleAll(context, settings)
                        }
                    }
                    Intent.ACTION_POWER_CONNECTED,
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        if (GuardForegroundService.isRunning) {
                            GuardForegroundService.sendCommand(context, GuardForegroundService.CMD_REFRESH)
                        } else if (settings.autoStartOnBoot) {
                            GuardForegroundService.start(context, "power_event_revive")
                        }
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
