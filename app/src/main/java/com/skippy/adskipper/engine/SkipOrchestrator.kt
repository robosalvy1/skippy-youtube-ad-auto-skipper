package com.skippy.adskipper.engine

interface AdAudioController {
    val isMuted: Boolean
    fun onAdStateChanged(isAdPlaying: Boolean, featureEnabled: Boolean)
    fun restoreImmediately()
}

data class WindowScanState(
    val isYouTubePresent: Boolean,
    val isYouTubeActiveWindow: Boolean,
    val activeWindowBounds: NodeBounds?,
    val isTargetOccluded: Boolean,
    val scanResult: AdScanResult
)

/**
 * Pure state-machine orchestrating click/gesture retries, gesture safety checks,
 * audio-mute cleanup polling, and accurate skip completion counting.
 */
class SkipOrchestrator(
    private val clock: () -> Long,
    private val audioController: AdAudioController,
    private val performAccessibilityClick: (nodeId: Int) -> Boolean,
    private val canDispatchGestureNow: (bounds: NodeBounds) -> Boolean,
    private val dispatchTapGesture: (bounds: NodeBounds, onResult: (completed: Boolean) -> Unit) -> Boolean,
    private val onSkipConfirmed: () -> Unit,
    private val schedulePoll: (delayMs: Long) -> Unit,
    private val cancelPoll: () -> Unit
) {

    private data class PendingSkipAttempt(
        val startedAtMs: Long,
        var nextActionAllowedAtMs: Long,
        var attempts: Int,
        var triedGesture: Boolean,
        var gestureInFlight: Boolean,
        var gestureCancelled: Boolean
    )

    private var pendingAttempt: PendingSkipAttempt? = null

    fun onScan(
        state: WindowScanState,
        autoSkipEnabled: Boolean,
        muteDuringAdsEnabled: Boolean
    ) {
        if (!autoSkipEnabled || !state.isYouTubePresent) {
            resetAndRestore()
            return
        }

        val now = clock()
        val scanResult = state.scanResult
        val target = scanResult.skipTarget

        audioController.onAdStateChanged(
            isAdPlaying = scanResult.isAdPlaying,
            featureEnabled = muteDuringAdsEnabled
        )

        // Transition away from a targeted skip button confirms the skip completed.
        val currentAttempt = pendingAttempt
        if (currentAttempt != null && target == null) {
            if (!currentAttempt.gestureCancelled) {
                onSkipConfirmed()
            }
            pendingAttempt = null
        }

        if (target != null) {
            handleTargetPresent(state, target, now)
            return
        }

        // No skip target currently visible: keep polling while ad/countdown is active or audio is muted.
        if (scanResult.isCountdownActive || scanResult.isAdPlaying || audioController.isMuted) {
            schedulePoll(COUNTDOWN_POLL_INTERVAL_MS)
        } else {
            cancelPoll()
        }
    }

    fun resetAndRestore() {
        pendingAttempt = null
        cancelPoll()
        audioController.restoreImmediately()
    }

    private fun handleTargetPresent(
        state: WindowScanState,
        target: SkipTarget,
        now: Long
    ) {
        val attempt = pendingAttempt
        if (attempt == null) {
            startNewSkipAttempt(state, target, now)
            return
        }

        // Wait for any in-flight gesture callback to settle before retrying.
        if (attempt.gestureInFlight) {
            schedulePoll(VERIFY_AFTER_GESTURE_DELAY_MS)
            return
        }

        val retryWindowExpired = now - attempt.startedAtMs >= MAX_RETRY_WINDOW_MS
        if (attempt.attempts >= MAX_ATTEMPTS_PER_TARGET || retryWindowExpired) {
            // Stop hammering a stuck control, but keep lightweight poll if muted or ad still active.
            if (audioController.isMuted || state.scanResult.isAdPlaying) {
                schedulePoll(COUNTDOWN_POLL_INTERVAL_MS)
            } else {
                cancelPoll()
            }
            return
        }

        val remainingCooldownMs = attempt.nextActionAllowedAtMs - now
        if (remainingCooldownMs > 0L) {
            schedulePoll(remainingCooldownMs + COOLDOWN_BUFFER_MS)
            return
        }

        // Previous ACTION_CLICK was ignored or previous gesture was cancelled: retry within budget.
        val shouldTryGesture = !attempt.triedGesture || attempt.gestureCancelled
        if (shouldTryGesture && isSafeForGesture(state, target.bounds)) {
            if (launchGesture(target.bounds, attempt, now)) {
                return
            }
        }

        // Fallback to accessibility click retry if gesture is disallowed (e.g. non-active split-screen).
        val clickableId = target.clickableNodeId
        if (clickableId != null && performAccessibilityClick(clickableId)) {
            attempt.attempts += 1
            attempt.gestureCancelled = false
            attempt.nextActionAllowedAtMs = now + CLICK_COOLDOWN_MS
            schedulePoll(CLICK_COOLDOWN_MS + COOLDOWN_BUFFER_MS)
            return
        }

        if (audioController.isMuted || state.scanResult.isAdPlaying) {
            schedulePoll(COUNTDOWN_POLL_INTERVAL_MS)
        } else {
            cancelPoll()
        }
    }

    private fun startNewSkipAttempt(
        state: WindowScanState,
        target: SkipTarget,
        now: Long
    ) {
        val clickableId = target.clickableNodeId
        if (clickableId != null && performAccessibilityClick(clickableId)) {
            pendingAttempt = PendingSkipAttempt(
                startedAtMs = now,
                nextActionAllowedAtMs = now + CLICK_COOLDOWN_MS,
                attempts = 1,
                triedGesture = false,
                gestureInFlight = false,
                gestureCancelled = false
            )
            // Schedule verification strictly after cooldown so gesture retry can run if YouTube ignored ACTION_CLICK.
            schedulePoll(CLICK_COOLDOWN_MS + COOLDOWN_BUFFER_MS)
            return
        }

        if (isSafeForGesture(state, target.bounds)) {
            val attempt = PendingSkipAttempt(
                startedAtMs = now,
                nextActionAllowedAtMs = now + CLICK_COOLDOWN_MS,
                attempts = 0,
                triedGesture = false,
                gestureInFlight = false,
                gestureCancelled = false
            )
            pendingAttempt = attempt
            if (launchGesture(target.bounds, attempt, now)) {
                return
            }
            pendingAttempt = null
        }

        if (audioController.isMuted || state.scanResult.isAdPlaying) {
            schedulePoll(COUNTDOWN_POLL_INTERVAL_MS)
        } else {
            cancelPoll()
        }
    }

    private fun launchGesture(
        bounds: NodeBounds,
        attempt: PendingSkipAttempt,
        now: Long
    ): Boolean {
        if (!canDispatchGestureNow(bounds)) {
            return false
        }

        attempt.attempts += 1
        attempt.triedGesture = true
        attempt.gestureInFlight = true
        attempt.gestureCancelled = false
        attempt.nextActionAllowedAtMs = now + CLICK_COOLDOWN_MS

        val dispatched = dispatchTapGesture(bounds) { completed ->
            if (pendingAttempt === attempt) {
                attempt.gestureInFlight = false
                if (!completed) {
                    attempt.gestureCancelled = true
                    val delay = (attempt.nextActionAllowedAtMs - clock()).coerceAtLeast(RETRY_AFTER_CANCEL_DELAY_MS)
                    schedulePoll(delay)
                } else {
                    schedulePoll(VERIFY_AFTER_GESTURE_DELAY_MS)
                }
            }
        }

        if (!dispatched) {
            attempt.gestureInFlight = false
            attempt.gestureCancelled = true
            return false
        }

        // Always keep a follow-up scan scheduled (verifies completion & ensures mute cleanup if user leaves YouTube).
        schedulePoll(VERIFY_AFTER_GESTURE_DELAY_MS)
        return true
    }

    internal fun isSafeForGesture(state: WindowScanState, targetBounds: NodeBounds): Boolean {
        if (!state.isYouTubeActiveWindow) return false
        if (state.isTargetOccluded) return false
        if (!targetBounds.isNonEmpty) return false
        val windowBounds = state.activeWindowBounds ?: return false
        return windowBounds.contains(targetBounds.centerX, targetBounds.centerY) &&
            windowBounds.containsBounds(targetBounds)
    }

    companion object {
        const val CLICK_COOLDOWN_MS = 650L
        const val COOLDOWN_BUFFER_MS = 50L
        const val COUNTDOWN_POLL_INTERVAL_MS = 350L
        const val VERIFY_AFTER_GESTURE_DELAY_MS = 400L
        const val RETRY_AFTER_CANCEL_DELAY_MS = 250L
        const val MAX_ATTEMPTS_PER_TARGET = 3
        const val MAX_RETRY_WINDOW_MS = 4_000L
    }
}
