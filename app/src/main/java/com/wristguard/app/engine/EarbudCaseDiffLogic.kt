package com.wristguard.app.engine

import com.wristguard.app.data.CaseDetectionTrack
import com.wristguard.app.data.CaseGuardPhase
import com.wristguard.app.data.CaseProbeCandidateUi
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.ProbeConfidence
import kotlin.math.ceil
import kotlin.math.roundToInt

data class BleAdvPacketSample(
    val address: String,
    val name: String?,
    val vendorLabel: String,
    val manufacturerId: Int?,
    val manufacturerHexPrefix: String,
    val serviceUuid: String?,
    val rssiDbm: Int,
    val timestampMs: Long
)

data class CaseProbeDiffResult(
    val candidates: List<CaseProbeCandidateUi>,
    val summary: String
)

data class CaseGuardTickDecision(
    val phase: CaseGuardPhase,
    val statusDetail: String,
    val shouldTriggerAlert: Boolean = false,
    val shouldBoostScan: Boolean = false,
    val missingSinceMs: Long = 0L
)

object EarbudCaseDiffLogic {

    /**
     * Native charging cases broadcast in power-saving bursts (~5s active / ~15s silent = ~20s cycle).
     * Tolerating 20s of quietness keeps the scanner stably in hardware-offloaded LOW_POWER during
     * normal cycles while entering verification immediately if a cycle is missed or the user leaves.
     */
    const val NATIVE_PULSE_SILENCE_TOLERANCE_MS = 20_000L

    /**
     * External dedicated BLE beacons advertise continuously (~0.5-1s), so shorter silence windows are safe.
     */
    const val BEACON_SILENCE_TOLERANCE_MS = 12_000L

    /**
     * Full-cycle BALANCED verification window (18s) for native pulse-sleeping charging cases.
     * Covers a full ~15-17s sleep gap so any in-range case wakes and immediately exits back to LOW_POWER,
     * while genuine departures alert cleanly in ~38s (20s quiet + 18s verify).
     */
    const val FULL_CYCLE_VERIFY_PROBE_MS = 18_000L

    /**
     * Short BALANCED confirmation window (6s) for continuous external BLE beacons & weak-RSSI checks.
     */
    const val BEACON_BOOST_PROBE_MS = 6_000L

    /**
     * Short BALANCED window at the tail of initial earbud-connect grace period.
     */
    const val GRACE_TAIL_BOOST_MS = 10_000L

    /**
     * Optional extra confirmation margin (+12s) when hardware Significant Motion gate is explicitly
     * enabled and reports the phone stayed completely stationary with a strong prior signal (>= -68 dBm).
     */
    const val STATIONARY_EXTRA_VERIFY_MS = 12_000L
    const val STATIONARY_STRONG_RSSI_DBM = -68

