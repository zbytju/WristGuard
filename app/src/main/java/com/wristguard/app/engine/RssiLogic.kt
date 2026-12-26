package com.wristguard.app.engine

import com.wristguard.app.data.BluetoothDeviceUiInfo
import com.wristguard.app.data.GuardRuntimeState
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.RssiProbeState
import com.wristguard.app.data.RssiSmoothingMode
import kotlin.math.roundToInt

/**
 * Strict target matcher for BLE scan fallback advertisements.
 * Prevents nearby unrelated devices (e.g. a neighbor's phone/router or wireless earbuds)
 * from contaminating the watched smartwatch's RSSI stream and causing false alarms.
 */
object RssiTargetMatcher {

    private val genericTokens = setOf(
        "HUAWEI", "HONOR", "XIAOMI", "REDMI", "OPPO", "VIVO", "SAMSUNG",
        "APPLE", "GARMIN", "AMAZFIT", "ZEPP", "WATCH", "BAND", "SMART",
        "DEVICE", "BLUETOOTH", "BLE", "AUDIO", "PRO", "PLUS", "MAX", "LITE", "ULTRA"
    )

    private val conflictCategories = listOf(
        setOf("WATCH", "BAND", "FIT", "GT", "手表", "手环"),
        setOf("FREEBUDS", "BUDS", "EARBUD", "EARBUDS", "AIRPODS", "PODS", "HEADSET", "HEADPHONE", "耳机"),
        setOf("PAD", "MAGICPAD", "MATEPAD", "IPAD", "TABLET", "平板"),
        setOf("CAR", "AUTO", "SPEAKER", "TV", "LAPTOP", "BOOK", "音箱", "车载")
    )

    fun matchTarget(
        advAddress: String?,
        advName: String?,
        targets: Map<String, String>,
        knownOtherAddresses: Set<String> = emptySet()
    ): String? {
        if (targets.isEmpty()) return null
        val normalizedTargets = targets.mapKeys { it.key.trim().uppercase() }
        val normalizedAddr = advAddress?.trim()?.uppercase()

        // 1. Exact MAC match always wins
        if (!normalizedAddr.isNullOrBlank() && normalizedTargets.containsKey(normalizedAddr)) {
            return normalizedAddr
        }

        // 2. Never attribute an advertisement from a different known bonded/connected device MAC
        if (!normalizedAddr.isNullOrBlank() && knownOtherAddresses.any { it.equals(normalizedAddr, ignoreCase = true) }) {
            return null
        }

        val cleanAdv = normalizeName(advName) ?: return null

        // 3. Exact normalized device name match
        val exactMatches = normalizedTargets.entries.filter { (_, watchedName) ->
            normalizeName(watchedName)?.equals(cleanAdv, ignoreCase = true) == true
        }
        if (exactMatches.size == 1) {
            return exactMatches.first().key
        }
        if (exactMatches.size > 1) {
            return null // Ambiguous across multiple identical-name watched devices
        }

        // 4. Conservative truncated-name match for BLE packets that shorten long names (e.g. "SMART WATCH PRO" vs "SMART WATCH PRO 2")
        val advTokens = tokenize(cleanAdv)
        if (advTokens.isEmpty()) return null

        val partialMatches = normalizedTargets.entries.filter { (_, watchedName) ->
            val cleanWatched = normalizeName(watchedName) ?: return@filter false
            isSafeTruncatedNameMatch(cleanAdv, advTokens, cleanWatched)
        }
        return if (partialMatches.size == 1) partialMatches.first().key else null
    }

