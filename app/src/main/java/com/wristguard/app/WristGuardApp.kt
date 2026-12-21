package com.wristguard.app

import android.app.Application
import com.wristguard.app.data.EventLogRepository
import com.wristguard.app.data.SettingsRepository
import com.wristguard.app.engine.AlarmEngine
import com.wristguard.app.notification.GuardNotificationHelper

class WristGuardApp : Application() {
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var eventLogRepository: EventLogRepository
        private set
    lateinit var alarmEngine: AlarmEngine
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settingsRepository = SettingsRepository(this)
        eventLogRepository = EventLogRepository(this)
        alarmEngine = AlarmEngine(this, eventLogRepository)
        GuardNotificationHelper.ensureChannels(this)
    }

    companion object {
        @Volatile
        lateinit var instance: WristGuardApp
            private set
    }
}