    /**
     * Two-step differential BLE probe analyzer:
     * Step 1 (Near): Earbuds worn & connected, empty closed case right next to phone (<20cm).
     * Step 2 (Far): Earbuds STILL worn & connected, empty closed case moved 8-10m away.
     *
     * Signals that remain strong in Step 2 (the earbuds on the user's head, smartwatch, phone, ambient routers)
     * are automatically filtered out. Signals that were strong in Step 1 and vanished or dropped sharply in Step 2
     * are ranked as high-confidence charging-case candidates.
     */
    fun computeDiff(
        nearSamples: List<BleAdvPacketSample>,
        farSamples: List<BleAdvPacketSample>,
        excludedAddresses: Set<String> = emptySet()
    ): CaseProbeDiffResult {
        val excluded = excludedAddresses.map { it.uppercase() }.toSet()
        val nearByMac = nearSamples
            .filter { !excluded.contains(it.address.uppercase()) }
            .groupBy { it.address.uppercase() }
        val farByMac = farSamples.groupBy { it.address.uppercase() }

        // Build far-field signature map to detect rotating-MAC signals that stayed strong (e.g. earbuds on head)
        val farStrongBySignature = farSamples
            .filter { it.manufacturerId != null || !it.serviceUuid.isNullOrBlank() }
            .groupBy { buildSignatureKey(it.manufacturerId, it.manufacturerHexPrefix, it.serviceUuid) }
            .mapValues { (_, list) -> averageTopRssi(list.map { it.rssiDbm }) }

        val candidates = mutableListOf<CaseProbeCandidateUi>()

        for ((mac, samples) in nearByMac) {
            if (samples.isEmpty()) continue
            val nearRssi = averageTopRssi(samples.map { it.rssiDbm })
            if (nearRssi < -74) continue

            val rep = samples.maxByOrNull { it.rssiDbm } ?: samples.first()
            val sigKey = buildSignatureKey(rep.manufacturerId, rep.manufacturerHexPrefix, rep.serviceUuid)
            val farMacSamples = farByMac[mac].orEmpty()

            val farRssi: Int?
            val farCount: Int
            var stayedStrongViaSignature = false

            if (farMacSamples.isNotEmpty()) {
                farRssi = averageTopRssi(farMacSamples.map { it.rssiDbm })
                farCount = farMacSamples.size
            } else {
                // MAC disappeared in far scan; check if identical vendor+prefix+uuid stayed very strong (RPA of earbuds/watch)
                val farSigRssi = if (sigKey != null) farStrongBySignature[sigKey] else null
                if (farSigRssi != null && farSigRssi >= -68) {
                    stayedStrongViaSignature = true
                    farRssi = farSigRssi
                    farCount = farSamples.count {
                        buildSignatureKey(it.manufacturerId, it.manufacturerHexPrefix, it.serviceUuid) == sigKey
                    }
                } else {
                    farRssi = null
                    farCount = 0
                }
            }

            if (stayedStrongViaSignature) continue

            val dropDbm = if (farRssi == null) {
                (nearRssi - (-105)).coerceAtLeast(15)
            } else {
                nearRssi - farRssi
            }

            // Must vanish completely or drop substantially and end up far away
            val qualifies = farRssi == null || (dropDbm >= 12 && farRssi <= -75)
            if (!qualifies) continue

            val confidence = when {
                nearRssi >= -62 && (farRssi == null || dropDbm >= 18) && samples.size >= 2 -> ProbeConfidence.HIGH
                nearRssi >= -70 && (farRssi == null || dropDbm >= 12) -> ProbeConfidence.MEDIUM
                else -> ProbeConfidence.LOW
            }

            val mfgHex = rep.manufacturerId?.let { String.format("0x%04X", it) }
            val title = buildString {
                if (!rep.name.isNullOrBlank()) {
                    append(rep.name)
                } else {
                    append(rep.vendorLabel)
                    if (mfgHex != null) append(" ($mfgHex)")
                }
            }
            val reason = if (farRssi == null) {
                "近场 ${nearRssi} dBm（${samples.size}包）→ 移远后彻底消失"
            } else {
                "近场 ${nearRssi} dBm → 远场 ${farRssi} dBm（衰减 ${dropDbm} dB）"
            }

            candidates.add(
                CaseProbeCandidateUi(
                    id = "MAC:$mac",
                    title = title,
                    address = mac,
                    vendorLabel = rep.vendorLabel,
                    manufacturerId = rep.manufacturerId,
                    manufacturerHexPrefix = rep.manufacturerHexPrefix,
                    serviceUuid = rep.serviceUuid,
                    nearRssiDbm = nearRssi,
                    farRssiDbm = farRssi,
                    rssiDropDbm = dropDbm,
                    nearPackets = samples.size,
                    farPackets = farCount,
                    confidence = confidence,
                    reason = reason
                )
            )
        }

        val sorted = candidates.sortedWith(
            compareBy<CaseProbeCandidateUi> { it.confidence.ordinal }
                .thenByDescending { it.farRssiDbm == null }
                .thenByDescending { it.nearRssiDbm }
                .thenByDescending { it.nearPackets }
        ).take(8)

        val highCount = sorted.count { it.confidence == ProbeConfidence.HIGH }
        val summary = when {
            highCount > 0 ->
                "差分实测发现 $highCount 个高匹配候选信号（近场强、移走后消失/暴跌）！可直接点下方「绑定原生指纹」实测；若后续发现充电盒使用定时旋转 MAC 导致失效，可随时切回外置 BLE 信标轨道。"
            sorted.isNotEmpty() ->
                "发现 ${sorted.size} 个中等/弱匹配候选信号（近场 ${nearSamples.size} 包 / 远场 ${farSamples.size} 包）。可尝试绑定观察，但更推荐使用下方「外置微型 BLE 信标」轨道获得 100% 稳定体验。"
            else ->
                "差分实测结论：未检测到空盒合盖后的稳定独立 BLE 广播（近场共采 ${nearSamples.size} 包、远场 ${farSamples.size} 包，强信号在移走耳机盒后均未消失，属于耳机本体或周围常驻设备）。建议直接使用下方「外置微型 BLE 信标」轨道，息屏 100% 稳定！"
        }

        return CaseProbeDiffResult(candidates = sorted, summary = summary)
    }

