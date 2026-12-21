package com.skippy.adskipper.engine

import java.util.Locale
import kotlin.math.abs

enum class MatchReason {
    RESOURCE_ID,
    EXPLICIT_SKIP_AD_LABEL,
    CONTEXTUAL_SKIP_LABEL
}

data class SkipTargetIdentity(
    val controlResourceId: String?,
    val controlBounds: NodeBounds
) {
    fun matchesSameControl(other: SkipTargetIdentity): Boolean {
        val idsCompatible = controlResourceId == null ||
            other.controlResourceId == null ||
            controlResourceId == other.controlResourceId ||
            areRelatedSkipControlIds(controlResourceId, other.controlResourceId)

        if (!idsCompatible) {
            return false
        }

        val boundsClose = abs(controlBounds.left - other.controlBounds.left) <= POSITION_JITTER_PX &&
            abs(controlBounds.top - other.controlBounds.top) <= POSITION_JITTER_PX &&
            abs(controlBounds.right - other.controlBounds.right) <= POSITION_JITTER_PX &&
            abs(controlBounds.bottom - other.controlBounds.bottom) <= POSITION_JITTER_PX
        if (boundsClose) return true

        // Handle wrapper-to-child transition where one control strictly contains the other.
        return controlBounds.containsBounds(other.controlBounds) ||
            other.controlBounds.containsBounds(controlBounds)
    }

    companion object {
        private const val POSITION_JITTER_PX = 24

        private val KNOWN_SKIP_CONTROL_IDS = setOf(
            "skip_ad_button",
            "skip_ad_button_container",
            "skip_ad_button_text",
            "modern_skip_ad_text",
            "skip_button"
        )

        private fun areRelatedSkipControlIds(first: String, second: String): Boolean {
            return first in KNOWN_SKIP_CONTROL_IDS && second in KNOWN_SKIP_CONTROL_IDS
        }
    }
}

data class SkipTarget(
    val nodeId: Int,
    val clickableNodeId: Int?,
    val bounds: NodeBounds,
    val matchedBy: MatchReason,
    val identity: SkipTargetIdentity
)

data class AdScanResult(
    val skipTarget: SkipTarget?,
    val isAdPlaying: Boolean,
    val isCountdownActive: Boolean
)

/**
 * Pure, framework-independent matcher that inspects a YouTube accessibility node tree
 * to locate a ready-to-click Skip button while avoiding false positives on dialogs,
 * countdown timers, and non-ad UI.
 */
object SkipButtonMatcher {

    // Unambiguously YouTube ad-skip resource IDs.
    private val EXPLICIT_SKIP_AD_RESOURCE_IDS = setOf(
        "skip_ad_button",
        "skip_ad_button_container",
        "skip_ad_button_text",
        "modern_skip_ad_text"
    )

    // Generic skip ID that requires player + ad context in the same subtree.
    private val GENERIC_SKIP_RESOURCE_IDS = setOf(
        "skip_button"
    )

    private val PLAYER_AD_RESOURCE_IDS = setOf(
        "ad_badge",
        "modern_ad_badge",
        "ad_progress_text",
        "ad_countdown",
        "ad_countdown_text",
        "ad_overlay",
        "ad_cta_button",
        "ad_cta_container",
        "player_learn_more_button",
        "visit_advertiser",
        "ad_info_button",
        "ad_advertiser_text",
        "ad_reengagement_view",
        "skip_ad_button",
        "skip_ad_button_container",
        "skip_ad_button_text",
        "modern_skip_ad_text"
    )

    private val COUNTDOWN_RESOURCE_IDS = setOf(
        "ad_countdown",
        "ad_countdown_text"
    )

    // Strictly video-player container IDs (excludes outer watch layouts that also wrap the feed).
    private val PLAYER_CONTAINER_IDS = setOf(
        "watch_player",
        "player_fragment_container",
        "player_view",
        "player_overlays",
        "youtube_controls_overlay",
        "watch_while_time_bar_view"
    )

    private val DIALOG_CONTAINER_IDS = setOf(
        "alertTitle",
        "buttonPanel",
        "customPanel",
        "design_bottom_sheet",
        "mealbar_dismiss_button",
        "dialog_container"
    )

    // Unambiguous multi-word skip-ad labels across major YouTube locales.
    private val EXPLICIT_SKIP_AD_LABELS = setOf(
        "skip ad",
        "skip ads",
        "omitir anuncio",
        "omitir anuncios",
        "saltar anuncio",
        "saltar anuncios",
        "ignorer l'annonce",
        "ignorer les annonces",
        "ignorer l’annonce",
        "anzeige überspringen",
        "werbung überspringen",
        "salta annuncio",
        "salta annunci",
        "pular anúncio",
        "pular anúncios",
        "広告をスキップ",
        "광고 건너뛰기",
        "跳过广告",
        "略過廣告",
        "пропустить рекламу",
        "تخطي الإعلان",
        "विज्ञापन छोड़ें"
    )

