package com.wristguard.app.engine

import com.wristguard.app.data.BluetoothDeviceUiInfo
import com.wristguard.app.data.GuardRuntimeState
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.RssiProbeState
import com.wristguard.app.data.RssiSmoothingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RssiLogicTest {

    @Test
    fun isWatchLikelyName_identifiesWatchesAndExcludesEarbudsAndTablets() {
        assertTrue(BluetoothDeviceInspector.isWatchLikelyName("Smart Watch Pro"))
        assertTrue(BluetoothDeviceInspector.isWatchLikelyName("Sport Watch 4"))
        assertTrue(BluetoothDeviceInspector.isWatchLikelyName("Fitness Band 9"))
        assertTrue(BluetoothDeviceInspector.isWatchLikelyName("Smart GT 4"))
        assertTrue(BluetoothDeviceInspector.isWatchLikelyName("Mi Band 8"))
        assertTrue(BluetoothDeviceInspector.isWatchLikelyName("Garmin Forerunner 265"))
        assertTrue(BluetoothDeviceInspector.isWatchLikelyName("Amazfit GTS 4"))
        assertTrue(BluetoothDeviceInspector.isWatchLikelyName("智能手表"))
        assertTrue(BluetoothDeviceInspector.isWatchLikelyName("运动手环"))

        // Non-watch accessories must not be misclassified as watches
        assertFalse(BluetoothDeviceInspector.isWatchLikelyName("Wireless Buds Pro"))
        assertFalse(BluetoothDeviceInspector.isWatchLikelyName("Studio Earbuds 5"))
        assertFalse(BluetoothDeviceInspector.isWatchLikelyName("Android Tablet Pro"))
        assertFalse(BluetoothDeviceInspector.isWatchLikelyName("Sport Earbuds X"))
        assertFalse(BluetoothDeviceInspector.isWatchLikelyName("Ultrabook Laptop X"))
        assertFalse(BluetoothDeviceInspector.isWatchLikelyName("Portable Sound Box"))
        assertFalse(BluetoothDeviceInspector.isWatchLikelyName("MY_CAR_AUDIO"))
        assertFalse(BluetoothDeviceInspector.isWatchLikelyName(""))
    }

    @Test
    fun targetMatcher_matchesExactMacAndExactName_rejectsGenericCollisions() {
        val watchMac = "AA:BB:CC:DD:EE:01"
        val earbudsMac = "AA:BB:CC:DD:EE:02"
        val targets = mapOf(watchMac to "SAMSUNG WATCH GALAXY 7")
        val otherKnown = setOf(earbudsMac)

        // Exact MAC match (case-insensitive)
        assertEquals(
            watchMac,
            RssiTargetMatcher.matchTarget("aa:bb:cc:dd:ee:01", null, targets, otherKnown)
        )

        // Exact name match with rotating BLE RPA MAC
        assertEquals(
            watchMac,
            RssiTargetMatcher.matchTarget("7A:12:34:56:78:90", "SAMSUNG WATCH GALAXY 7", targets, otherKnown)
        )

        // Conservative truncated BLE advertisement name
        assertEquals(
            watchMac,
            RssiTargetMatcher.matchTarget("7A:12:34:56:78:90", "SAMSUNG WATCH GALAXY", targets, otherKnown)
        )

        // BLE advertising suffix (e.g. "SAMSUNG WATCH GALAXY 7-A1B")
        assertEquals(
            watchMac,
            RssiTargetMatcher.matchTarget("7A:12:34:56:78:99", "SAMSUNG WATCH GALAXY 7-A1B", targets, otherKnown)
        )

        // Generic brand/category tokens MUST NOT match (previously caused false alarms!)
        assertNull(RssiTargetMatcher.matchTarget("7A:12:34:56:78:91", "SAMSUNG", targets, otherKnown))
        assertNull(RssiTargetMatcher.matchTarget("7A:12:34:56:78:92", "WATCH", targets, otherKnown))
        assertNull(RssiTargetMatcher.matchTarget("7A:12:34:56:78:93", "SAMSUNG WATCH", targets, otherKnown))

        // Different category product MUST NOT match
        assertNull(RssiTargetMatcher.matchTarget("7A:12:34:56:78:94", "SAMSUNG Earbuds Pro", targets, otherKnown))

        // Known other device MAC MUST NEVER match even if name somehow matches
        assertNull(RssiTargetMatcher.matchTarget(earbudsMac, "SAMSUNG WATCH GALAXY 7", targets, otherKnown))

        // Blank/empty inputs
        assertNull(RssiTargetMatcher.matchTarget(null, null, targets, otherKnown))
        assertNull(RssiTargetMatcher.matchTarget("7A:12:34:56:78:95", "   ", targets, otherKnown))
        assertNull(RssiTargetMatcher.matchTarget(watchMac, "SAMSUNG WATCH GALAXY 7", emptyMap(), otherKnown))
    }

    @Test
    fun targetMatcher_rejectsAmbiguousMultipleTargets() {
        val targets = mapOf(
            "AA:BB:CC:DD:EE:11" to "ACME WATCH PRO 2",
            "AA:BB:CC:DD:EE:12" to "ACME WATCH PRO 2"
        )
        assertNull(RssiTargetMatcher.matchTarget("7A:00:00:00:00:01", "ACME WATCH PRO 2", targets))
        // Exact MAC still resolves unambiguously
        assertEquals(
            "AA:BB:CC:DD:EE:12",
            RssiTargetMatcher.matchTarget("AA:BB:CC:DD:EE:12", "ACME WATCH PRO 2", targets)
        )
    }

    @Test
    fun alarmStateTracker_requiresContinuousWeakSamples_andResetsOnStaleGap() {
        var state = RssiWeakTrackerState()

        // t=0s: first weak sample (-76 < -72)
        val (s1, o1) = RssiAlarmStateTracker.evaluate(
            previous = state,
            smoothedDbm = -76,
            thresholdDbm = -72,
            hysteresisDbm = 5,
            holdSeconds = 6,
            sampleIntervalSeconds = 2,
            nowMs = 0L
        )
        state = s1
        assertEquals(RssiEvaluationOutcome.Holding(0, 6), o1)

        // t=15s: stale gap (> 10s max gap!) -> MUST reset window, NOT trigger false alarm!
        val (s2, o2) = RssiAlarmStateTracker.evaluate(
            previous = state,
            smoothedDbm = -76,
            thresholdDbm = -72,
            hysteresisDbm = 5,
            holdSeconds = 6,
            sampleIntervalSeconds = 2,
            nowMs = 15_000L
        )
        state = s2
        assertEquals(RssiEvaluationOutcome.Holding(0, 6), o2)
        assertEquals(1, state.consecutiveWeakSamples)

        // Continuous samples at t=17s, t=19s, t=21s -> reaches 6s hold with 4 consecutive samples -> Triggered!
        val (s3, o3) = RssiAlarmStateTracker.evaluate(state, -77, -72, 5, 6, 2, 17_000L)
        assertEquals(RssiEvaluationOutcome.Holding(2, 6), o3)
        val (s4, o4) = RssiAlarmStateTracker.evaluate(s3, -78, -72, 5, 6, 2, 19_000L)
        assertEquals(RssiEvaluationOutcome.Holding(4, 6), o4)
        val (s5, o5) = RssiAlarmStateTracker.evaluate(s4, -79, -72, 5, 6, 2, 21_000L)
        assertEquals(RssiEvaluationOutcome.Triggered, o5)
        assertTrue(s5.warningActive)

        // Once triggered, signal in hysteresis band [-72, -67) stays InHysteresisBand
        val (s6, o6) = RssiAlarmStateTracker.evaluate(s5, -70, -72, 5, 6, 2, 23_000L)
        assertEquals(RssiEvaluationOutcome.InHysteresisBand, o6)
        assertTrue(s6.warningActive)

        // Signal >= -67 recovers cleanly
        val (s7, o7) = RssiAlarmStateTracker.evaluate(s6, -67, -72, 5, 6, 2, 25_000L)
        assertEquals(RssiEvaluationOutcome.Recovered(true), o7)
        assertFalse(s7.warningActive)
        assertNull(s7.belowSinceMs)
    }

    @Test
    fun alarmStateTracker_resetsPreTriggerDipWhenSignalReturnsAboveThreshold() {
        val (s1, o1) = RssiAlarmStateTracker.evaluate(
            previous = RssiWeakTrackerState(),
            smoothedDbm = -75,
            thresholdDbm = -72,
            hysteresisDbm = 5,
            holdSeconds = 6,
            sampleIntervalSeconds = 2,
            nowMs = 0L
        )
        assertEquals(RssiEvaluationOutcome.Holding(0, 6), o1)

        // Signal returns to -70 (above -72 threshold, below -67 recovery) BEFORE hold completed -> resets!
        val (s2, o2) = RssiAlarmStateTracker.evaluate(s1, -70, -72, 5, 6, 2, 2_000L)
        assertEquals(RssiEvaluationOutcome.Normal, o2)
        assertNull(s2.belowSinceMs)

        // Next brief dip at t=7s starts fresh from 0/6 instead of falsely triggering at 7/6
        val (_, o3) = RssiAlarmStateTracker.evaluate(s2, -74, -72, 5, 6, 2, 7_000L)
        assertEquals(RssiEvaluationOutcome.Holding(0, 6), o3)
    }

    @Test
    fun smoother_resistsSingleOutlierDip() {
        val smoother = RssiSmoother()
        smoother.push(-60, RssiSmoothingMode.BALANCED)
        smoother.push(-61, RssiSmoothingMode.BALANCED)
        val afterSpike = smoother.push(-95, RssiSmoothingMode.BALANCED)
        // Single sudden -95 dip must not drag smoothed value below -72 threshold
        assertTrue("Expected smoothed RSSI >= -70 after single spike, got $afterSpike", afterSpike >= -70)
    }

    @Test
    fun resolveRssiPanelUiState_detectsConnectedButUnwatchedWatch() {
        val earbuds = BluetoothDeviceUiInfo(
            address = "AA:BB:CC:DD:EE:02",
            name = "Wireless Earbuds Pro",
            typeLabel = "双模（经典+BLE）",
            isBonded = true,
            isConnected = false,
            isGattConnected = false,
            isWatched = true,
            isWatchLikely = false
        )
        val smartWatch = BluetoothDeviceUiInfo(
            address = "AA:BB:CC:DD:EE:01",
            name = "Smart Watch Pro",
            typeLabel = "双模（经典+BLE）",
            isBonded = true,
            isConnected = true,
            isGattConnected = false,
            isWatched = false,
            isWatchLikely = true
        )
        val tablet = BluetoothDeviceUiInfo(
            address = "AA:BB:CC:DD:EE:03",
            name = "Android Tablet Pro",
            typeLabel = "BLE 低功耗",
            isBonded = true,
            isConnected = true,
            isGattConnected = true,
            isWatched = false,
            isWatchLikely = false
        )

        val settings = GuardSettings(
            watchedAddresses = setOf(earbuds.address),
            monitorAllDevices = false,
            enableRssiMonitor = true
        )
        val runtime = GuardRuntimeState(
            isBluetoothEnabled = true,
            knownDevices = listOf(earbuds, tablet, smartWatch)
        )

        val uiState = resolveRssiPanelUiState(settings, runtime)
        assertTrue(uiState is RssiPanelUiState.ConnectedButUnwatched)
        val unwatched = uiState as RssiPanelUiState.ConnectedButUnwatched
        // Should prefer the watch-likely device over tablet
        assertEquals(smartWatch.address, unwatched.suggestedDevice.address)
        assertEquals(1, unwatched.offlineWatchedCount)
    }

    @Test
    fun resolveRssiPanelUiState_handlesProbingUnavailableLiveAndBluetoothOff() {
        val watchProbing = BluetoothDeviceUiInfo(
            address = "AA:BB:CC:DD:EE:01",
            name = "Smart Watch Pro",
            typeLabel = "双模（经典+BLE）",
            isBonded = true,
            isConnected = true,
            isGattConnected = false,
            isWatched = true,
            isWatchLikely = true,
            rssiDbm = null,
            rssiProbeState = RssiProbeState.PROBING
        )
        val settings = GuardSettings(
            watchedAddresses = setOf("aa:bb:cc:dd:ee:01"), // lowercase to test case-insensitivity
            monitorAllDevices = false
        )

        val probingState = resolveRssiPanelUiState(
            settings,
            GuardRuntimeState(isBluetoothEnabled = true, knownDevices = listOf(watchProbing))
        )
        assertTrue(probingState is RssiPanelUiState.ConnectedProbing)

        val unavailableState = resolveRssiPanelUiState(
            settings,
            GuardRuntimeState(
                isBluetoothEnabled = true,
                knownDevices = listOf(watchProbing.copy(rssiProbeState = RssiProbeState.UNAVAILABLE))
            )
        )
        assertTrue(unavailableState is RssiPanelUiState.ConnectedUnavailable)

        val liveState = resolveRssiPanelUiState(
            settings,
            GuardRuntimeState(
                isBluetoothEnabled = true,
                knownDevices = listOf(watchProbing.copy(rssiDbm = -64, rssiProbeState = RssiProbeState.LIVE))
            )
        )
        assertTrue(liveState is RssiPanelUiState.Live)
        assertEquals(-64, (liveState as RssiPanelUiState.Live).dbm)

        val btOffState = resolveRssiPanelUiState(
            settings,
            GuardRuntimeState(isBluetoothEnabled = false, knownDevices = listOf(watchProbing))
        )
        assertEquals(RssiPanelUiState.BluetoothOff, btOffState)
    }

    @Test
    fun targetMatcher_handlesLowercaseTargetKeys_andRejectsNumericModelMismatch() {
        val lowercaseTargets = mapOf("aa:bb:cc:dd:ee:01" to "ACME WATCH PRO 3")

        // Exact MAC match even when target map contains lowercase MAC keys
        assertEquals(
            "AA:BB:CC:DD:EE:01",
            RssiTargetMatcher.matchTarget("AA:BB:CC:DD:EE:01", null, lowercaseTargets)
        )

        // Must NOT match different numeric model ("PRO 30" or "PRO 2" vs "PRO 3")
        assertNull(RssiTargetMatcher.matchTarget("7A:12:34:56:78:01", "ACME WATCH PRO 30", lowercaseTargets))
        assertNull(RssiTargetMatcher.matchTarget("7A:12:34:56:78:02", "ACME WATCH PRO 2", lowercaseTargets))

        // Valid delimiter-aligned suffix and truncated prefix still match
        assertEquals(
            "AA:BB:CC:DD:EE:01",
            RssiTargetMatcher.matchTarget("7A:12:34:56:78:03", "ACME WATCH PRO 3-6F2", lowercaseTargets)
        )
        assertEquals(
            "AA:BB:CC:DD:EE:01",
            RssiTargetMatcher.matchTarget("7A:12:34:56:78:04", "ACME WATCH PRO", lowercaseTargets)
        )
    }

    @Test
    fun smoother_resetsStaleWindowAfterLongGap() {
        val smoother = RssiSmoother()
        // 4 old weak samples at t=0..6s
        smoother.push(-88, RssiSmoothingMode.BALANCED, nowMs = 0L)
        smoother.push(-88, RssiSmoothingMode.BALANCED, nowMs = 2_000L)
        smoother.push(-88, RssiSmoothingMode.BALANCED, nowMs = 4_000L)
        smoother.push(-88, RssiSmoothingMode.BALANCED, nowMs = 6_000L)

        // 60 seconds later user is right next to phone (-55 dBm): stale history must NOT poison the new sample
        val fresh = smoother.push(-55, RssiSmoothingMode.BALANCED, nowMs = 66_000L)
        assertEquals(-55, fresh)
    }

    @Test
    fun alarmStateTracker_supportsScanFallbackCadence_andZeroStartTimestamp() {
        // 1. Continuous sample starting from nowMs = 0L must stay continuous at t = 2_000L
        val (s0, o0) = RssiAlarmStateTracker.evaluate(
            previous = RssiWeakTrackerState(),
            smoothedDbm = -78,
            thresholdDbm = -72,
            hysteresisDbm = 5,
            holdSeconds = 6,
            sampleIntervalSeconds = 2,
            nowMs = 0L
        )
        assertEquals(RssiEvaluationOutcome.Holding(0, 6), o0)
        val (s1, o1) = RssiAlarmStateTracker.evaluate(s0, -78, -72, 5, 6, 2, nowMs = 2_000L)
        assertEquals(RssiEvaluationOutcome.Holding(2, 6), o1)
        assertEquals(2, s1.consecutiveWeakSamples)

        // 2. BLE scan fallback readings arriving 11s apart MUST accumulate and trigger (not reset every burst)
        val (b1, bo1) = RssiAlarmStateTracker.evaluate(
            previous = RssiWeakTrackerState(),
            smoothedDbm = -86,
            thresholdDbm = -82,
            hysteresisDbm = 5,
            holdSeconds = 6,
            sampleIntervalSeconds = 2,
            nowMs = 1_000L,
            isScanFallback = true
        )
        assertEquals(RssiEvaluationOutcome.Holding(0, 6), bo1)
        val (b2, bo2) = RssiAlarmStateTracker.evaluate(
            previous = b1,
            smoothedDbm = -87,
            thresholdDbm = -82,
            hysteresisDbm = 5,
            holdSeconds = 6,
            sampleIntervalSeconds = 2,
            nowMs = 12_000L, // 11s gap (typical BLE scan fallback burst interval)
            isScanFallback = true
        )
        assertEquals(RssiEvaluationOutcome.Triggered, bo2)
        assertTrue(b2.warningActive)

        // 3. Stale gap after an active warning resets warningActive so hysteresis doesn't stay stuck
        val (afterStale, staleOutcome) = RssiAlarmStateTracker.evaluate(
            previous = b2,
            smoothedDbm = -86,
            thresholdDbm = -82,
            hysteresisDbm = 5,
            holdSeconds = 6,
            sampleIntervalSeconds = 2,
            nowMs = 60_000L,
            isScanFallback = true
        )
        assertEquals(RssiEvaluationOutcome.Holding(0, 6), staleOutcome)
        assertFalse(afterStale.warningActive)
    }

    @Test
    fun escalationPolicy_rejectsFrozenReadings_andRequiresFreshConfirmationAfterStart() {
        val startedMs = 10_000L
        val frozenGattReading = RssiReading("AA:BB:CC:DD:EE:01", -86, -86, "GATT", timestampMs = 10_000L)
        val frozenScanReading = RssiReading("AA:BB:CC:DD:EE:01", -86, -86, "BLE扫描", timestampMs = 10_000L)

        // 10s later (default escalation end) with NO new GATT sample -> must NOT escalate
        assertFalse(RssiEscalationPolicy.isReadingFresh(10_000L, 20_000L, sampleIntervalSeconds = 2, isScanFallback = false))
        assertFalse(
            RssiEscalationPolicy.shouldEscalateAtCountdownEnd(
                reading = frozenGattReading,
                escalationStartedMs = startedMs,
                nowMs = 20_000L,
                thresholdDbm = -82,
                sampleIntervalSeconds = 2
            )
        )

        // Even for BLE scan fallback within 16s freshness, a single frozen reading from before countdown started must NOT escalate
        assertFalse(
            RssiEscalationPolicy.shouldEscalateAtCountdownEnd(
                reading = frozenScanReading,
                escalationStartedMs = startedMs,
                nowMs = 20_000L,
                thresholdDbm = -82,
                sampleIntervalSeconds = 2
            )
        )

        // Fresh weak sample received AFTER countdown started -> escalates
        val freshWeak = RssiReading("AA:BB:CC:DD:EE:01", -85, -85, "GATT", timestampMs = 18_500L)
        assertTrue(
            RssiEscalationPolicy.shouldEscalateAtCountdownEnd(
                reading = freshWeak,
                escalationStartedMs = startedMs,
                nowMs = 20_000L,
                thresholdDbm = -82,
                sampleIntervalSeconds = 2
            )
        )

        // Fresh recovered sample -> must NOT escalate
        val freshRecovered = RssiReading("AA:BB:CC:DD:EE:01", -78, -78, "GATT", timestampMs = 18_500L)
        assertFalse(
            RssiEscalationPolicy.shouldEscalateAtCountdownEnd(
                reading = freshRecovered,
                escalationStartedMs = startedMs,
                nowMs = 20_000L,
                thresholdDbm = -82,
                sampleIntervalSeconds = 2
            )
        )
    }

    @Test
    fun connectionStateResolver_expiresAclHintWhenReflectionDefinitivelyFalse() {
        // Within 6s grace window after ACTION_ACL_CONNECTED -> connected
        assertTrue(
            ConnectionStateResolver.isConnected(
                reflectionConnected = false,
                isGattConnected = false,
                isProfileConnected = false,
                aclHintTimestampMs = 1_000L,
                nowMs = 5_000L
            )
        )
        // Past 6s grace window while reflection definitively returns false -> disconnected (prevents stuck UI)
        assertFalse(
            ConnectionStateResolver.isConnected(
                reflectionConnected = false,
                isGattConnected = false,
                isProfileConnected = false,
                aclHintTimestampMs = 1_000L,
                nowMs = 8_000L
            )
        )
        // If reflection fails (null), fall back to ACL hint safely
        assertTrue(
            ConnectionStateResolver.isConnected(
                reflectionConnected = null,
                isGattConnected = false,
                isProfileConnected = false,
                aclHintTimestampMs = 1_000L,
                nowMs = 60_000L
            )
        )
        // Official profile or GATT always counts as connected
        assertTrue(
            ConnectionStateResolver.isConnected(
                reflectionConnected = false,
                isGattConnected = false,
                isProfileConnected = true,
                aclHintTimestampMs = null,
                nowMs = 60_000L
            )
        )
    }

    @Test
    fun resolveRssiPanelUiState_returnsDisabledWhenOff_andDoesNotSuggestTabletWhenWatchedWatchOffline() {
        val watchOffline = BluetoothDeviceUiInfo(
            address = "AA:BB:CC:DD:EE:01",
            name = "Smart Watch Pro",
            typeLabel = "双模（经典+BLE）",
            isBonded = true,
            isConnected = false,
            isGattConnected = false,
            isWatched = true,
            isWatchLikely = true
        )
        val tabletOnline = BluetoothDeviceUiInfo(
            address = "AA:BB:CC:DD:EE:03",
            name = "Android Tablet Pro",
            typeLabel = "BLE 低功耗",
            isBonded = true,
            isConnected = true,
            isGattConnected = true,
            isWatched = false,
            isWatchLikely = false
        )

        // When user already watches a smartwatch (currently offline) and only a tablet is connected,
        // wait for the watched watch rather than nagging the user to watch their tablet.
        val waitState = resolveRssiPanelUiState(
            settings = GuardSettings(watchedAddresses = setOf(watchOffline.address), enableRssiMonitor = true),
            runtime = GuardRuntimeState(isBluetoothEnabled = true, knownDevices = listOf(watchOffline, tabletOnline))
        )
        assertEquals(RssiPanelUiState.WaitingForWatchedConnection(offlineWatchedCount = 1), waitState)

        // When enableRssiMonitor is false, must return Disabled (NOT ConnectedProbing!)
        val watchOnline = watchOffline.copy(isConnected = true, rssiProbeState = RssiProbeState.IDLE)
        val disabledState = resolveRssiPanelUiState(
            settings = GuardSettings(watchedAddresses = setOf(watchOffline.address), enableRssiMonitor = false),
            runtime = GuardRuntimeState(isBluetoothEnabled = true, knownDevices = listOf(watchOnline))
        )
        assertTrue(disabledState is RssiPanelUiState.Disabled)
        assertEquals(watchOnline.address, (disabledState as RssiPanelUiState.Disabled).connectedWatchedDevice?.address)
    }
}