    fun matchesCaseTarget(
        sample: BleAdvPacketSample,
        settings: GuardSettings,
        allowTriggerEarbudClosedAdv: Boolean = false
    ): String? {
        val addr = sample.address.uppercase()
        val triggerEarbuds = settings.caseTriggerEarbudAddresses.map { it.uppercase() }.toSet()
        if (!allowTriggerEarbudClosedAdv && triggerEarbuds.contains(addr)) return null

        val checkBeacon = settings.caseDetectionTrack != CaseDetectionTrack.NATIVE_SIGNATURE &&
            settings.hasCaseBeaconBound()
        if (checkBeacon && addr == settings.caseBeaconAddress.uppercase()) {
            return "BLE信标"
        }

        val checkNative = settings.caseDetectionTrack != CaseDetectionTrack.BEACON_ONLY &&
            settings.hasCaseNativeBound()
        if (checkNative) {
            // Exact MAC match for native charging case
            if (settings.caseNativeAddress.isNotBlank() && addr == settings.caseNativeAddress.uppercase()) {
                return "原生盒MAC"
            }
            // Vendor ID + payload prefix fingerprint match (resilient if case uses rotating MAC with stable header)
            val watchedSet = settings.watchedAddresses.map { it.uppercase() }.toSet()
            if (!watchedSet.contains(addr) && !triggerEarbuds.contains(addr)) {
                val mfgOk = if (settings.caseNativeMfgId >= 0) {
                    sample.manufacturerId == settings.caseNativeMfgId &&
                        (settings.caseNativeMfgPrefixHex.isBlank() ||
                            sample.manufacturerHexPrefix.uppercase().startsWith(settings.caseNativeMfgPrefixHex.uppercase()))
                } else {
                    false
                }
                val uuidOk = settings.caseNativeServiceUuid.isNotBlank() &&
                    sample.serviceUuid?.equals(settings.caseNativeServiceUuid, ignoreCase = true) == true

                if (mfgOk || uuidOk) {
                    return "原生盒指纹"
                }
            }
        }

        // In closed-case whole-unit anti-lost mode (earbuds NOT connected), the earbud's own fixed Public MAC
        // closed-lid BLE advertisement (e.g. ServiceData telemetry) is also a rock-solid presence signal.
        if (allowTriggerEarbudClosedAdv && triggerEarbuds.contains(addr)) {
            return "合盖耳机BLE"
        }
        return null
    }