    private fun isSafeTruncatedNameMatch(
        cleanAdv: String,
        advTokens: List<String>,
        cleanWatched: String
    ): Boolean {
        val watchedTokens = tokenize(cleanWatched)
        if (watchedTokens.isEmpty()) return false

        // Reject if the two names belong to conflicting device categories (e.g. FreeBuds vs Watch)
        val advCat = detectCategory(advTokens)
        val watchedCat = detectCategory(watchedTokens)
        if (advCat != null && watchedCat != null && advCat != watchedCat) {
            return false
        }

        val shorter = if (cleanAdv.length <= cleanWatched.length) cleanAdv else cleanWatched
        val longer = if (cleanAdv.length <= cleanWatched.length) cleanWatched else cleanAdv
        val shorterTokens = if (cleanAdv.length <= cleanWatched.length) advTokens else watchedTokens
        val longerTokens = if (cleanAdv.length <= cleanWatched.length) watchedTokens else advTokens

        // Must be substantial enough to avoid generic brand/category collisions like "HUAWEI" or "WATCH"
        if (shorter.length < 8) return false
        if (shorterTokens.size < 2) return false
        val hasSpecificToken = shorterTokens.any { it !in genericTokens }
        if (!hasSpecificToken) return false

        // Require prefix match aligned at token/delimiter boundary (avoids matching "FIT 3" against "FIT 30")
        val matchIdx = longer.indexOf(shorter, ignoreCase = true)
        if (matchIdx != 0) return false
        val endIdx = matchIdx + shorter.length
        if (endIdx < longer.length) {
            val nextChar = longer[endIdx]
            if (nextChar.isLetterOrDigit()) {
                return false
            }
        }
        return shorterTokens.all { tok ->
            longerTokens.any { cand ->
                cand.equals(tok, ignoreCase = true) ||
                    (tok.any { it.isLetter() } && cand.startsWith(tok, ignoreCase = true))
            }
        }
    }

    private fun detectCategory(tokens: List<String>): Int? {
        conflictCategories.forEachIndexed { idx, keywords ->
            if (tokens.any { tok -> keywords.any { kw -> tok == kw || tok.contains(kw) } }) {
                return idx
            }
        }
        return null
    }

    private fun normalizeName(raw: String?): String? {
        val cleaned = raw?.trim()?.replace(Regex("\\s+"), " ")
        return cleaned?.takeIf { it.isNotBlank() }
    }

    private fun tokenize(cleanName: String): List<String> {
        return cleanName
            .uppercase()
            .split(Regex("[\\s\\-_]+"))
            .filter { it.isNotBlank() }
    }
}

/**
 * Robust outlier-resistant RSSI smoother (trimmed median window + EMA).
 * Automatically resets stale history after long gaps so old weak readings never poison fresh nearby readings.
 */
internal class RssiSmoother {
    private val window = ArrayDeque<Int>()
    private var ema: Float? = null
    private var lastSampleMs: Long? = null

    @Synchronized
    fun push(sample: Int, mode: RssiSmoothingMode, nowMs: Long = System.currentTimeMillis()): Int {
        val prevMs = lastSampleMs
        if (prevMs != null && (nowMs - prevMs) > STALE_RESET_GAP_MS) {
            window.clear()
            ema = null
        }
        lastSampleMs = nowMs

        window.addLast(sample)
        while (window.size > mode.windowSize) {
            window.removeFirst()
        }

        // Median-trimmed window value resists sudden single-sample human-body blocking dips
        val sorted = window.sorted()
        val robust = if (sorted.size >= 4) {
            val trimmed = sorted.subList(1, sorted.size - 1)
            trimmed.average().toFloat()
        } else {
            sorted[sorted.size / 2].toFloat()
        }

        val current = ema
        val next = if (current == null) robust else (mode.alpha * robust + (1f - mode.alpha) * current)
        ema = next
        return next.roundToInt()
    }

    @Synchronized
    fun reset() {
        window.clear()
        ema = null
        lastSampleMs = null
    }

    companion object {
        const val STALE_RESET_GAP_MS = 30_000L
    }
}

data class RssiWeakTrackerState(
    val belowSinceMs: Long? = null,
    val lastWeakSampleMs: Long? = null,
    val consecutiveWeakSamples: Int = 0,
    val warningActive: Boolean = false
)

