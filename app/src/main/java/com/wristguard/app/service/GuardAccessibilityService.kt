package com.wristguard.app.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.wristguard.app.WristGuardApp
import com.wristguard.app.data.GuardStateHolder
import com.wristguard.app.data.LogCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Layer 4 extreme anti-kill anchor: System-bound AccessibilityService.
 * Configured with canRetrieveWindowContent="false" so zero screen content is ever read.
 */
class GuardAccessibilityService : AccessibilityService() {

    @Volatile
    private var lastCheckMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        GuardStateHolder.update { it.copy(accessibilityServiceBound = true) }
        reviveGuardIfNeeded("无障碍防杀守护已系统绑定")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()
        if (now - lastCheckMs < 15_000L) return
        lastCheckMs = now
        if (!GuardForegroundService.isRunning) {
            reviveGuardIfNeeded("无障碍守护层检测到主服务中断，立即拉活")
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        GuardStateHolder.update { it.copy(accessibilityServiceBound = false) }
        super.onDestroy()
    }

    private fun reviveGuardIfNeeded(reason: String) {
        CoroutineScope(Dispatchers.IO).launch {
            val app = runCatching { WristGuardApp.instance }.getOrNull() ?: return@launch
            val settings = app.settingsRepository.getCurrentSettings()
            if (settings.enableAccessibilityWatchdog && !GuardForegroundService.isRunning) {
                app.eventLogRepository.add(LogCategory.KEEPALIVE, reason)
                GuardForegroundService.start(this@GuardAccessibilityService, "accessibility_watchdog")
            }
        }
    }
}