    // Single-word "Skip" labels (YouTube 2024+ UI) — require ad evidence in the same player subtree.
    private val SINGLE_WORD_SKIP_LABELS = setOf(
        "skip",
        "saltar",
        "omitir",
        "ignorer",
        "überspringen",
        "salta",
        "pular",
        "スキップ",
        "건너뛰기",
        "跳过",
        "略過",
        "пропустить",
        "تخطي",
        "छोड़ें"
    )

    private val AD_CONTEXT_PHRASES = listOf(
        "sponsored",
        "visit advertiser",
        "my ad center",
        "why this ad",
        "ad ·",
        "ad •",
        "ad 1 of",
        "ad 2 of",
        "video will play after ad",
        "your video will begin"
    )

    private val NON_READY_PHRASES = listOf(
        "video will play",
        "after ad",
        "after ads",
        "skip in",
        "can skip in",
        "you can skip",
        "up next",
        "sponsored",
        "seconds"
    )

    private val COUNTDOWN_WRAPPER_PHRASES = listOf(
        "skip in",
        "can skip in",
        "you can skip",
        "video will play",
        "your video will begin",
        "after ad",
        "after ads"
    )

    private val DIGIT_REGEX = Regex("\\d")
    private val PURE_COUNTDOWN_REGEX = Regex("^(\\d{1,2}s?|\\d:\\d{2})$")

    fun analyze(root: NodeSnapshot?): AdScanResult {
        if (root == null) {
            return AdScanResult(
                skipTarget = null,
                isAdPlaying = false,
                isCountdownActive = false
            )
        }

        val context = TreeContext()
        collectContext(
            node = root,
            playerSubtreeRootId = null,
            inDialog = false,
            inRejectedSkipControl = false,
            ancestors = ArrayList(),
            context = context
        )

        val isAdPlaying = context.hasExplicitPlayerAdId ||
            context.playerSubtreesWithAdEvidence.isNotEmpty() ||
            context.hasCountdownText

        val isCountdownActive = context.hasCountdownId || context.hasCountdownText

        // Priority 1: Unambiguous YouTube skip-ad resource IDs (outside dialogs, ready)
        val explicitIdTarget = context.explicitResourceIdCandidates.firstOrNull()
        if (explicitIdTarget != null) {
            return AdScanResult(
                skipTarget = explicitIdTarget,
                isAdPlaying = true,
                isCountdownActive = isCountdownActive
            )
        }

        // Priority 2: Generic skip_button ID only inside a player subtree with ad evidence
        val genericIdTarget = context.genericResourceIdCandidates.firstOrNull { candidate ->
            !candidate.inDialog &&
                candidate.playerSubtreeRootId != null &&
                candidate.playerSubtreeRootId in context.playerSubtreesWithAdEvidence
        }
        if (genericIdTarget != null) {
            return AdScanResult(
                skipTarget = genericIdTarget.target,
                isAdPlaying = true,
                isCountdownActive = isCountdownActive
            )
        }

        // Priority 3: Explicit "Skip ad" / "Skip ads" text or contentDescription (outside dialogs, ready)
        val explicitLabelTarget = context.explicitLabelCandidates.firstOrNull()
        if (explicitLabelTarget != null) {
            return AdScanResult(
                skipTarget = explicitLabelTarget,
                isAdPlaying = true,
                isCountdownActive = isCountdownActive
            )
        }

        // Priority 4: Single-word "Skip" strictly inside a visible player subtree that has ad evidence
        val contextualTarget = context.singleWordCandidates.firstOrNull { candidate ->
            !candidate.inDialog &&
                candidate.playerSubtreeRootId != null &&
                candidate.playerSubtreeRootId in context.playerSubtreesWithAdEvidence
        }
        if (contextualTarget != null) {
            return AdScanResult(
                skipTarget = contextualTarget.target,
                isAdPlaying = true,
                isCountdownActive = isCountdownActive
            )
        }

        return AdScanResult(
            skipTarget = null,
            isAdPlaying = isAdPlaying,
            isCountdownActive = isCountdownActive
        )
    }

    private class ScopedCandidate(
        val target: SkipTarget,
        val playerSubtreeRootId: Int?,
        val inDialog: Boolean
    )

    private class TreeContext {
        var hasExplicitPlayerAdId = false
        var hasCountdownId = false
        var hasCountdownText = false
        val playerSubtreesWithAdEvidence = mutableSetOf<Int>()
        val explicitResourceIdCandidates = mutableListOf<SkipTarget>()
        val genericResourceIdCandidates = mutableListOf<ScopedCandidate>()
        val explicitLabelCandidates = mutableListOf<SkipTarget>()
        val singleWordCandidates = mutableListOf<ScopedCandidate>()
    }