sealed interface RssiEvaluationOutcome {
    data object Normal : RssiEvaluationOutcome
    data class Recovered(val hadWarningOrDip: Boolean) : RssiEvaluationOutcome
    data class Holding(val heldSeconds: Int, val requiredSeconds: Int) : RssiEvaluationOutcome
    data object Triggered : RssiEvaluationOutcome
    data object InHysteresisBand : RssiEvaluationOutcome
}

/**
 * Pure state machine for weak-signal hold duration, sample continuity, and hysteresis recovery.
 * Eliminates false alarms from sparse/stale samples or isolated brief dips separated by normal readings,
 * while remaining compatible with both GATT (1-10s) and intermittent BLE scan fallback (~7.5-14s) cadences.
 */
object RssiAlarmStateTracker {

    fun maxAllowedSampleGapMs(sampleIntervalSeconds: Int, isScanFallback: Boolean): Long {
        val base = (sampleIntervalSeconds.coerceIn(1, 10) * 1000L * 3).coerceAtLeast(10_000L)
        return if (isScanFallback) maxOf(base, 18_000L) else base
    }

    fun evaluate(
        previous: RssiWeakTrackerState,
        smoothedDbm: Int,
        thresholdDbm: Int,
        hysteresisDbm: Int,
        holdSeconds: Int,
        sampleIntervalSeconds: Int,
        nowMs: Long,
        isScanFallback: Boolean = false
    ): Pair<RssiWeakTrackerState, RssiEvaluationOutcome> {
        val recoveryThreshold = (thresholdDbm + hysteresisDbm).coerceAtMost(-35)

        // 1. Safely recovered above threshold + hysteresis
        if (smoothedDbm >= recoveryThreshold) {
            val hadDipOrWarning = previous.belowSinceMs != null || previous.warningActive
            return RssiWeakTrackerState() to RssiEvaluationOutcome.Recovered(hadDipOrWarning)
        }

        // 2. Below alarm threshold
        if (smoothedDbm < thresholdDbm) {
            val maxSampleGapMs = maxAllowedSampleGapMs(sampleIntervalSeconds, isScanFallback)
            val prevLastMs = previous.lastWeakSampleMs
            val isContinuous = previous.belowSinceMs != null &&
                prevLastMs != null &&
                (nowMs - prevLastMs) in 0L..maxSampleGapMs

            val sinceMs = if (isContinuous) previous.belowSinceMs!! else nowMs
            val count = if (isContinuous) previous.consecutiveWeakSamples + 1 else 1
            val heldSec = ((nowMs - sinceMs).coerceAtLeast(0L) / 1000L).toInt()
            val minSamples = if (holdSeconds <= 1) 1 else 2

            if (heldSec < holdSeconds || count < minSamples) {
                val next = RssiWeakTrackerState(
                    belowSinceMs = sinceMs,
                    lastWeakSampleMs = nowMs,
                    consecutiveWeakSamples = count,
                    warningActive = if (isContinuous) previous.warningActive else false
                )
                return next to RssiEvaluationOutcome.Holding(heldSec, holdSeconds)
            }

            val next = RssiWeakTrackerState(
                belowSinceMs = sinceMs,
                lastWeakSampleMs = nowMs,
                consecutiveWeakSamples = count,
                warningActive = true
            )
            return next to RssiEvaluationOutcome.Triggered
        }

        // 3. Inside hysteresis band [thresholdDbm, recoveryThreshold)
        return if (previous.warningActive) {
            previous to RssiEvaluationOutcome.InHysteresisBand
        } else {
            // Signal rose back above threshold before hold completed -> reset pre-trigger dip window
            RssiWeakTrackerState() to RssiEvaluationOutcome.Normal
        }
    }
}

/**
 * Pure policy for two-stage RSSI escalation freshness and confirmation.
 * Guarantees that a single frozen/stale reading can never escalate to a full max-volume alarm.
 */
object RssiEscalationPolicy {

