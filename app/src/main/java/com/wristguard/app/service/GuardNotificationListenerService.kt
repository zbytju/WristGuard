package com.wristguard.app.service

import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.wristguard.app.WristGuardApp
import com.wristguard.app.data.GuardStateHolder
import com.wristguard.app.data.LogCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Layer 3 keep-alive: System-managed NotificationListenerService binding.
 * Does not inspect or store user notifications; solely serves as a system-bound resurrection anchor.
 */
class GuardNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        GuardStateHolder.update { it.copy(notificationListenerBound = true) }
        reviveGuardIfNeeded("通知监听守护已系统绑定")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        GuardStateHolder.update { it.copy(notificationListenerBound = false) }
        runCatching {
            requestRebind(ComponentName(this, GuardNotificationListenerService::class.java))
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Lightweight resurrection check only if our foreground service was somehow killed
        if (!GuardForegroundService.isRunning) {
            reviveGuardIfNeeded("通知监听层检测到守护中断，自动拉活")
        }
    }

    private fun reviveGuardIfNeeded(reason: String) {
        CoroutineScope(Dispatchers.IO).launch {
            val app = runCatching { WristGuardApp.instance }.getOrNull() ?: return@launch
            val settings = app.settingsRepository.getCurrentSettings()
            if (settings.enableNotificationListenerWatchdog && !GuardForegroundService.isRunning) {
                app.eventLogRepository.add(LogCategory.KEEPALIVE, reason)
                GuardForegroundService.start(this@GuardNotificationListenerService, "nls_watchdog")
            }
        }
    }
}
