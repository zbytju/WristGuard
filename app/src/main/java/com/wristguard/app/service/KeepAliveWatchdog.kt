package com.wristguard.app.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.wristguard.app.WristGuardApp
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.LogCategory
import com.wristguard.app.engine.SystemContextHelper
import com.wristguard.app.receiver.WatchdogAlarmReceiver
import java.util.concurrent.TimeUnit

object KeepAliveWatchdog {

    private const val WORK_NAME = "wristguard_keepalive_periodic_work"
    private const val REQ_WATCHDOG = 7001
    private const val REQ_SNOOZE_END = 7002

    fun scheduleAll(context: Context, settings: GuardSettings) {
        scheduleWorkManager(context)
        if (settings.enableWatchdogAlarm) {
            scheduleNextAlarmWatchdog(context, settings.watchdogIntervalMinutes)
        } else {
            cancelAlarmWatchdog(context)
        }
        if (settings.isSnoozed()) {
            scheduleSnoozeResume(context, settings.snoozeUntilMs)
        }
    }

    fun scheduleWorkManager(context: Context) {
        val request = PeriodicWorkRequestBuilder<KeepAliveWorker>(15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun scheduleNextAlarmWatchdog(context: Context, intervalMinutes: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intervalMs = intervalMinutes.coerceIn(5, 60) * 60_000L
        val triggerAt = SystemClock.elapsedRealtime() + intervalMs
        val pi = PendingIntent.getBroadcast(
            context,
            REQ_WATCHDOG,
            Intent(context, WatchdogAlarmReceiver::class.java).apply {
                action = WatchdogAlarmReceiver.ACTION_WATCHDOG_TICK
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }
    }

    fun cancelAlarmWatchdog(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = PendingIntent.getBroadcast(
            context,
            REQ_WATCHDOG,
            Intent(context, WatchdogAlarmReceiver::class.java).apply {
                action = WatchdogAlarmReceiver.ACTION_WATCHDOG_TICK
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
    }

    fun scheduleSnoozeResume(context: Context, resumeAtWallMs: Long) {
        if (resumeAtWallMs <= System.currentTimeMillis()) return
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = PendingIntent.getBroadcast(
            context,
            REQ_SNOOZE_END,
            Intent(context, WatchdogAlarmReceiver::class.java).apply {
                action = WatchdogAlarmReceiver.ACTION_SNOOZE_EXPIRED
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, resumeAtWallMs, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, resumeAtWallMs, pi)
            }
        }
    }
}

class KeepAliveWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? WristGuardApp ?: return Result.success()
        val settings = app.settingsRepository.getCurrentSettings()
        if (!GuardForegroundService.isRunning && SystemContextHelper.hasBluetoothPermissions(applicationContext)) {
            app.eventLogRepository.add(LogCategory.KEEPALIVE, "WorkManager 守护拉活触发", "检测到前台服务未运行，正在恢复")
            GuardForegroundService.start(applicationContext, "workmanager_revive")
        }
        if (settings.enableWatchdogAlarm) {
            KeepAliveWatchdog.scheduleNextAlarmWatchdog(applicationContext, settings.watchdogIntervalMinutes)
        }
        return Result.success()
    }
}
