package com.wristguard.app.engine

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional extreme anti-kill layer: keeps an ultra-low-overhead silent PCM AudioTrack active
 * so aggressive OEM power managers recognize the process as active media/audio work.
 * Automatically paused while a real alarm is playing.
 */
class SilentKeepAliveAudio {
    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        workerThread = Thread({
            var track: AudioTrack? = null
            try {
                val sampleRate = 8000
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(1024)
                val silentChunk = ShortArray(minBuf)

                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                track.setVolume(0f)
                track.play()

                while (running.get()) {
                    track.write(silentChunk, 0, silentChunk.size)
                    Thread.sleep(250)
                }
            } catch (_: Throwable) {
                // Gracefully exit on interrupt or audio focus conflict
            } finally {
                runCatching { track?.stop() }
                runCatching { track?.release() }
                running.set(false)
            }
        }, "WristGuard-SilentKeepAlive").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        workerThread?.interrupt()
        workerThread = null
    }

    fun isRunning(): Boolean = running.get()
}
