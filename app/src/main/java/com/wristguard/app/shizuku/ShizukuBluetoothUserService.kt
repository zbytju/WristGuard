package com.wristguard.app.shizuku

import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged shell process (UID 2000).
 * Provides read-only access to `dumpsys bluetooth_manager` for inspecting
 * Classic BR/EDR & BLE connection handles, hidden GATT links, and stack-level RSSI.
 */
@Keep
class ShizukuBluetoothUserService : IShizukuBluetoothService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun dumpBluetoothManager(): String {
        return streamFilteredBluetoothDump()
    }

    override fun probeBluetoothInfo(macAddress: String): String {
        val dump = dumpBluetoothManager()
        if (dump.isBlank()) return ""
        val normalized = macAddress.trim().uppercase()
        val tail = normalized.takeLast(5) // e.g. "00:23" matches redacted XX:XX:XX:XX:00:23
        val lines = dump.lines()
        val out = StringBuilder()
        for (i in lines.indices) {
            val line = lines[i]
            val upper = line.uppercase()
            val relevant = (normalized.isNotBlank() && upper.contains(normalized)) ||
                (tail.length == 5 && upper.contains(tail)) ||
                upper.contains("GATT") && upper.contains("CONNECTED") ||
                upper.contains("RSSI")
            if (relevant) {
                val start = (i - 1).coerceAtLeast(0)
                val end = (i + 2).coerceAtMost(lines.lastIndex)
                for (j in start..end) {
                    out.append(lines[j]).append('\n')
                }
                if (out.length > 16_000) break
            }
        }
        return out.toString()
    }

    /**
     * Streams the full `dumpsys bluetooth_manager` to EOF inside UID-2000 shell process and
     * keeps all connection/ACL/GATT/RSSI/MAC context lines plus a dedicated ring of the latest
     * BQR (`Approach LSTO` / `Choppy` / `RemoteDevAddr:`) events, preventing truncation on phones
     * whose dumpsys exceeds 400KB+ while staying well below Android's 1MB Binder transaction limit.
     */
    private fun streamFilteredBluetoothDump(): String {
        return runCatching {
            val process = ProcessBuilder("dumpsys", "bluetooth_manager")
                .redirectErrorStream(true)
                .start()
            val mainBuf = StringBuilder(32_768)
            val bqrRing = ArrayDeque<String>(64)
            var trail = 0
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    val upper = line.uppercase()
                    val isBqr = upper.contains("APPROACH LSTO") ||
                        upper.contains("CHOPPY") ||
                        upper.contains("REMOTEDEVADDR:")
                    if (isBqr) {
                        if (bqrRing.size >= 80) bqrRing.removeFirst()
                        bqrRing.addLast(line)
                    } else if (mainBuf.length < MAX_MAIN_CHARS) {
                        val interesting = upper.contains("ACL BR/EDR") ||
                            upper.contains("RSSI") ||
                            upper.contains("GATT") ||
                            upper.contains("STATE_CONNECTED") ||
                            upper.contains("CONNECTED=TRUE") ||
                            upper.contains("ACL_CONNECTED") ||
                            upper.contains("HID_CONN_STATE_CONNECTED") ||
                            upper.contains("XX:XX:XX:XX:") ||
                            MAC_REGEX.containsMatchIn(line)
                        if (interesting) {
                            mainBuf.append(line).append('\n')
                            trail = 3
                        } else if (trail > 0) {
                            mainBuf.append(line).append('\n')
                            trail--
                        }
                    }
                    line = reader.readLine()
                }
            }
            process.waitFor(4, TimeUnit.SECONDS)
            process.destroy()
            if (bqrRing.isNotEmpty()) {
                mainBuf.append("\n--- BQR TAIL ---\n")
                bqrRing.forEach { mainBuf.append(it).append('\n') }
            }
            mainBuf.toString()
        }.getOrDefault("")
    }

    companion object {
        private const val MAX_MAIN_CHARS = 140_000
        private val MAC_REGEX = Regex("\\b[0-9A-F]{2}(?::[0-9A-F]{2}){5}\\b", RegexOption.IGNORE_CASE)
    }
}
