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

    private fun skipTarget(clickableNodeId: Int? = 10, bounds: NodeBounds = skipBounds) =
        SkipTarget(
            nodeId = 10,
            clickableNodeId = clickableNodeId,
            bounds = bounds,
            matchedBy = MatchReason.RESOURCE_ID
        )

    private fun activeState(
        target: SkipTarget?,
        isAdPlaying: Boolean = target != null,
        isCountdownActive: Boolean = false,
        isActiveWindow: Boolean = true,
        activeBounds: NodeBounds? = fullWindowBounds,
        isOccluded: Boolean = false
    ) = WindowScanState(
        isYouTubePresent = true,
        isYouTubeActiveWindow = isActiveWindow,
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
            canDispatchGestureNow = { true },
            dispatchTapGesture = { _, _ -> true },
            onSkipConfirmed = { confirmedSkips++ },
            schedulePoll = { scheduledDelay = it },
            cancelPoll = { scheduledDelay = null }
        )

        // First scan clicks the Skip button, but does NOT increment counter yet.
        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, clicks)
        assertEquals(0, confirmedSkips)
        assertNotNull(scheduledDelay)
        assertTrue(scheduledDelay!! > SkipOrchestrator.CLICK_COOLDOWN_MS)

        // Next scan sees the Skip button disappeared -> confirms exactly 1 skip.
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
            canDispatchGestureNow = { true },
            dispatchTapGesture = { _, cb ->
                gestures++
                gestureCallback = cb
                true
            },
            onSkipConfirmed = { confirmedSkips++ },
            schedulePoll = { scheduledDelay = it },
            cancelPoll = { scheduledDelay = null }
        )

        // Attempt 1: ACTION_CLICK returns true, scheduled past cooldown
        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, clicks)
        assertEquals(0, gestures)

        // Early scan during cooldown must reschedule for remaining cooldown instead of dropping timer
        now += 300L
        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(0, gestures)
        assertNotNull(scheduledDelay)
        assertTrue(scheduledDelay!! >= 350L)

        // After cooldown expires and button is still visible -> escalates to gesture tap
        now += 400L
        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, clicks)
        assertEquals(1, gestures)
        assertEquals(0, confirmedSkips)

        gestureCallback?.invoke(true)
        assertNotNull(scheduledDelay)

        // Button disappears -> counts 1 skip total (not 2)
        now += 400L
        orchestrator.onScan(activeState(target = null, isAdPlaying = false), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, confirmedSkips)
    }

    @Test
    fun cancelledGestureIsNotCountedAndRetriesWithinBudget() {
        var now = 1_000L
        val audio = FakeAudioController()
        var gestures = 0
        var lastCallback: ((Boolean) -> Unit)? = null
        var confirmedSkips = 0
        var scheduledDelay: Long? = null

        val orchestrator = SkipOrchestrator(
            clock = { now },
            audioController = audio,
            performAccessibilityClick = { false },
            canDispatchGestureNow = { true },
            dispatchTapGesture = { _, cb ->
                gestures++
                lastCallback = cb
                true
            },
            onSkipConfirmed = { confirmedSkips++ },
            schedulePoll = { scheduledDelay = it },
            cancelPoll = { scheduledDelay = null }
        )

        // Direct gesture attempt (non-clickable Litho node)
        orchestrator.onScan(activeState(skipTarget(clickableNodeId = null)), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, gestures)

        // System cancels the gesture
        lastCallback?.invoke(false)
        assertNotNull(scheduledDelay)

        // Even if button disappeared right after cancellation, a cancelled gesture is not counted
        now += 200L
        orchestrator.onScan(activeState(target = null, isAdPlaying = false), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(0, confirmedSkips)

        // New ad appears -> first gesture cancelled -> retries after cooldown and succeeds
        now += 500L
        orchestrator.onScan(activeState(skipTarget(clickableNodeId = null)), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(2, gestures)
        lastCallback?.invoke(false)

        now += 700L
        orchestrator.onScan(activeState(skipTarget(clickableNodeId = null)), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(3, gestures)
        lastCallback?.invoke(true)

        now += 400L
        orchestrator.onScan(activeState(target = null, isAdPlaying = false), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, confirmedSkips)
    }

    @Test
    fun refusesGestureOutsideActiveYouTubeWindowOrWhenOccluded() {
        var now = 1_000L
        val audio = FakeAudioController()
        var gestures = 0

        val orchestrator = SkipOrchestrator(
            clock = { now },
            audioController = audio,
            performAccessibilityClick = { false },
            canDispatchGestureNow = { true },
            dispatchTapGesture = { _, _ -> gestures++; true },
            onSkipConfirmed = {},
            schedulePoll = {},
            cancelPoll = {}
        )

        // Non-active interactive YouTube window (split-screen / PiP) -> never dispatch gesture
        orchestrator.onScan(
            activeState(skipTarget(clickableNodeId = null), isActiveWindow = false, activeBounds = null),
            autoSkipEnabled = true,
            muteDuringAdsEnabled = false
        )
        assertEquals(0, gestures)

        // Target occluded by an overlay window -> never dispatch gesture
        now += 100L
        orchestrator.onScan(
            activeState(skipTarget(clickableNodeId = null), isActiveWindow = true, isOccluded = true),
            autoSkipEnabled = true,
            muteDuringAdsEnabled = false
        )
        assertEquals(0, gestures)

        // Target bounds outside active YouTube window -> never dispatch gesture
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
    fun restoresAudioWhenLeavingYouTubeAfterDirectGesture() {
        var now = 1_000L
        val audio = FakeAudioController()
        var scheduledDelay: Long? = null

        val orchestrator = SkipOrchestrator(
            clock = { now },
            audioController = audio,
            performAccessibilityClick = { false },
            canDispatchGestureNow = { true },
            dispatchTapGesture = { _, _ -> true },
            onSkipConfirmed = {},
            schedulePoll = { scheduledDelay = it },
            cancelPoll = { scheduledDelay = null }
        )

        // Direct gesture while muted must still schedule a follow-up poll
        orchestrator.onScan(
            activeState(skipTarget(clickableNodeId = null), isAdPlaying = true),
            autoSkipEnabled = true,
            muteDuringAdsEnabled = true
        )
        assertTrue(audio.isMuted)
        assertNotNull(scheduledDelay)

        // User leaves YouTube before another accessibility event arrives -> scheduled poll runs & restores audio
        now += scheduledDelay!!
        orchestrator.onScan(nonYouTubeState(), autoSkipEnabled = true, muteDuringAdsEnabled = true)
        assertFalse(audio.isMuted)
        assertNull(scheduledDelay)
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
            canDispatchGestureNow = { true },
            dispatchTapGesture = { _, _ -> true },
            onSkipConfirmed = { confirmedSkips++ },
            schedulePoll = {},
            cancelPoll = {}
        )

        // Ad 1 skipped
        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        now += 300L
        orchestrator.onScan(activeState(target = null, isAdPlaying = true, isCountdownActive = true), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(1, confirmedSkips)

        // Ad 2 appears just 800ms later (well under any legacy 2500ms dedupe window)
        now += 800L
        orchestrator.onScan(activeState(skipTarget()), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        now += 300L
        orchestrator.onScan(activeState(target = null, isAdPlaying = false), autoSkipEnabled = true, muteDuringAdsEnabled = false)
        assertEquals(2, confirmedSkips)
    }
}
