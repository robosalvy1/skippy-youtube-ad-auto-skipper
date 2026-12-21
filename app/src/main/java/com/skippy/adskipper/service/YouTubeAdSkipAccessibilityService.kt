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
import android.view.accessibility.AccessibilityWindowInfo
import com.skippy.adskipper.data.SkippyPreferences
import com.skippy.adskipper.engine.NodeBounds
import com.skippy.adskipper.engine.NodeSnapshot
import com.skippy.adskipper.engine.SkipButtonMatcher
import com.skippy.adskipper.engine.SkipOrchestrator
import com.skippy.adskipper.engine.WindowScanState

class YouTubeAdSkipAccessibilityService : AccessibilityService() {

    private lateinit var preferences: SkippyPreferences
    private lateinit var adMuteController: AdMuteController
    private lateinit var orchestrator: SkipOrchestrator

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentNodeRegistry: SparseArray<AccessibilityNodeInfo>? = null
    private var lastEventScanMs = 0L

    private val pollRunnable = Runnable {
        scanWindows()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        preferences = SkippyPreferences(this)
        adMuteController = AdMuteController(this)
        orchestrator = SkipOrchestrator(
            clock = { SystemClock.elapsedRealtime() },
            audioController = adMuteController,
            performAccessibilityClick = { nodeId ->
                val node = currentNodeRegistry?.get(nodeId)
                node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            },
            canDispatchGestureNow = { expectedWindowId, bounds ->
                revalidateActiveYouTubeWindowForGesture(expectedWindowId, bounds)
            },
            dispatchTapGesture = { bounds, onResult ->
                dispatchTapGesture(bounds, onResult)
            },
            onSkipConfirmed = {
                preferences.recordAdSkipped()
            },
            schedulePoll = { delayMs ->
                mainHandler.removeCallbacks(pollRunnable)
                mainHandler.postDelayed(pollRunnable, delayMs.coerceAtLeast(MIN_POLL_DELAY_MS))
            },
            cancelPoll = {
                mainHandler.removeCallbacks(pollRunnable)
            }
        )
        isRunning = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !::orchestrator.isInitialized) return
        val pkg = event.packageName?.toString()
        if (pkg != YOUTUBE_PACKAGE) {
            orchestrator.resetAndRestore()
            return
        }

        if (!preferences.isAutoSkipEnabled) {
            orchestrator.resetAndRestore()
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastEventScanMs < MIN_EVENT_SCAN_INTERVAL_MS) {
            return
        }
        lastEventScanMs = now

