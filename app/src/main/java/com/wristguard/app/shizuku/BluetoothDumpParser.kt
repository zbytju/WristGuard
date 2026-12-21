package com.wristguard.app.shizuku

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class ShizukuDeviceProbeResult(
    val targetAddress: String,
    val rssiDbm: Int? = null,
    val discoveredBleAddresses: Set<String> = emptySet(),
    val classicConnectedHint: Boolean = false,
    val gattConnectedHint: Boolean = false,
    val approachLstoDetected: Boolean = false,
    val approachLstoTimestamp: String? = null,
    val linkPowerMode: String? = null
)

data class ShizukuBluetoothDumpAnalysis(
    val perTarget: Map<String, ShizukuDeviceProbeResult>,
    val diagnosticSummary: String
)

/**
 * Pure parser for `dumpsys bluetooth_manager` output across AOSP and OEM Android Bluetooth stacks.
 * - Accurately reads `[ACL BR/EDR:Y LE:N]` flags
 * - Parses Qualcomm/Android BT Quality Report (`Approach LSTO`, `RSSI: -83`, `RemoteDevAddr: xx:xx:xx:xx:aa:bb`)
 *   ONLY when the event timestamp is fresh (within [bqrFreshWindowMs]), preventing stale historical BQR lines
 *   from ever triggering false weak-signal alarms!
 */
object BluetoothDumpParser {

    private val macRegex = Regex("\\b([0-9A-F]{2}(?::[0-9A-F]{2}){5})\\b", RegexOption.IGNORE_CASE)
    private val rssiRegex = Regex("(?:m?rssi|link_?rssi)\\s*[=:]\\s*(-?\\d{2,3})", RegexOption.IGNORE_CASE)
    private val bqrTimestampRegex = Regex("\\b(\\d{2})-(\\d{2})\\s+(\\d{2}):(\\d{2}):(\\d{2})\\b")
    private val bleTokenRegex = Regex("\\b(BLE|GATT|BT_TRANSPORT_LE|LE_ACL)\\b", RegexOption.IGNORE_CASE)

    fun analyze(
        dumpText: String,
        targets: Map<String, String>,
        nowMs: Long = System.currentTimeMillis(),
        bqrFreshWindowMs: Long = 12_000L,
        minBqrEventMs: Map<String, Long> = emptyMap()
    ): ShizukuBluetoothDumpAnalysis {
        if (dumpText.isBlank() || targets.isEmpty()) {
            return ShizukuBluetoothDumpAnalysis(
                perTarget = emptyMap(),
                diagnosticSummary = if (dumpText.isBlank()) "蓝牙栈输出为空" else "暂无监控目标"
            )
        }

        val lines = dumpText.lines()
        val results = mutableMapOf<String, ShizukuDeviceProbeResult>()
        val summaryLines = mutableListOf<String>()
        val timeLabel = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(nowMs))