    fun maxFreshAgeMs(sampleIntervalSeconds: Int, isScanFallback: Boolean): Long {
        val gattBound = (sampleIntervalSeconds.coerceIn(1, 10) * 1000L * 3).coerceAtLeast(8_000L)
        return if (isScanFallback) maxOf(gattBound, 16_000L) else gattBound
    }

    fun isReadingFresh(
        readingTimestampMs: Long,
        nowMs: Long,
        sampleIntervalSeconds: Int,
        isScanFallback: Boolean
    ): Boolean {
        val ageMs = nowMs - readingTimestampMs
        return ageMs in 0L..maxFreshAgeMs(sampleIntervalSeconds, isScanFallback)
    }

    fun shouldEscalateAtCountdownEnd(
        reading: RssiReading?,
        escalationStartedMs: Long,
        nowMs: Long,
        thresholdDbm: Int,
        sampleIntervalSeconds: Int
    ): Boolean {
        if (reading == null) return false
        val isScanFallback = reading.source == "BLE扫描" || reading.source == "BLE信标"
        if (!isReadingFresh(reading.timestampMs, nowMs, sampleIntervalSeconds, isScanFallback)) {
            return false
        }
        // Require at least one fresh confirmation sample AFTER the escalation countdown started
        if (reading.timestampMs <= escalationStartedMs) {
            return false
        }
        return reading.smoothedDbm < thresholdDbm
    }
}

/**
 * Combines official profile/GATT signals, reflection isConnected(), and a bounded ACL connect hint.
 * Prevents permanently stuck "connected" states if ACTION_ACL_DISCONNECTED is dropped by the OS.
 */
object ConnectionStateResolver {
    const val ACL_HINT_GRACE_MS = 6_000L

    fun isConnected(
        reflectionConnected: Boolean?,
        isGattConnected: Boolean,
        isProfileConnected: Boolean,
        aclHintTimestampMs: Long?,
        nowMs: Long
    ): Boolean {
        if (isGattConnected || isProfileConnected || reflectionConnected == true) {
            return true
        }
        if (aclHintTimestampMs == null) {
            return false
        }
        // If reflection succeeded and definitively returned false, only honor ACL hint briefly
        // to cover the small broadcast-to-stack lag right after ACTION_ACL_CONNECTED.
        return if (reflectionConnected == false) {
            (nowMs - aclHintTimestampMs) in 0L..ACL_HINT_GRACE_MS
        } else {
            // Reflection unavailable on this ROM -> fall back to ACL hint until disconnect broadcast
            true
        }
    }
}

sealed interface RssiPanelUiState {
    data object BluetoothOff : RssiPanelUiState
    data class Disabled(val connectedWatchedDevice: BluetoothDeviceUiInfo?) : RssiPanelUiState
    data class Live(val device: BluetoothDeviceUiInfo, val dbm: Int) : RssiPanelUiState
    data class ConnectedProbing(val device: BluetoothDeviceUiInfo) : RssiPanelUiState
    data class ConnectedUnavailable(val device: BluetoothDeviceUiInfo) : RssiPanelUiState
    data class ConnectedButUnwatched(
        val suggestedDevice: BluetoothDeviceUiInfo,
        val offlineWatchedCount: Int
    ) : RssiPanelUiState
    data class WaitingForWatchedConnection(val offlineWatchedCount: Int) : RssiPanelUiState
}

/**
 * Resolves honest, unambiguous UI state for the RSSI section in RulesSettingsScreen.
 * Prevents falsely telling the user "watch not connected" when the watch is connected
 * (either unchecked in whitelist, probing GATT/BLE, or Classic-only without BLE RSSI).
 */