    private fun collectContext(
        node: NodeSnapshot,
        playerSubtreeRootId: Int?,
        inDialog: Boolean,
        inRejectedSkipControl: Boolean,
        ancestors: MutableList<NodeSnapshot>,
        context: TreeContext
    ) {
        val shortId = node.shortResourceId()
        val isPlayerContainer = shortId != null && shortId in PLAYER_CONTAINER_IDS
        val currentPlayerRootId = playerSubtreeRootId
            ?: if (isPlayerContainer && node.isVisibleToUser) {
                node.id
            } else {
                null
            }
        val nowInDialog = inDialog ||
            (shortId != null && shortId in DIALOG_CONTAINER_IDS) ||
            (node.className?.contains("Dialog", ignoreCase = true) == true)

        if (shortId != null && node.isVisibleToUser) {
            if (shortId in PLAYER_AD_RESOURCE_IDS) {
                context.hasExplicitPlayerAdId = true
                if (currentPlayerRootId != null) {
                    context.playerSubtreesWithAdEvidence.add(currentPlayerRootId)
                }
            }
            if (shortId in COUNTDOWN_RESOURCE_IDS) {
                context.hasCountdownId = true
                if (currentPlayerRootId != null) {
                    context.playerSubtreesWithAdEvidence.add(currentPlayerRootId)
                }
            }
        }

        val normalizedText = normalizeLabel(node.text)
        val normalizedDesc = normalizeLabel(node.contentDescription)

        if (node.isVisibleToUser && !nowInDialog) {
            val hasAdPhrase = matchesAdContextPhrase(normalizedText) || matchesAdContextPhrase(normalizedDesc)
            if (hasAdPhrase && currentPlayerRootId != null) {
                context.playerSubtreesWithAdEvidence.add(currentPlayerRootId)
            }
            if (isCountdownPhrase(normalizedText) || isCountdownPhrase(normalizedDesc)) {
                context.hasCountdownText = true
                if (currentPlayerRootId != null) {
                    context.playerSubtreesWithAdEvidence.add(currentPlayerRootId)
                }
            }
        }

        // Any non-player-container wrapper bearing a countdown ID or countdown label rejects its descendants
        // without treating generic numeric labels or invisible nodes as global ad playback evidence.
        var nextInRejectedSkipControl = inRejectedSkipControl
        if (!nowInDialog && !isPlayerContainer) {
            val isCountdownWrapper = (shortId != null && shortId in COUNTDOWN_RESOURCE_IDS) ||
                isCountdownWrapperLabel(normalizedText) ||
                isCountdownWrapperLabel(normalizedDesc)
            if (isCountdownWrapper) {
                nextInRejectedSkipControl = true
            }
        }

        // Evaluate readiness uniformly BEFORE any candidate matching path, and propagate rejection to descendants.
        val isExplicitSkipId = shortId != null && shortId in EXPLICIT_SKIP_AD_RESOURCE_IDS
        val isGenericSkipId = shortId != null && shortId in GENERIC_SKIP_RESOURCE_IDS
        val isExplicitSkipLabel = (normalizedText in EXPLICIT_SKIP_AD_LABELS) ||
            (normalizedDesc in EXPLICIT_SKIP_AD_LABELS)
        val isSingleWordSkipLabel = (normalizedText in SINGLE_WORD_SKIP_LABELS) ||
            (normalizedDesc in SINGLE_WORD_SKIP_LABELS)

        val isPotentialCandidate = isExplicitSkipId || isGenericSkipId || isExplicitSkipLabel || isSingleWordSkipLabel
        if (isPotentialCandidate && !nowInDialog && !nextInRejectedSkipControl) {
            val subtreeLabels = collectSubtreeLabels(node)
            val looksNotReady = isCountdownOrNotReady(normalizedText) ||
                isCountdownOrNotReady(normalizedDesc) ||
                subtreeLabels.any { isCountdownOrNotReady(it) }

            if (looksNotReady) {
                nextInRejectedSkipControl = true
                val hasVisibleAdCountdown = node.isVisibleToUser && (
                    isExplicitSkipId ||
                        isCountdownPhrase(normalizedText) ||
                        isCountdownPhrase(normalizedDesc) ||
                        collectSubtreeLabels(node, visibleOnly = true).any { isCountdownPhrase(it) }
                    )
                if (hasVisibleAdCountdown) {
                    context.hasCountdownText = true
                    if (currentPlayerRootId != null) {
                        context.playerSubtreesWithAdEvidence.add(currentPlayerRootId)
                    }
                }
            } else if (node.isVisibleToUser && node.isEnabled && node.bounds.isNonEmpty) {
                val clickableNode = findClickableNode(node, ancestors)
                val clickableId = clickableNode?.id
                val identityNode = clickableNode ?: node
                val identity = SkipTargetIdentity(
                    controlResourceId = identityNode.shortResourceId(),
                    controlBounds = identityNode.bounds
                )

                when {
                    isExplicitSkipId -> {
                        context.explicitResourceIdCandidates.add(
                            SkipTarget(
                                nodeId = node.id,
                                clickableNodeId = clickableId,
                                bounds = node.bounds,
                                matchedBy = MatchReason.RESOURCE_ID,
                                identity = identity
                            )
                        )
                    }

                    isGenericSkipId -> {
                        context.genericResourceIdCandidates.add(
                            ScopedCandidate(
                                target = SkipTarget(
                                    nodeId = node.id,
                                    clickableNodeId = clickableId,
                                    bounds = node.bounds,
                                    matchedBy = MatchReason.RESOURCE_ID,
                                    identity = identity
                                ),
                                playerSubtreeRootId = currentPlayerRootId,
                                inDialog = nowInDialog
                            )
                        )
                    }

                    isExplicitSkipLabel -> {
                        context.explicitLabelCandidates.add(
                            SkipTarget(
                                nodeId = node.id,
                                clickableNodeId = clickableId,
                                bounds = node.bounds,
                                matchedBy = MatchReason.EXPLICIT_SKIP_AD_LABEL,
                                identity = identity
                            )
                        )
                    }

                    isSingleWordSkipLabel -> {
                        context.singleWordCandidates.add(
                            ScopedCandidate(
                                target = SkipTarget(
                                    nodeId = node.id,
                                    clickableNodeId = clickableId,
                                    bounds = node.bounds,
                                    matchedBy = MatchReason.CONTEXTUAL_SKIP_LABEL,
                                    identity = identity
                                ),
                                playerSubtreeRootId = currentPlayerRootId,
                                inDialog = nowInDialog
                            )
                        )
                    }
                }
            }
        }

        ancestors.add(node)
        for (child in node.children) {
            collectContext(
                node = child,
                playerSubtreeRootId = currentPlayerRootId,
                inDialog = nowInDialog,
                inRejectedSkipControl = nextInRejectedSkipControl,
                ancestors = ancestors,
                context = context
            )
        }
        ancestors.removeAt(ancestors.lastIndex)
    }

