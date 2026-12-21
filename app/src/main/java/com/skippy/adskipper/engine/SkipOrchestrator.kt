package com.skippy.adskipper.engine

interface AdAudioController {
    val isMuted: Boolean
    fun onAdStateChanged(isAdPlaying: Boolean, featureEnabled: Boolean)
    fun restoreImmediately()
}

data class WindowScanState(
    val isYouTubePresent: Boolean,
    val isYouTubeActiveWindow: Boolean,
    val activeWindowId: Int?,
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
    private val canDispatchGestureNow: (expectedWindowId: Int, bounds: NodeBounds) -> Boolean,
    private val dispatchTapGesture: (bounds: NodeBounds, onResult: (completed: Boolean) -> Unit) -> Boolean,
    private val onSkipConfirmed: () -> Unit,
    private val schedulePoll: (delayMs: Long) -> Unit,
    private val cancelPoll: () -> Unit
) {

    private data class PendingSkipAttempt(
        val identity: SkipTargetIdentity,
        val startedAtMs: Long,
        var nextActionAllowedAtMs: Long,
        var attempts: Int,
        var triedGesture: Boolean,
        var gestureInFlight: Boolean,
        var gestureCancelled: Boolean,
        var targetDisappearedWhileInFlight: Boolean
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

        // Never mute or hold media muted when another app owns the active window.
        if (state.isYouTubeActiveWindow) {
            audioController.onAdStateChanged(
                isAdPlaying = scanResult.isAdPlaying,
                featureEnabled = muteDuringAdsEnabled
            )
        } else {
            audioController.restoreImmediately()
        }

        // Handle completion/replacement of any prior pending attempt.
        val currentAttempt = pendingAttempt
        if (currentAttempt != null) {
            if (target == null) {
                if (currentAttempt.gestureInFlight) {
                    // Defer confirmation until the gesture callback reports completed vs cancelled.
                    currentAttempt.targetDisappearedWhileInFlight = true
                } else {
                    if (!currentAttempt.gestureCancelled) {
                        onSkipConfirmed()
                    }
                    pendingAttempt = null
                }
            } else if (!currentAttempt.identity.matchesSameControl(target.identity)) {
                if (currentAttempt.gestureInFlight) {
                    currentAttempt.targetDisappearedWhileInFlight = true
                    schedulePoll(VERIFY_AFTER_GESTURE_DELAY_MS)
                    return
                }
                if (!currentAttempt.gestureCancelled) {
                    onSkipConfirmed()
                }
                pendingAttempt = null
            }
        }

        if (target != null) {
            handleTargetPresent(state, target, now)
            return
        }

        // No skip target currently visible: keep polling while ad/countdown is active, gesture is in flight, or audio is muted.
        val hasInFlightGesture = pendingAttempt?.gestureInFlight == true
        if (hasInFlightGesture || scanResult.isCountdownActive || scanResult.isAdPlaying || audioController.isMuted) {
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
        val windowId = state.activeWindowId
        if (shouldTryGesture && windowId != null && isSafeForGesture(state, target.bounds)) {
            if (launchGesture(windowId, target.bounds, attempt, now)) {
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
                identity = target.identity,
                startedAtMs = now,
                nextActionAllowedAtMs = now + CLICK_COOLDOWN_MS,
                attempts = 1,
                triedGesture = false,
                gestureInFlight = false,
                gestureCancelled = false,
                targetDisappearedWhileInFlight = false
            )
            // Schedule verification strictly after cooldown so gesture retry can run if YouTube ignored ACTION_CLICK.
            schedulePoll(CLICK_COOLDOWN_MS + COOLDOWN_BUFFER_MS)
            return
        }

        val windowId = state.activeWindowId
        if (windowId != null && isSafeForGesture(state, target.bounds)) {
            val attempt = PendingSkipAttempt(
                identity = target.identity,
                startedAtMs = now,
                nextActionAllowedAtMs = now + CLICK_COOLDOWN_MS,
                attempts = 0,
                triedGesture = false,
                gestureInFlight = false,
                gestureCancelled = false,
                targetDisappearedWhileInFlight = false
            )
            pendingAttempt = attempt
            if (launchGesture(windowId, target.bounds, attempt, now)) {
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
        expectedWindowId: Int,
        bounds: NodeBounds,
        attempt: PendingSkipAttempt,
        now: Long
    ): Boolean {
        if (!canDispatchGestureNow(expectedWindowId, bounds)) {
            return false
        }

        attempt.attempts += 1
        attempt.triedGesture = true
        attempt.gestureInFlight = true
        attempt.gestureCancelled = false
        attempt.targetDisappearedWhileInFlight = false
        attempt.nextActionAllowedAtMs = now + CLICK_COOLDOWN_MS

        val dispatched = dispatchTapGesture(bounds) { completed ->
            if (pendingAttempt === attempt) {
                attempt.gestureInFlight = false
                if (!completed) {
                    attempt.gestureCancelled = true
                    if (attempt.targetDisappearedWhileInFlight) {
                        // Target disappeared on its own while gesture was cancelled: do not count.
                        pendingAttempt = null
                    } else {
                        val delay = (attempt.nextActionAllowedAtMs - clock()).coerceAtLeast(RETRY_AFTER_CANCEL_DELAY_MS)
                        schedulePoll(delay)
                    }
                } else {
                    if (attempt.targetDisappearedWhileInFlight) {
                        pendingAttempt = null
                        onSkipConfirmed()
                    }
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
        if (state.activeWindowId == null) return false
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
