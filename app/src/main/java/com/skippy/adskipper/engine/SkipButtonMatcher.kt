package com.skippy.adskipper.engine

import java.util.Locale

enum class MatchReason {
    RESOURCE_ID,
    EXPLICIT_SKIP_AD_LABEL,
    CONTEXTUAL_SKIP_LABEL
}

data class SkipTarget(
    val nodeId: Int,
    val clickableNodeId: Int?,
    val bounds: NodeBounds,
    val matchedBy: MatchReason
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

    private val SKIP_RESOURCE_IDS = setOf(
        "skip_ad_button",
        "skip_ad_button_container",
        "skip_ad_button_text",
        "modern_skip_ad_text",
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

    private val PLAYER_CONTAINER_IDS = setOf(
        "watch_player",
        "player_fragment_container",
        "player_view",
        "player_overlays",
        "youtube_controls_overlay",
        "watch_while_time_bar_view",
        "next_gen_watch_layout"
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

    // Single-word "Skip" labels (YouTube 2024+ UI) — require ad or player context.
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

    private val DIGIT_REGEX = Regex("\\d")

    fun analyze(root: NodeSnapshot?): AdScanResult {
        if (root == null) {
            return AdScanResult(
                skipTarget = null,
                isAdPlaying = false,
                isCountdownActive = false
            )
        }

        val context = TreeContext()
        collectContext(root, inPlayer = false, inDialog = false, ancestors = ArrayList(), context = context)

        val isAdPlaying = context.hasPlayerAdId ||
            (context.hasPlayerContainer && context.hasAdTextSignal) ||
            context.hasCountdownText

        val isCountdownActive = context.hasCountdownId || context.hasCountdownText

        // Priority 1: Known YouTube skip button resource IDs
        val idTarget = context.resourceIdCandidates.firstOrNull()
        if (idTarget != null) {
            return AdScanResult(
                skipTarget = idTarget,
                isAdPlaying = true,
                isCountdownActive = isCountdownActive
            )
        }

        // Priority 2: Explicit "Skip ad" / "Skip ads" text or contentDescription
        val explicitTarget = context.explicitLabelCandidates.firstOrNull()
        if (explicitTarget != null) {
            return AdScanResult(
                skipTarget = explicitTarget,
                isAdPlaying = true,
                isCountdownActive = isCountdownActive
            )
        }

        // Priority 3: Single-word "Skip" when ad or player context confirms we're in an ad
        if (isAdPlaying) {
            val contextualTarget = context.singleWordCandidates.firstOrNull { !it.inDialog }
            if (contextualTarget != null) {
                return AdScanResult(
                    skipTarget = contextualTarget.target,
                    isAdPlaying = true,
                    isCountdownActive = isCountdownActive
                )
            }
        }

        return AdScanResult(
            skipTarget = null,
            isAdPlaying = isAdPlaying,
            isCountdownActive = isCountdownActive
        )
    }

    private class ContextualCandidate(
        val target: SkipTarget,
        val inDialog: Boolean
    )

    private class TreeContext {
        var hasPlayerAdId = false
        var hasPlayerContainer = false
        var hasAdTextSignal = false
        var hasCountdownId = false
        var hasCountdownText = false
        val resourceIdCandidates = mutableListOf<SkipTarget>()
        val explicitLabelCandidates = mutableListOf<SkipTarget>()
        val singleWordCandidates = mutableListOf<ContextualCandidate>()
    }

    private fun collectContext(
        node: NodeSnapshot,
        inPlayer: Boolean,
        inDialog: Boolean,
        ancestors: MutableList<NodeSnapshot>,
        context: TreeContext
    ) {
        val shortId = node.shortResourceId()
        val nowInPlayer = inPlayer || (shortId != null && shortId in PLAYER_CONTAINER_IDS)
        val nowInDialog = inDialog ||
            (shortId != null && shortId in DIALOG_CONTAINER_IDS) ||
            (node.className?.contains("Dialog", ignoreCase = true) == true)

        if (shortId != null) {
            if (shortId in PLAYER_AD_RESOURCE_IDS && node.isVisibleToUser) {
                context.hasPlayerAdId = true
            }
            if (shortId in COUNTDOWN_RESOURCE_IDS && node.isVisibleToUser) {
                context.hasCountdownId = true
            }
            if (shortId in PLAYER_CONTAINER_IDS) {
                context.hasPlayerContainer = true
            }
        }

        val normalizedText = normalizeLabel(node.text)
        val normalizedDesc = normalizeLabel(node.contentDescription)

        if (node.isVisibleToUser) {
            if (matchesAdContextPhrase(normalizedText) || matchesAdContextPhrase(normalizedDesc)) {
                context.hasAdTextSignal = true
            }
            if (isCountdownPhrase(normalizedText) || isCountdownPhrase(normalizedDesc)) {
                context.hasCountdownText = true
            }
        }

        // Check Priority 1: Resource ID match
        if (shortId != null && shortId in SKIP_RESOURCE_IDS) {
            val combinedLabels = collectSubtreeLabels(node)
            val looksLikeCountdown = combinedLabels.any { isCountdownOrNotReady(it) }
            if (looksLikeCountdown) {
                context.hasCountdownText = true
            } else if (node.isVisibleToUser && node.isEnabled && node.bounds.isNonEmpty) {
                val clickableId = findClickableNodeId(node, ancestors)
                context.resourceIdCandidates.add(
                    SkipTarget(
                        nodeId = node.id,
                        clickableNodeId = clickableId,
                        bounds = node.bounds,
                        matchedBy = MatchReason.RESOURCE_ID
                    )
                )
            }
        }

        // Check Priority 2 & 3: Text / ContentDescription match
        if (node.isVisibleToUser && node.isEnabled && node.bounds.isNonEmpty) {
            val isExplicitSkip =
                (normalizedText in EXPLICIT_SKIP_AD_LABELS) ||
                    (normalizedDesc in EXPLICIT_SKIP_AD_LABELS)

            if (isExplicitSkip && !nowInDialog) {
                context.explicitLabelCandidates.add(
                    SkipTarget(
                        nodeId = node.id,
                        clickableNodeId = findClickableNodeId(node, ancestors),
                        bounds = node.bounds,
                        matchedBy = MatchReason.EXPLICIT_SKIP_AD_LABEL
                    )
                )
            } else {
                val isSingleWordSkip =
                    (normalizedText in SINGLE_WORD_SKIP_LABELS) ||
                        (normalizedDesc in SINGLE_WORD_SKIP_LABELS)

                if (isSingleWordSkip) {
                    context.singleWordCandidates.add(
                        ContextualCandidate(
                            target = SkipTarget(
                                nodeId = node.id,
                                clickableNodeId = findClickableNodeId(node, ancestors),
                                bounds = node.bounds,
                                matchedBy = MatchReason.CONTEXTUAL_SKIP_LABEL
                            ),
                            inDialog = nowInDialog
                        )
                    )
                }
            }
        }

        ancestors.add(node)
        for (child in node.children) {
            collectContext(child, nowInPlayer, nowInDialog, ancestors, context)
        }
        ancestors.removeAt(ancestors.lastIndex)
    }

    private fun findClickableNodeId(
        node: NodeSnapshot,
        ancestors: List<NodeSnapshot>
    ): Int? {
        if (node.isClickable && node.isEnabled) return node.id
        // Walk up at most 3 ancestors (e.g. TextView -> LinearLayout -> FrameLayout button)
        val minIndex = (ancestors.size - 3).coerceAtLeast(0)
        for (i in ancestors.lastIndex downTo minIndex) {
            val ancestor = ancestors[i]
            if (ancestor.isClickable && ancestor.isEnabled) {
                return ancestor.id
            }
        }
        return null
    }

    private fun collectSubtreeLabels(node: NodeSnapshot): List<String> {
        val result = mutableListOf<String>()
        fun walk(current: NodeSnapshot) {
            val t = normalizeLabel(current.text)
            if (t.isNotEmpty()) result.add(t)
            val d = normalizeLabel(current.contentDescription)
            if (d.isNotEmpty()) result.add(d)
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