        for ((rawAddr, rawName) in targets) {
            val addr = rawAddr.trim().uppercase()
            val tail5 = if (addr.length >= 5) addr.takeLast(5) else ""
            val cleanName = rawName.trim().uppercase()
            val targetMinBqrMs = minBqrEventMs[addr] ?: 0L

            var bestRssi: Int? = null
            var classicConnected = false
            var gattConnected = false
            var approachLsto = false
            var approachLstoTs: String? = null
            var linkPowerMode: String? = null
            var bqrHistoryCount = 0
            val extraBleMacs = mutableSetOf<String>()
            var matchedLineCount = 0

            for (i in lines.indices) {
                val line = lines[i]
                val upper = line.uppercase()
                val matchesTarget = upper.contains(addr) ||
                    (tail5.length == 5 && upper.contains("XX:XX:XX:XX:$tail5")) ||
                    (cleanName.length >= 6 && upper.contains(cleanName))
                if (!matchesTarget) continue

                matchedLineCount++

                // Track latest Classic ACL power mode (SNIFF vs ACTIVE)
                if (upper.contains("POWER MODE CHANGE")) {
                    when {
                        upper.contains("==> IMMEDIATE:SNIFF") -> linkPowerMode = "SNIFF省电态"
                        upper.contains("==> IMMEDIATE:ACTIVE") -> linkPowerMode = "ACTIVE活跃态"
                    }
                }

                // Special handling for historical BT Quality Report lines (e.g. Approach LSTO / Choppy)
                val isBqrLine = upper.contains("APPROACH LSTO") ||
                    upper.contains("CHOPPY") ||
                    upper.contains("REMOTEDEVADDR:")
                if (isBqrLine) {
                    bqrHistoryCount++
                    val eventMs = parseBqrTimestampMs(line, nowMs)
                    val fresh = eventMs != null &&
                        (nowMs - eventMs) in -5_000L..bqrFreshWindowMs &&
                        (targetMinBqrMs <= 0L || eventMs >= targetMinBqrMs)
                    if (fresh) {
                        val rssiMatch = rssiRegex.find(line)
                        val parsed = rssiMatch?.groupValues?.get(1)?.toIntOrNull()
                        if (parsed != null && parsed in -120..-10) {
                            bestRssi = parsed
                        }
                        if (upper.contains("APPROACH LSTO")) {
                            approachLsto = true
                            approachLstoTs = bqrTimestampRegex.find(line)?.value
                        }
                    }
                    continue
                }

                // Parse AOSP/MagicOS explicit ACL flags: [ACL BR/EDR:Y LE:N]
                if (upper.contains("ACL BR/EDR:Y")) {
                    classicConnected = true
                }
                if (upper.contains("LE:Y")) {
                    gattConnected = true
                }

                // Inspect local context window (this line + next 3 lines) for live RSSI / state / secondary MAC
                val endIdx = (i + 3).coerceAtMost(lines.lastIndex)
                for (j in i..endIdx) {
                    val ctxLine = lines[j]
                    val ctxUpper = ctxLine.uppercase()

                    if (j > i) {
                        if (ctxUpper.contains("APPROACH LSTO") || ctxUpper.contains("REMOTEDEVADDR:")) {
                            break
                        }
                        val otherMacs = macRegex.findAll(ctxUpper).map { it.groupValues[1] }.toList()
                        if (otherMacs.isNotEmpty() && otherMacs.none { it == addr } && !bleTokenRegex.containsMatchIn(ctxUpper) && !ctxUpper.contains("IDENTITY")) {
                            break
                        }
                    }

                    val rssiMatch = rssiRegex.find(ctxLine)
                    if (rssiMatch != null) {
                        val parsed = rssiMatch.groupValues[1].toIntOrNull()
                        if (parsed != null && parsed in -120..-10) {
                            bestRssi = parsed
                        }
                    }

                    if (ctxUpper.contains("STATE_CONNECTED") ||
                        ctxUpper.contains("CONNECTED=TRUE") ||
                        ctxUpper.contains("ACL_CONNECTED") ||
                        ctxUpper.contains("HID_CONN_STATE_CONNECTED")
                    ) {
                        val isExplicitBleLine = ctxUpper.contains("LE:Y") ||
                            ctxUpper.contains("BT_TRANSPORT_LE") ||
                            (bleTokenRegex.containsMatchIn(ctxUpper) && !ctxUpper.contains("BR/EDR") && !ctxUpper.contains("HID_CONN"))
                        if (isExplicitBleLine) {
                            gattConnected = true
                        } else {
                            classicConnected = true
                        }
                    }

                    if (bleTokenRegex.containsMatchIn(ctxUpper) || ctxUpper.contains("IDENTITY")) {
                        macRegex.findAll(ctxUpper).forEach { m ->
                            val found = m.groupValues[1]
                            if (found != addr && found != "00:00:00:00:00:00") {
                                extraBleMacs.add(found)
                            }
                        }
                    }
                }
            }

            results[addr] = ShizukuDeviceProbeResult(
                targetAddress = addr,
                rssiDbm = bestRssi,
                discoveredBleAddresses = extraBleMacs,
                classicConnectedHint = classicConnected,
                gattConnectedHint = gattConnected,
                approachLstoDetected = approachLsto,
                approachLstoTimestamp = approachLstoTs,
                linkPowerMode = linkPowerMode
            )

            val label = rawName.ifBlank { addr }
            summaryLines.add(
                buildString {
                    append("[$timeLabel 诊断] $label\n")
                    append("• 协议状态：")
                    append(if (classicConnected) "经典BR/EDR已连" else "经典未连")
                    append(if (gattConnected) " · BLE已连" else " · BLE未连(纯经典)")
                    if (linkPowerMode != null) append(" · $linkPowerMode")
                    append("\n• 底层日志：匹配${matchedLineCount}行")
                    append(if (bestRssi != null) " · 实时RSSI=${bestRssi}dBm" else " · 暂无BQR实时RSSI")
                    if (approachLsto) {
                        append(" · ⚠️即将超时断连(LSTO)")
                    } else if (bqrHistoryCount > 0) {
                        append(" · BQR历史${bqrHistoryCount}条(当前链路正常)")
                    } else {
                        append(" · BQR待命(走远信号衰减时芯片自动上报)")
                    }
                    if (extraBleMacs.isNotEmpty()) append("\n• 发现副BLE：${extraBleMacs.joinToString(",")}")
                }
            )
        }

        return ShizukuBluetoothDumpAnalysis(
            perTarget = results,
            diagnosticSummary = summaryLines.joinToString("\n")
        )
    }

    internal fun isTimestampFresh(line: String, nowMs: Long, windowMs: Long): Boolean {
        val eventMs = parseBqrTimestampMs(line, nowMs) ?: return false
        val diff = nowMs - eventMs
        return diff in -5_000L..windowMs
    }

    private fun parseBqrTimestampMs(line: String, nowMs: Long): Long? {
        val m = bqrTimestampRegex.find(line) ?: return null
        val month = m.groupValues[1].toIntOrNull() ?: return null
        val day = m.groupValues[2].toIntOrNull() ?: return null
        val hour = m.groupValues[3].toIntOrNull() ?: return null
        val min = m.groupValues[4].toIntOrNull() ?: return null
        val sec = m.groupValues[5].toIntOrNull() ?: return null

        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val eventCal = Calendar.getInstance().apply {
            set(Calendar.YEAR, cal.get(Calendar.YEAR))
            set(Calendar.MONTH, (month - 1).coerceIn(0, 11))
            set(Calendar.DAY_OF_MONTH, day.coerceIn(1, 31))
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, min.coerceIn(0, 59))
            set(Calendar.SECOND, sec.coerceIn(0, 59))
            set(Calendar.MILLISECOND, 0)
        }
        return eventCal.timeInMillis
    }
}