    private fun findClickableNode(
        node: NodeSnapshot,
        ancestors: List<NodeSnapshot>
    ): NodeSnapshot? {
        if (node.isClickable && node.isEnabled) return node
        // Walk up at most 3 ancestors (e.g. TextView -> LinearLayout -> FrameLayout button)
        val minIndex = (ancestors.size - 3).coerceAtLeast(0)
        for (i in ancestors.lastIndex downTo minIndex) {
            val ancestor = ancestors[i]
            if (ancestor.isClickable && ancestor.isEnabled) {
                return ancestor
            }
        }
        return null
    }

    private fun collectSubtreeLabels(
        node: NodeSnapshot,
        visibleOnly: Boolean = false
    ): List<String> {
        val result = mutableListOf<String>()
        fun walk(current: NodeSnapshot) {
            if (!visibleOnly || current.isVisibleToUser) {
                val t = normalizeLabel(current.text)
                if (t.isNotEmpty()) result.add(t)
                val d = normalizeLabel(current.contentDescription)
                if (d.isNotEmpty()) result.add(d)
            }
            for (child in current.children) {
                walk(child)
            }
        }
        walk(node)
        return result
    }

    private fun matchesAdContextPhrase(label: String): Boolean {
        if (label.isEmpty()) return false
        return AD_CONTEXT_PHRASES.any { phrase -> label.contains(phrase) }
    }

    private fun isCountdownPhrase(label: String): Boolean {
        if (label.isEmpty()) return false
        return label.contains("skip in") ||
            label.contains("can skip in") ||
            label.contains("video will play after ad") ||
            label.contains("your video will begin")
    }

    private fun isCountdownWrapperLabel(normalizedLabel: String): Boolean {
        if (normalizedLabel.isEmpty()) return false
        if (PURE_COUNTDOWN_REGEX.matches(normalizedLabel)) return true
        return COUNTDOWN_WRAPPER_PHRASES.any { phrase -> normalizedLabel.contains(phrase) }
    }

    internal fun isCountdownOrNotReady(normalizedLabel: String): Boolean {
        if (normalizedLabel.isEmpty()) return false
        if (DIGIT_REGEX.containsMatchIn(normalizedLabel)) return true
        return NON_READY_PHRASES.any { phrase -> normalizedLabel.contains(phrase) }
    }

    internal fun normalizeLabel(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .trim()
            .replace(Regex("\\s+"), " ")
            .lowercase(Locale.ROOT)
    }
}
