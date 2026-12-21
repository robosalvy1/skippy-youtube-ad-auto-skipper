package com.skippy.adskipper.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.SparseArray
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.skippy.adskipper.data.SkippyPreferences
import com.skippy.adskipper.engine.NodeBounds
import com.skippy.adskipper.engine.NodeSnapshot
import com.skippy.adskipper.engine.SkipButtonMatcher
import com.skippy.adskipper.engine.SkipTarget

class YouTubeAdSkipAccessibilityService : AccessibilityService() {

    private lateinit var preferences: SkippyPreferences
    private lateinit var adMuteController: AdMuteController
    private val mainHandler = Handler(Looper.getMainLooper())

    private var lastClickActionMs = 0L
    private var lastCountedSkipMs = 0L
    private var lastScanMs = 0L
    private var countdownPollDeadlineMs = 0L
    private var isCountdownPollScheduled = false

    private val countdownPollRunnable = Runnable {
        isCountdownPollScheduled = false
        val now = SystemClock.elapsedRealtime()
        if (now > countdownPollDeadlineMs) return@Runnable
        if (!preferences.isAutoSkipEnabled) {
            adMuteController.restoreImmediately()
            return@Runnable
        }
        scanActiveWindow(allowGestureRetry = true)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        preferences = SkippyPreferences(this)
        adMuteController = AdMuteController(this)
        isRunning = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()
        if (pkg != YOUTUBE_PACKAGE) {
            stopCountdownPolling()
            adMuteController.restoreImmediately()
            return
        }

        if (!preferences.isAutoSkipEnabled) {
            stopCountdownPolling()
            adMuteController.restoreImmediately()
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastScanMs < MIN_SCAN_INTERVAL_MS) {
            return
        }
        lastScanMs = now

        scanActiveWindow(allowGestureRetry = false)
    }