        scanWindows()
    }

    override fun onInterrupt() {
        if (::orchestrator.isInitialized) {
            orchestrator.resetAndRestore()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isRunning = false
        if (::orchestrator.isInitialized) {
            orchestrator.resetAndRestore()
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isRunning = false
        if (::orchestrator.isInitialized) {
            orchestrator.resetAndRestore()
        }
        super.onDestroy()
    }

    private fun scanWindows() {
        if (!::orchestrator.isInitialized) return
        if (!preferences.isAutoSkipEnabled) {
            orchestrator.resetAndRestore()
            return
        }

        val context = acquireYouTubeWindowContext()
        if (context == null) {
            orchestrator.onScan(
                state = WindowScanState(
                    isYouTubePresent = false,
                    isYouTubeActiveWindow = false,
                    activeWindowId = null,
                    activeWindowBounds = null,
                    isTargetOccluded = false,
                    scanResult = SkipButtonMatcher.analyze(null)
                ),
                autoSkipEnabled = preferences.isAutoSkipEnabled,
                muteDuringAdsEnabled = preferences.isMuteDuringAdsEnabled
            )
            return
        }

        val nodeRegistry = SparseArray<AccessibilityNodeInfo>()
        currentNodeRegistry = nodeRegistry
        try {
            var nextId = 1
            val snapshot = buildSnapshot(context.rootNode, nodeRegistry) { nextId++ }
            val result = SkipButtonMatcher.analyze(snapshot)
            val targetBounds = result.skipTarget?.bounds
            val occluded = if (targetBounds != null && context.isActiveWindow && context.activeWindowId != null) {
                context.higherWindowBounds.any { overlay ->
                    overlay.contains(targetBounds.centerX, targetBounds.centerY)
                }
            } else {
                false
            }

            orchestrator.onScan(
                state = WindowScanState(
                    isYouTubePresent = true,
                    isYouTubeActiveWindow = context.isActiveWindow,
                    activeWindowId = context.activeWindowId,
                    activeWindowBounds = context.activeWindowBounds,
                    isTargetOccluded = occluded,
                    scanResult = result
                ),
                autoSkipEnabled = preferences.isAutoSkipEnabled,
                muteDuringAdsEnabled = preferences.isMuteDuringAdsEnabled
            )
        } finally {
            currentNodeRegistry = null
            recycleNodes(nodeRegistry, context.rootNode)
        }
    }

    private data class YouTubeWindowContext(
        val rootNode: AccessibilityNodeInfo,
        val isActiveWindow: Boolean,
        val activeWindowId: Int?,
        val activeWindowBounds: NodeBounds?,
        val higherWindowBounds: List<NodeBounds>
    )

    @Suppress("DEPRECATION")
    private fun acquireYouTubeWindowContext(): YouTubeWindowContext? {
        val activeRoot = rootInActiveWindow
        val interactiveWindows = windows.orEmpty()
        try {
            if (activeRoot != null && activeRoot.packageName?.toString() == YOUTUBE_PACKAGE) {
                val activeWindowId = activeRoot.windowId
                var activeLayer: Int? = null
                var activeBounds: NodeBounds? = null

                for (window in interactiveWindows) {
                    if (window.id == activeWindowId) {
                        activeLayer = window.layer
                        activeBounds = windowBoundsOf(window)
                        break
                    }
                }

                // Require a matching interactive-window entry so layer & occlusion checks are verifiable.
                val verifiedWindowId = if (activeLayer != null && activeBounds != null) activeWindowId else null
                val verifiedBounds = if (verifiedWindowId != null) activeBounds else null
                val higherBounds = mutableListOf<NodeBounds>()
                if (activeLayer != null) {
                    for (window in interactiveWindows) {
                        if (window.id != activeWindowId && window.layer > activeLayer) {
                            val b = windowBoundsOf(window)
                            if (b.isNonEmpty) higherBounds.add(b)
                        }
                    }
                }

                return YouTubeWindowContext(
                    rootNode = activeRoot,
                    isActiveWindow = true,
                    activeWindowId = verifiedWindowId,
                    activeWindowBounds = verifiedBounds,
                    higherWindowBounds = higherBounds
                )
            }

            if (activeRoot != null) {
                runCatching { activeRoot.recycle() }
            }

            // Non-active interactive YouTube window (e.g. split-screen/PiP): ACTION_CLICK only, never gesture or mute.
            for (window in interactiveWindows) {
                val windowRoot = window.root ?: continue
                if (windowRoot.packageName?.toString() == YOUTUBE_PACKAGE) {
                    return YouTubeWindowContext(
                        rootNode = windowRoot,
                        isActiveWindow = false,
                        activeWindowId = null,
                        activeWindowBounds = null,
                        higherWindowBounds = emptyList()
                    )
                }
                runCatching { windowRoot.recycle() }
            }
            return null
        } finally {
            for (window in interactiveWindows) {
                runCatching { window.recycle() }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun revalidateActiveYouTubeWindowForGesture(
        expectedWindowId: Int,
        targetBounds: NodeBounds
    ): Boolean {
        if (!targetBounds.isNonEmpty) return false
        val activeRoot = rootInActiveWindow ?: return false
        val interactiveWindows = windows.orEmpty()
        try {
            if (activeRoot.packageName?.toString() != YOUTUBE_PACKAGE) {
                return false
            }
            if (activeRoot.windowId != expectedWindowId) {
                return false
            }

            var activeLayer: Int? = null
            var activeBounds: NodeBounds? = null
            for (window in interactiveWindows) {
                if (window.id == expectedWindowId) {
                    activeLayer = window.layer
                    activeBounds = windowBoundsOf(window)
                    break
                }
            }

            // Reject gesture if active window is missing from interactive windows (layer/occlusion unverifiable).
            val verifiedLayer = activeLayer ?: return false
            val verifiedBounds = activeBounds ?: return false

            if (!verifiedBounds.contains(targetBounds.centerX, targetBounds.centerY) ||
                !verifiedBounds.containsBounds(targetBounds)
            ) {
                return false
            }

            for (window in interactiveWindows) {
                if (window.id != expectedWindowId && window.layer > verifiedLayer) {
                    if (windowBoundsOf(window).contains(targetBounds.centerX, targetBounds.centerY)) {
                        return false
                    }
                }
            }

            return true
        } finally {
            runCatching { activeRoot.recycle() }
            for (window in interactiveWindows) {
                runCatching { window.recycle() }
            }
        }
    }

    private fun windowBoundsOf(window: AccessibilityWindowInfo): NodeBounds {
        val rect = Rect()
        window.getBoundsInScreen(rect)
        return NodeBounds(rect.left, rect.top, rect.right, rect.bottom)
    }

    private fun dispatchTapGesture(
        bounds: NodeBounds,
        onResult: (completed: Boolean) -> Unit
    ): Boolean {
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

        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                onResult(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                onResult(false)
            }
        }

        return dispatchGesture(gesture, callback, mainHandler)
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

        private const val MIN_EVENT_SCAN_INTERVAL_MS = 120L
        private const val MIN_POLL_DELAY_MS = 50L
        private const val TAP_DURATION_MS = 45L
        private const val MAX_TREE_DEPTH = 32
    }
}
