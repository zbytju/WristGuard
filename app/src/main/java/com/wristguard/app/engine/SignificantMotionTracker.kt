package com.wristguard.app.engine

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener

/**
 * Zero-permission, near-zero-power hardware motion detector backed by Android's Sensor Hub
 * one-shot trigger sensor (TYPE_SIGNIFICANT_MOTION, fallback TYPE_MOTION_DETECT).
 *
 * Used by Earbud Case Guard to distinguish genuine walking-away departures from stationary
 * desk/pocket scenarios where a charging case temporarily enters deep pulse sleep.
 */
class SignificantMotionTracker(context: Context) {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val motionSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
        ?: sensorManager?.getDefaultSensor(Sensor.TYPE_MOTION_DETECT)

    private val lock = Any()

    @Volatile
    private var active: Boolean = false
    @Volatile
    private var armed: Boolean = false
    @Volatile
    private var lastMotionMs: Long = 0L

    private val triggerListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            synchronized(lock) {
                lastMotionMs = System.currentTimeMillis()
                armed = false
            }
        }
    }

    fun isHardwareSupported(): Boolean = motionSensor != null

    fun setActive(enabled: Boolean) {
        synchronized(lock) {
            if (enabled == active) {
                if (enabled) ensureArmedIfCooledDownLocked(System.currentTimeMillis())
                return
            }
            active = enabled
            if (enabled) {
                ensureArmedIfCooledDownLocked(System.currentTimeMillis())
            } else {
                cancelLocked()
            }
        }
    }

    /**
     * Returns true if significant walking/carrying motion was detected within [windowMs],
     * or if the device lacks a hardware motion trigger sensor (fail-safe: never delay alerts).
     */
    fun hasMovedRecently(
        nowMs: Long = System.currentTimeMillis(),
        windowMs: Long = RECENT_MOTION_WINDOW_MS
    ): Boolean {
        val sensor = motionSensor ?: return true
        synchronized(lock) {
            if (active && sensor != null) {
                ensureArmedIfCooledDownLocked(nowMs)
            }
            val last = lastMotionMs
            return last > 0L && (nowMs - last) in 0L..windowMs
        }
    }

    fun stop() {
        setActive(false)
    }

    private fun ensureArmedIfCooledDownLocked(nowMs: Long) {
        val sensor = motionSensor ?: return
        val sm = sensorManager ?: return
        if (armed) return
        if (lastMotionMs > 0L && (nowMs - lastMotionMs) < REARM_COOLDOWN_MS) return
        val ok = runCatching { sm.requestTriggerSensor(triggerListener, sensor) }.getOrDefault(false)
        armed = ok
    }

    private fun cancelLocked() {
        val sensor = motionSensor ?: return
        val sm = sensorManager ?: return
        if (armed) {
            runCatching { sm.cancelTriggerSensor(triggerListener, sensor) }
            armed = false
        }
    }

    companion object {
        const val RECENT_MOTION_WINDOW_MS = 90_000L
        private const val REARM_COOLDOWN_MS = 15_000L
    }
}