fun resolveRssiPanelUiState(
    settings: GuardSettings,
    runtime: GuardRuntimeState
): RssiPanelUiState {
    if (!runtime.isBluetoothEnabled) {
        return RssiPanelUiState.BluetoothOff
    }

    val watchedSet = settings.watchedAddresses.map { it.uppercase() }.toSet()
    val effectiveDevices = runtime.knownDevices.map { d ->
        d.copy(isWatched = watchedSet.contains(d.address.uppercase()))
    }
    val watchedDevices = if (settings.monitorAllDevices) {
        effectiveDevices
    } else {
        effectiveDevices.filter { it.isWatched }
    }
    val connectedWatched = watchedDevices.filter { it.isConnected }
    val primaryConnectedWatched = connectedWatched
        .sortedByDescending { it.isWatchLikely }
        .firstOrNull()

    if (!settings.enableRssiMonitor) {
        return RssiPanelUiState.Disabled(primaryConnectedWatched)
    }

    // 1. Live RSSI reading available on a connected watched device OR an active bound BLE beacon
    val liveDevice = connectedWatched
        .sortedByDescending { it.isWatchLikely }
        .firstOrNull { it.rssiDbm != null }
    if (liveDevice != null && liveDevice.rssiDbm != null) {
        return RssiPanelUiState.Live(liveDevice, liveDevice.rssiDbm)
    }

    val liveBeacon = runtime.boundBeacons
        .firstOrNull { it.isActive && it.rssiDbm != null }
    if (liveBeacon != null && liveBeacon.rssiDbm != null) {
        val pseudoDevice = BluetoothDeviceUiInfo(
            address = liveBeacon.address,
            name = "${liveBeacon.name} (信标)",
            typeLabel = "BLE 测距信标",
            isBonded = false,
            isConnected = true,
            isGattConnected = false,
            isWatched = true,
            isWatchLikely = false,
            rssiDbm = liveBeacon.rssiDbm,
            rssiSource = liveBeacon.rssiSource ?: "BLE信标",
            rssiProbeState = RssiProbeState.LIVE
        )
        return RssiPanelUiState.Live(pseudoDevice, liveBeacon.rssiDbm)
    }

    // 2. Watched device IS connected, but RSSI not yet available
    if (primaryConnectedWatched != null) {
        return when (primaryConnectedWatched.rssiProbeState) {
            RssiProbeState.UNAVAILABLE -> RssiPanelUiState.ConnectedUnavailable(primaryConnectedWatched)
            else -> RssiPanelUiState.ConnectedProbing(primaryConnectedWatched)
        }
    }

    // 3. No watched device connected, but a bound beacon is configured and awaiting scan packets
    if (runtime.boundBeacons.isNotEmpty() || settings.rssiBeaconAddresses.isNotEmpty()) {
        val beaconAddr = settings.rssiBeaconAddresses.firstOrNull()?.uppercase()
            ?: runtime.boundBeacons.first().address
        val beaconName = settings.rssiBeaconNames[beaconAddr]
            ?: runtime.boundBeacons.firstOrNull()?.name
            ?: beaconAddr
        val pseudoDevice = BluetoothDeviceUiInfo(
            address = beaconAddr,
            name = "$beaconName (信标)",
            typeLabel = "BLE 测距信标",
            isBonded = false,
            isConnected = true,
            isGattConnected = false,
            isWatched = true,
            isWatchLikely = false,
            rssiProbeState = RssiProbeState.PROBING
        )
        return RssiPanelUiState.ConnectedProbing(pseudoDevice)
    }

    // 4. No watched device connected, but another connected watch exists and is unchecked!
    // Avoid suggesting a non-watch accessory (tablet/earbuds) when the user already has a watched smartwatch that is simply offline.
    if (!settings.monitorAllDevices) {
        val hasWatchedSmartwatch = watchedDevices.any { it.isWatchLikely }
        val connectedUnwatched = effectiveDevices
            .filter { it.isConnected && !it.isWatched }
            .filter { it.isWatchLikely || !hasWatchedSmartwatch }
            .sortedByDescending { it.isWatchLikely }
            .firstOrNull()
        if (connectedUnwatched != null) {
            return RssiPanelUiState.ConnectedButUnwatched(
                suggestedDevice = connectedUnwatched,
                offlineWatchedCount = watchedDevices.size
            )
        }
    }

    return RssiPanelUiState.WaitingForWatchedConnection(offlineWatchedCount = watchedDevices.size)
}