    fun evaluateTick(
        settings: GuardSettings,
        bluetoothEnabled: Boolean,
        suppressedReason: String?,
        activeEarbudAddress: String?,
        activeEarbudName: String?,
        earbudConnectedAtMs: Long,
        dismissedForSession: Boolean,
        lastCaseSeenMs: Long,
        lastCaseStrongMs: Long,
        smoothedCaseRssi: Int?,
        caseSignalSource: String?,
        prevMissingSinceMs: Long,
        lastAlertMs: Long,
        nowMs: Long,
        phoneMovedRecently: Boolean = true
    ): CaseGuardTickDecision {
        if (!settings.enableCaseGuard) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.DISABLED,
                statusDetail = "未开启耳机盒遗落守护"
            )
        }
        if (!settings.isArmed || settings.isSnoozed(nowMs)) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.SUPPRESSED,
                statusDetail = if (!settings.isArmed) "总警戒已暂停" else "总警戒小睡暂停中"
            )
        }
        if (!bluetoothEnabled) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.SUPPRESSED,
                statusDetail = "手机蓝牙未开启"
            )
        }
        if (settings.caseTriggerEarbudAddresses.isEmpty()) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.WAITING_EARBUDS,
                statusDetail = "请先在下方选择佩戴时触发检测的蓝牙耳机"
            )
        }
        if (!settings.hasAnyCaseTargetBound()) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.WAITING_EARBUDS,
                statusDetail = "请先绑定耳机盒 BLE 信标，或完成差分探针绑定原生指纹"
            )
        }
        if (activeEarbudAddress.isNullOrBlank()) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.WAITING_EARBUDS,
                statusDetail = "已选耳机未连接 · 当前零扫描零耗电待机中"
            )
        }
        if (!suppressedReason.isNullOrBlank()) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.SUPPRESSED,
                statusDetail = "已暂停：$suppressedReason"
            )
        }
        if (dismissedForSession) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.DISMISSED_SESSION,
                statusDetail = "本次佩戴「${activeEarbudName ?: "耳机"}」已忽略提醒，下次重连自动恢复"
            )
        }

        val graceMs = settings.caseConnectGraceSeconds.coerceIn(5, 60) * 1000L
        val configuredTimeoutMs = settings.caseMissingTimeoutSeconds.coerceIn(8, 90) * 1000L
        val cooldownMs = settings.caseAlertCooldownSeconds.coerceIn(30, 600) * 1000L
        val threshold = settings.caseRssiThresholdDbm
        val recoveryThreshold = (threshold + 5).coerceAtMost(-35)

        val isExternalBeacon = caseSignalSource == "BLE信标"
        val silenceToleranceMs = if (isExternalBeacon) {
            minOf(BEACON_SILENCE_TOLERANCE_MS, configuredTimeoutMs)
        } else {
            NATIVE_PULSE_SILENCE_TOLERANCE_MS
        }

        val silenceGapMs = if (lastCaseSeenMs > 0L) (nowMs - lastCaseSeenMs).coerceAtLeast(0L) else Long.MAX_VALUE
        val packetFresh = lastCaseSeenMs > 0L && silenceGapMs <= silenceToleranceMs
        val seenThisSession = lastCaseSeenMs >= (earbudConnectedAtMs - 3_000L)
        val effectiveThreshold = if (prevMissingSinceMs > 0L) recoveryThreshold else threshold
        val isStrongNow = packetFresh && smoothedCaseRssi != null && smoothedCaseRssi >= effectiveThreshold

        if (isStrongNow && seenThisSession) {
            val src = caseSignalSource ?: "BLE"
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.PROTECTED_NEAR,
                statusDetail = "耳机盒在身 · ${smoothedCaseRssi} dBm（$src · 阈值 ${threshold} dBm）",
                shouldTriggerAlert = false,
                shouldBoostScan = false,
                missingSinceMs = 0L
            )
        }

        val elapsedSinceConnect = (nowMs - earbudConnectedAtMs).coerceAtLeast(0L)
        if (elapsedSinceConnect < graceMs) {
            val remainMs = (graceMs - elapsedSinceConnect).coerceAtLeast(0L)
            val remainSec = ceil(remainMs / 1000.0).toInt().coerceAtLeast(1)
            // Stay in LOW_POWER during initial grace; only run a bounded BALANCED burst near the end if still unseen
            val boostAtEndOfGrace = remainMs <= GRACE_TAIL_BOOST_MS
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.GRACE_PERIOD,
                statusDetail = "已连「${activeEarbudName ?: "耳机"}」，宽限期探测耳机盒中（${remainSec}秒）",
                shouldTriggerAlert = false,
                shouldBoostScan = boostAtEndOfGrace,
                missingSinceMs = 0L
            )
        }

        // Past grace period and case is NOT confirmed near
        val hadStrongBefore = lastCaseStrongMs >= (earbudConnectedAtMs - 3_000L)
        if (!hadStrongBefore) {
            val cooldownElapsed = lastAlertMs == 0L || (nowMs - lastAlertMs) >= cooldownMs
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.ALERTING,
                statusDetail = "佩戴「${activeEarbudName ?: "耳机"}」期间未检测到耳机盒信号，请检查是否忘带",
                shouldTriggerAlert = cooldownElapsed,
                shouldBoostScan = false,
                missingSinceMs = earbudConnectedAtMs
            )
        }

        val isWeakButReceiving = packetFresh && smoothedCaseRssi != null
        val missingSince = when {
            isWeakButReceiving -> if (prevMissingSinceMs > 0L) prevMissingSinceMs else nowMs
            else -> if (prevMissingSinceMs > 0L) prevMissingSinceMs else (lastCaseSeenMs + silenceToleranceMs).coerceAtMost(nowMs)
        }
        val verifyElapsedMs = (nowMs - missingSince).coerceAtLeast(0L)
        val baseProbeMs = if (isExternalBeacon || isWeakButReceiving) BEACON_BOOST_PROBE_MS else FULL_CYCLE_VERIFY_PROBE_MS
        val stationaryGuardActive = settings.caseMotionAntiFalseAlarm &&
            !isExternalBeacon &&
            !isWeakButReceiving &&
            !phoneMovedRecently &&
            (smoothedCaseRssi ?: -100) >= STATIONARY_STRONG_RSSI_DBM

        val baseVerifyMs = if (isWeakButReceiving) {
            configuredTimeoutMs
        } else {
            (configuredTimeoutMs - silenceToleranceMs).coerceAtLeast(baseProbeMs)
        }
        val requiredVerifyMs = baseVerifyMs + if (stationaryGuardActive) STATIONARY_EXTRA_VERIFY_MS else 0L

        if (verifyElapsedMs < requiredVerifyMs) {
            val remainSec = ceil((requiredVerifyMs - verifyElapsedMs) / 1000.0).toInt().coerceAtLeast(1)
            val signalNote = if (isWeakButReceiving) {
                "信号过弱（${smoothedCaseRssi} dBm < ${threshold} dBm）"
            } else {
                "超 ${silenceToleranceMs / 1000} 秒未收到耳机盒广播"
            }
            val inBoostWindow = if (stationaryGuardActive) {
                // Probe #1 (0..18s) -> LOW_POWER breather -> final 8s confirmation probe
                verifyElapsedMs < baseProbeMs || (requiredVerifyMs - verifyElapsedMs) <= 8_000L
            } else {
                verifyElapsedMs < baseProbeMs
            }
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.VERIFYING_MISSING,
                statusDetail = when {
                    stationaryGuardActive -> "手机静止防误报 · 二次满周期复核中（${remainSec}秒后提醒）"
                    inBoostWindow -> "$signalNote · 满周期精准复核中（${remainSec}秒后提醒）"
                    else -> "$signalNote · 低功耗复核确认中（${remainSec}秒后提醒）"
                },
                shouldTriggerAlert = false,
                shouldBoostScan = inBoostWindow,
                missingSinceMs = missingSince
            )
        }

        val cooldownElapsed = lastAlertMs == 0L || (nowMs - lastAlertMs) >= cooldownMs
        val detail = if (isWeakButReceiving) {
            "耳机盒信号过弱（${smoothedCaseRssi} dBm < ${threshold} dBm），疑似未随身携带"
        } else {
            "佩戴「${activeEarbudName ?: "耳机"}」期间未检测到耳机盒信号，请检查是否忘带"
        }

        return CaseGuardTickDecision(
            phase = CaseGuardPhase.ALERTING,
            statusDetail = detail,
            shouldTriggerAlert = cooldownElapsed,
            shouldBoostScan = false,
            missingSinceMs = missingSince
        )
    }

    /**
     * Whole-case anti-lost state machine when trigger earbuds are NOT connected (earbuds inside closed case).
     * Requires seeing the closed case near at least once before arming departure detection so enabling the toggle
     * while the case is intentionally left elsewhere never produces false alarms.
     */
    fun evaluateClosedCaseTick(
        settings: GuardSettings,
        bluetoothEnabled: Boolean,
        suppressedReason: String?,
        hasBeenSeenNear: Boolean,
        dismissedForSession: Boolean,
        lastCaseSeenMs: Long,
        smoothedCaseRssi: Int?,
        caseSignalSource: String?,
        prevMissingSinceMs: Long,
        lastAlertMs: Long,
        nowMs: Long,
        phoneMovedRecently: Boolean = true
    ): CaseGuardTickDecision {
        if (!settings.enableClosedCaseGuard) {
            return CaseGuardTickDecision(
                phase = if (settings.enableCaseGuard) CaseGuardPhase.WAITING_EARBUDS else CaseGuardPhase.DISABLED,
                statusDetail = if (settings.enableCaseGuard) {
                    "已选耳机未连接 · 当前零扫描零耗电待机中"
                } else {
                    "未开启耳机盒防遗落守护"
                }
            )
        }
        if (!settings.isArmed || settings.isSnoozed(nowMs)) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.SUPPRESSED,
                statusDetail = if (!settings.isArmed) "总警戒已暂停" else "总警戒小睡暂停中"
            )
        }
        if (!bluetoothEnabled) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.SUPPRESSED,
                statusDetail = "手机蓝牙未开启"
            )
        }
        if (!settings.hasClosedCaseTargetBound()) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.CLOSED_WAITING_SEEN,
                statusDetail = "请先勾选耳机或绑定耳机盒指纹/信标"
            )
        }
        if (!suppressedReason.isNullOrBlank()) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.SUPPRESSED,
                statusDetail = "合盖整盒防丢已暂停：$suppressedReason"
            )
        }
        if (dismissedForSession) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.DISMISSED_SESSION,
                statusDetail = "本次合盖遗落提醒已忽略，耳机盒重新靠近后自动恢复布防"
            )
        }

        val configuredTimeoutMs = settings.closedCaseMissingTimeoutSeconds.coerceIn(10, 90) * 1000L
        val cooldownMs = settings.closedCaseAlertCooldownSeconds.coerceIn(30, 600) * 1000L
        val threshold = settings.closedCaseRssiThresholdDbm
        val recoveryThreshold = (threshold + 5).coerceAtMost(-35)

        val isExternalBeacon = caseSignalSource == "BLE信标"
        val silenceToleranceMs = if (isExternalBeacon) {
            minOf(BEACON_SILENCE_TOLERANCE_MS, configuredTimeoutMs)
        } else {
            NATIVE_PULSE_SILENCE_TOLERANCE_MS
        }

        val silenceGapMs = if (lastCaseSeenMs > 0L) (nowMs - lastCaseSeenMs).coerceAtLeast(0L) else Long.MAX_VALUE
        val packetFresh = lastCaseSeenMs > 0L && silenceGapMs <= silenceToleranceMs
        val effectiveThreshold = if (prevMissingSinceMs > 0L) recoveryThreshold else threshold
        val isStrongNow = packetFresh && smoothedCaseRssi != null && smoothedCaseRssi >= effectiveThreshold

        if (isStrongNow) {
            val src = caseSignalSource ?: "BLE"
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.CLOSED_PROTECTED_NEAR,
                statusDetail = "合盖整盒在身 · ${smoothedCaseRssi} dBm（$src · 阈值 ${threshold} dBm）",
                shouldTriggerAlert = false,
                shouldBoostScan = false,
                missingSinceMs = 0L
            )
        }

        if (!hasBeenSeenNear) {
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.CLOSED_WAITING_SEEN,
                statusDetail = "合盖待布防 · 尚未检测到耳机盒靠近（带在身边后自动激活防丢）",
                shouldTriggerAlert = false,
                shouldBoostScan = false,
                missingSinceMs = 0L
            )
        }

        val isWeakButReceiving = packetFresh && smoothedCaseRssi != null
        val missingSince = when {
            isWeakButReceiving -> if (prevMissingSinceMs > 0L) prevMissingSinceMs else nowMs
            else -> if (prevMissingSinceMs > 0L) prevMissingSinceMs else (lastCaseSeenMs + silenceToleranceMs).coerceAtMost(nowMs)
        }
        val verifyElapsedMs = (nowMs - missingSince).coerceAtLeast(0L)
        val baseProbeMs = if (isExternalBeacon || isWeakButReceiving) BEACON_BOOST_PROBE_MS else FULL_CYCLE_VERIFY_PROBE_MS
        val stationaryGuardActive = settings.caseMotionAntiFalseAlarm &&
            !isExternalBeacon &&
            !isWeakButReceiving &&
            !phoneMovedRecently &&
            (smoothedCaseRssi ?: -100) >= STATIONARY_STRONG_RSSI_DBM

        val baseVerifyMs = if (isWeakButReceiving) {
            configuredTimeoutMs
        } else {
            (configuredTimeoutMs - silenceToleranceMs).coerceAtLeast(baseProbeMs)
        }
        val requiredVerifyMs = baseVerifyMs + if (stationaryGuardActive) STATIONARY_EXTRA_VERIFY_MS else 0L

        if (verifyElapsedMs < requiredVerifyMs) {
            val remainSec = ceil((requiredVerifyMs - verifyElapsedMs) / 1000.0).toInt().coerceAtLeast(1)
            val note = if (isWeakButReceiving) {
                "合盖整盒信号过弱（${smoothedCaseRssi} dBm < ${threshold} dBm）"
            } else {
                "超 ${silenceToleranceMs / 1000} 秒未收到合盖耳机盒广播"
            }
            val inBoostWindow = if (stationaryGuardActive) {
                verifyElapsedMs < baseProbeMs || (requiredVerifyMs - verifyElapsedMs) <= 8_000L
            } else {
                verifyElapsedMs < baseProbeMs
            }
            return CaseGuardTickDecision(
                phase = CaseGuardPhase.CLOSED_VERIFYING_MISSING,
                statusDetail = when {
                    stationaryGuardActive -> "手机静止防误报 · 二次满周期复核中（${remainSec}秒后提醒）"
                    inBoostWindow -> "$note · 满周期精准复核中（${remainSec}秒后提醒）"
                    else -> "$note · 低功耗复核确认中（${remainSec}秒后提醒）"
                },
                shouldTriggerAlert = false,
                shouldBoostScan = inBoostWindow,
                missingSinceMs = missingSince
            )
        }

        val cooldownElapsed = lastAlertMs == 0L || (nowMs - lastAlertMs) >= cooldownMs
        val totalAlertSec = ((silenceToleranceMs + requiredVerifyMs) / 1000L).toInt()
        val detail = if (isWeakButReceiving) {
            "合盖耳机盒信号持续过弱（${smoothedCaseRssi} dBm < ${threshold} dBm），请检查整盒耳机是否忘带"
        } else {
            "已连续 ${totalAlertSec} 秒未检测到合盖耳机盒，请检查整盒耳机是否遗落"
        }
        return CaseGuardTickDecision(
            phase = CaseGuardPhase.CLOSED_ALERTING,
            statusDetail = detail,
            shouldTriggerAlert = cooldownElapsed,
            shouldBoostScan = false,
            missingSinceMs = missingSince
        )
    }

    private fun buildSignatureKey(mfgId: Int?, prefixHex: String, serviceUuid: String?): String? {
        if (mfgId == null && serviceUuid.isNullOrBlank()) return null
        val shortPrefix = prefixHex.uppercase().take(4) // 2 bytes
        return "${mfgId ?: -1}:$shortPrefix:${serviceUuid?.uppercase().orEmpty()}"
    }

    private fun averageTopRssi(values: List<Int>): Int {
        if (values.isEmpty()) return -100
        val sorted = values.sortedDescending()
        val topCount = ((sorted.size + 1) / 2).coerceAtLeast(1)
        return sorted.take(topCount).average().roundToInt()
    }
}
