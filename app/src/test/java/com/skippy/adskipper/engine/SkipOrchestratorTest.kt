package com.skippy.adskipper.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipOrchestratorTest {

    private class FakeAudioController : AdAudioController {
        override var isMuted: Boolean = false
            private set
        var restoreCalls: Int = 0
            private set

        override fun onAdStateChanged(isAdPlaying: Boolean, featureEnabled: Boolean) {
            if (!featureEnabled) {
                restoreImmediately()
                return
            }
            if (isAdPlaying) {
                isMuted = true
            } else if (isMuted) {
                isMuted = false
            }
        }

        override fun restoreImmediately() {
            restoreCalls++
            isMuted = false
        }
    }

    private val fullWindowBounds = NodeBounds(0, 0, 1080, 2400)
    private val skipBounds = NodeBounds(800, 500, 1040, 580)
    private val alternateSkipBounds = NodeBounds(700, 620, 960, 700)

    private fun skipTarget(
        clickableNodeId: Int? = 10,
        bounds: NodeBounds = skipBounds,
        resourceId: String? = "skip_ad_button",
        label: String? = "skip"
    ) = SkipTarget(
        nodeId = 10,
        clickableNodeId = clickableNodeId,
        bounds = bounds,
        matchedBy = MatchReason.RESOURCE_ID,
        identity = SkipTargetIdentity(
            resourceId = resourceId,
            normalizedLabel = label,
            matchedBy = MatchReason.RESOURCE_ID,
            bounds = bounds
        )
    )

    private fun activeState(
        target: SkipTarget?,
        isAdPlaying: Boolean = target != null,
        isCountdownActive: Boolean = false,
        isActiveWindow: Boolean = true,
        activeWindowId: Int? = if (isActiveWindow) 42 else null,
        activeBounds: NodeBounds? = if (isActiveWindow && activeWindowId != null) fullWindowBounds else null,
        isOccluded: Boolean = false
    ) = WindowScanState(
        isYouTubePresent = true,
        isYouTubeActiveWindow = isActiveWindow,
        activeWindowId = activeWindowId,
        activeWindowBounds = activeBounds,
        isTargetOccluded = isOccluded,
        scanResult = AdScanResult(
            skipTarget = target,
            isAdPlaying = isAdPlaying,
            isCountdownActive = isCountdownActive
        )
    )

    private fun nonYouTubeState() = WindowScanState(
        isYouTubePresent = false,
        isYouTubeActiveWindow = false,
        activeWindowId = null,
        activeWindowBounds = null,
        isTargetOccluded = false,
        scanResult = AdScanResult(null, isAdPlaying = false, isCountdownActive = false)
    )

    @Test
    fun countsSkipOnlyAfterTargetDisappears() {
        var now = 1_000L
        val audio = FakeAudioController()
        var clicks = 0
        var confirmedSkips = 0
        var scheduledDelay: Long? = null

        val orchestrator = SkipOrchestrator(
            clock = { now },
            audioController = audio,
            performAccessibilityClick = { clicks++; true },
            canDispatchGestureNow = { _, _ -> true },
            dispatchTapGesture = { _, _ -> true },
            onSkipConfirmed = { confirmedSkips++ },
            schedulePoll = { scheduledDelay = it },
            cancelPoll = { scheduledDelay = null }
        )

        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, clicks)
        assertEquals(0, confirmedSkips)
        assertNotNull(scheduledDelay)
        assertTrue(scheduledDelay!! > SkipOrchestrator.CLICK_COOLDOWN_MS)

        now += 700L
        orchestrator.onScan(activeState(target = null, isAdPlaying = false), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, confirmedSkips)
        assertNull(scheduledDelay)
    }

    @Test
    fun escalatesIgnoredAccessibilityClickToGestureAfterCooldownAndCountsOnce() {
        var now = 1_000L
        val audio = FakeAudioController()
        var clicks = 0
        var gestures = 0
        var gestureCallback: ((Boolean) -> Unit)? = null
        var confirmedSkips = 0
        var scheduledDelay: Long? = null

        val orchestrator = SkipOrchestrator(
            clock = { now },
            audioController = audio,
            performAccessibilityClick = { clicks++; true },
            canDispatchGestureNow = { windowId, _ -> windowId == 42 },
            dispatchTapGesture = { _, cb ->
                gestures++
                gestureCallback = cb
                true
            },
            onSkipConfirmed = { confirmedSkips++ },
            schedulePoll = { scheduledDelay = it },
            cancelPoll = { scheduledDelay = null }
        )

        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, clicks)
        assertEquals(0, gestures)

        now += 300L
        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(0, gestures)
        assertNotNull(scheduledDelay)
        assertTrue(scheduledDelay!! >= 350L)

        now += 400L
        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, clicks)
        assertEquals(1, gestures)
        assertEquals(0, confirmedSkips)

        gestureCallback?.invoke(true)
        assertNotNull(scheduledDelay)

        now += 400L
        orchestrator.onScan(activeState(target = null, isAdPlaying = false), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, confirmedSkips)
    }

    @Test
    fun defersConfirmationWhileGestureInFlightAndDoesNotCountLateCancellation() {
        var now = 1_000L
        val audio = FakeAudioController()
        var gestureCallback: ((Boolean) -> Unit)? = null
        var confirmedSkips = 0

        val orchestrator = SkipOrchestrator(
            clock = { now },
            audioController = audio,
            performAccessibilityClick = { false },
            canDispatchGestureNow = { _, _ -> true },
            dispatchTapGesture = { _, cb ->
                gestureCallback = cb
                true
            },
            onSkipConfirmed = { confirmedSkips++ },
            schedulePoll = {},
            cancelPoll = {}
        )

        // Dispatch gesture (now in flight)
        orchestrator.onScan(activeState(skipTarget(clickableNodeId = null)), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        // Target disappears BEFORE gesture callback returns -> must NOT count yet
        now += 30L
        orchestrator.onScan(activeState(target = null, isAdPlaying = false), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(0, confirmedSkips)

        // Late cancellation arrives -> still must NOT count
        gestureCallback?.invoke(false)
        assertEquals(0, confirmedSkips)

        // Now repeat with gesture succeeding after target disappears -> counts 1 on callback
        now += 500L
        orchestrator.onScan(activeState(skipTarget(clickableNodeId = null)), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        now += 30L
        orchestrator.onScan(activeState(target = null, isAdPlaying = false), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(0, confirmedSkips)

        gestureCallback?.invoke(true)
        assertEquals(1, confirmedSkips)
    }

    @Test
    fun refusesGestureWithoutVerifiedActiveWindowIdOrWhenOccluded() {
        var now = 1_000L
        val audio = FakeAudioController()
        var gestures = 0

        val orchestrator = SkipOrchestrator(
            clock = { now },
            audioController = audio,
            performAccessibilityClick = { false },
            canDispatchGestureNow = { _, _ -> true },
            dispatchTapGesture = { _, _ -> gestures++; true },
            onSkipConfirmed = {},
            schedulePoll = {},
            cancelPoll = {}
        )

        // Non-active interactive YouTube window
        orchestrator.onScan(
            activeState(skipTarget(clickableNodeId = null), isActiveWindow = false),
            autoSkipEnabled = true,
            muteDuringAdsEnabled = false
        )
        assertEquals(0, gestures)

        // Active YouTube window missing interactive-window entry (activeWindowId == null)
        now += 100L
        orchestrator.onScan(
            activeState(
                skipTarget(clickableNodeId = null),
                isActiveWindow = true,
                activeWindowId = null,
                activeBounds = fullWindowBounds
            ),
            autoSkipEnabled = true,
            muteDuringAdsEnabled = false
        )
        assertEquals(0, gestures)

        // Occluded target
        now += 100L
        orchestrator.onScan(
            activeState(skipTarget(clickableNodeId = null), isActiveWindow = true, isOccluded = true),
            autoSkipEnabled = true,
            muteDuringAdsEnabled = false
        )
        assertEquals(0, gestures)

        // Bounds outside active window
        now += 100L
        val outsideBounds = NodeBounds(1100, 500, 1300, 580)
        orchestrator.onScan(
            activeState(skipTarget(clickableNodeId = null, bounds = outsideBounds), isActiveWindow = true),
            autoSkipEnabled = true,
            muteDuringAdsEnabled = false
        )
        assertEquals(0, gestures)
    }

    @Test
    fun restoresAudioWhenYouTubeBecomesInactiveOrUserLeavesAfterGesture() {
        var now = 1_000L
        val audio = FakeAudioController()
        var scheduledDelay: Long? = null

        val orchestrator = SkipOrchestrator(
            clock = { now },
            audioController = audio,
            performAccessibilityClick = { false },
            canDispatchGestureNow = { _, _ -> true },
            dispatchTapGesture = { _, _ -> true },
            onSkipConfirmed = {},
            schedulePoll = { scheduledDelay = it },
            cancelPoll = { scheduledDelay = null }
        )

        // Active YouTube ad -> mutes and dispatches gesture
        orchestrator.onScan(
            activeState(skipTarget(clickableNodeId = null), isAdPlaying = true),
            autoSkipEnabled = true,
            muteDuringAdsEnabled = true
        )
        assertTrue(audio.isMuted)
        assertNotNull(scheduledDelay)

        // Another app becomes active while YouTube stays visible in split-screen/PiP -> must unmute immediately
        now += 400L
        orchestrator.onScan(
            activeState(skipTarget(clickableNodeId = null), isAdPlaying = true, isActiveWindow = false),
            autoSkipEnabled = true,
            muteDuringAdsEnabled = true
        )
        assertFalse(audio.isMuted)

        // Leave YouTube completely -> remains unmuted and cancels polling
        now += 400L
        orchestrator.onScan(nonYouTubeState(), autoSkipEnabled = true, muteDuringAdsEnabled = true)
        assertFalse(audio.isMuted)
        assertNull(scheduledDelay)
    }

    @Test
    fun startsFreshAttemptWhenReplacedByDifferentSkipControl() {
        var now = 1_000L
        val audio = FakeAudioController()
        var clicks = 0
        var confirmedSkips = 0

        val orchestrator = SkipOrchestrator(
            clock = { now },
            audioController = audio,
            performAccessibilityClick = { clicks++; true },
            canDispatchGestureNow = { _, _ -> false },
            dispatchTapGesture = { _, _ -> false },
            onSkipConfirmed = { confirmedSkips++ },
            schedulePoll = {},
            cancelPoll = {}
        )

        // Exhaust all retries on Control A
        val controlA = skipTarget(bounds = skipBounds, resourceId = "skip_ad_button")
        orchestrator.onScan(activeState(controlA), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        now += 700L
        orchestrator.onScan(activeState(controlA), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        now += 700L
        orchestrator.onScan(activeState(controlA), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(3, clicks)

        // Further scan on Control A does not click (budget exhausted)
        now += 700L
        orchestrator.onScan(activeState(controlA), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(3, clicks)

        // Control B replaces Control A directly -> gets a fresh attempt immediately
        val controlB = skipTarget(bounds = alternateSkipBounds, resourceId = "modern_skip_ad_text")
        now += 100L
        orchestrator.onScan(activeState(controlB), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(4, clicks)
        assertEquals(1, confirmedSkips)

        // Control B disappears -> confirms second skip
        now += 300L
        orchestrator.onScan(activeState(target = null, isAdPlaying = false), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(2, confirmedSkips)
    }

    @Test
    fun countsConsecutiveBackToBackAdsAccuratelyWithoutTimeSuppression() {
        var now = 1_000L
        val audio = FakeAudioController()
        var confirmedSkips = 0

        val orchestrator = SkipOrchestrator(
            clock = { now },
            audioController = audio,
            performAccessibilityClick = { true },
            canDispatchGestureNow = { _, _ -> true },
            dispatchTapGesture = { _, _ -> true },
            onSkipConfirmed = { confirmedSkips++ },
            schedulePoll = {},
            cancelPoll = {}
        )

        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        now += 300L
        orchestrator.onScan(activeState(target = null, isAdPlaying = true, isCountdownActive = true), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, confirmedSkips)

        now += 800L
        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        now += 300L
        orchestrator.onScan(activeState(target = null, isAdPlaying = false), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(2, confirmedSkips)
    }
}