    override fun onInterrupt() {
        stopCountdownPolling()
        if (::adMuteController.isInitialized) {
            adMuteController.restoreImmediately()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isRunning = false
        stopCountdownPolling()
        if (::adMuteController.isInitialized) {
            adMuteController.restoreImmediately()
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isRunning = false
        stopCountdownPolling()
        if (::adMuteController.isInitialized) {
            adMuteController.restoreImmediately()
        }
        super.onDestroy()
    }

    private fun scanActiveWindow(allowGestureRetry: Boolean) {
        val root = findYouTubeRootNode()
        if (root == null) {
            stopCountdownPolling()
            adMuteController.restoreImmediately()
            return
        }

        val nodeRegistry = SparseArray<AccessibilityNodeInfo>()
        try {
            var nextId = 1
            val snapshot = buildSnapshot(root, nodeRegistry) { nextId++ }
            val result = SkipButtonMatcher.analyze(snapshot)

            adMuteController.onAdStateChanged(
                isAdPlaying = result.isAdPlaying,
                featureEnabled = preferences.isMuteDuringAdsEnabled
            )

            val target = result.skipTarget
            if (target != null) {
                attemptSkip(target, nodeRegistry, preferGesture = allowGestureRetry)
                return
            }

            if (result.isCountdownActive || result.isAdPlaying) {
                scheduleCountdownPoll()
            } else {
                stopCountdownPolling()
            }
        } finally {
            recycleNodes(nodeRegistry, root)
        }
    }

    private fun attemptSkip(
        target: SkipTarget,
        nodeRegistry: SparseArray<AccessibilityNodeInfo>,
        preferGesture: Boolean
    ) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastClickActionMs < CLICK_COOLDOWN_MS) {
            return
        }
        lastClickActionMs = now

        var clicked = false
        if (!preferGesture) {
            val clickableId = target.clickableNodeId
            if (clickableId != null) {
                val node = nodeRegistry.get(clickableId)
                if (node != null) {
                    clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
            }
        }

        if (!clicked) {
            clicked = dispatchTapGesture(target.bounds)
        } else {
            // Schedule a quick verification poll in case YouTube's Litho layer swallowed ACTION_CLICK.
            scheduleCountdownPoll(durationMs = VERIFY_AFTER_CLICK_WINDOW_MS)
        }

        if (clicked && now - lastCountedSkipMs >= STAT_DEDUPE_WINDOW_MS) {
            lastCountedSkipMs = now
            preferences.recordAdSkipped()
        }
    }

    private fun dispatchTapGesture(bounds: NodeBounds): Boolean {
        if (!bounds.isNonEmpty) return false
        val x = bounds.centerX.coerceAtLeast(1f)
        val y = bounds.centerY.coerceAtLeast(1f)

        val tapPath = Path().apply {
            moveTo(x, y)
        }
        val stroke = GestureDescription.StrokeDescription(tapPath, 0L, TAP_DURATION_MS)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()

        return dispatchGesture(gesture, null, null)
    }

    private fun scheduleCountdownPoll(durationMs: Long = COUNTDOWN_POLL_MAX_DURATION_MS) {
        val now = SystemClock.elapsedRealtime()
        countdownPollDeadlineMs = maxOf(countdownPollDeadlineMs, now + durationMs)
        if (!isCountdownPollScheduled) {
            isCountdownPollScheduled = true
            mainHandler.postDelayed(countdownPollRunnable, COUNTDOWN_POLL_INTERVAL_MS)
        }
    }

    private fun stopCountdownPolling() {
        countdownPollDeadlineMs = 0L
        if (isCountdownPollScheduled) {
            mainHandler.removeCallbacks(countdownPollRunnable)
            isCountdownPollScheduled = false
        }
    }

    private fun buildSnapshot(
        node: AccessibilityNodeInfo,
        registry: SparseArray<AccessibilityNodeInfo>,
        depth: Int = 0,
        idProvider: () -> Int
    ): NodeSnapshot {
        val id = idProvider()
        registry.put(id, node)

        val rect = Rect()
        node.getBoundsInScreen(rect)

        val children = if (depth < MAX_TREE_DEPTH) {
            val count = node.childCount
            if (count > 0) {
                val list = ArrayList<NodeSnapshot>(count)
                for (i in 0 until count) {
                    val child = node.getChild(i) ?: continue
                    list.add(buildSnapshot(child, registry, depth + 1, idProvider))
                }
                list
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }

        return NodeSnapshot(
            id = id,
            viewIdResourceName = node.viewIdResourceName,
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            className = node.className?.toString(),
            isClickable = node.isClickable,
            isEnabled = node.isEnabled,
            isVisibleToUser = node.isVisibleToUser,
            bounds = NodeBounds(rect.left, rect.top, rect.right, rect.bottom),
            children = children
        )
    }

    @Suppress("DEPRECATION")
    private fun findYouTubeRootNode(): AccessibilityNodeInfo? {
        val activeRoot = rootInActiveWindow
        if (activeRoot != null) {
            if (activeRoot.packageName?.toString() == YOUTUBE_PACKAGE) {
                return activeRoot
            }
            runCatching { activeRoot.recycle() }
        }

        val interactiveWindows = windows ?: return null
        for (window in interactiveWindows) {
            val windowRoot = window.root ?: continue
            if (windowRoot.packageName?.toString() == YOUTUBE_PACKAGE) {
                return windowRoot
            }
            runCatching { windowRoot.recycle() }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun recycleNodes(
        registry: SparseArray<AccessibilityNodeInfo>,
        root: AccessibilityNodeInfo
    ) {
        for (i in 0 until registry.size()) {
            val node = registry.valueAt(i)
            if (node !== root) {
                runCatching { node.recycle() }
            }
        }
        registry.clear()
        runCatching { root.recycle() }
    }

    companion object {
        const val YOUTUBE_PACKAGE = "com.google.android.youtube"

        @Volatile
        var isRunning: Boolean = false
            private set

        private const val MIN_SCAN_INTERVAL_MS = 120L
        private const val CLICK_COOLDOWN_MS = 650L
        private const val STAT_DEDUPE_WINDOW_MS = 2500L
        private const val COUNTDOWN_POLL_INTERVAL_MS = 350L
        private const val COUNTDOWN_POLL_MAX_DURATION_MS = 12_000L
        private const val VERIFY_AFTER_CLICK_WINDOW_MS = 1_200L
        private const val TAP_DURATION_MS = 45L
        private const val MAX_TREE_DEPTH = 32
    }
}
