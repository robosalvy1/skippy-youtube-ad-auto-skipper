package com.skippy.adskipper.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipButtonMatcherTest {

    private val defaultBounds = NodeBounds(760, 480, 1040, 560)

    private fun node(
        id: Int,
        viewId: String? = null,
        text: String? = null,
        contentDescription: String? = null,
        className: String? = "android.view.View",
        isClickable: Boolean = false,
        isEnabled: Boolean = true,
        isVisibleToUser: Boolean = true,
        bounds: NodeBounds = defaultBounds,
        children: List<NodeSnapshot> = emptyList()
    ) = NodeSnapshot(
        id = id,
        viewIdResourceName = viewId,
        text = text,
        contentDescription = contentDescription,
        className = className,
        isClickable = isClickable,
        isEnabled = isEnabled,
        isVisibleToUser = isVisibleToUser,
        bounds = bounds,
        children = children
    )

    @Test
    fun matchesClassicSkipAdButtonByResourceId() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/skip_ad_button_container",
                    isClickable = true,
                    children = listOf(
                        node(
                            id = 3,
                            viewId = "com.google.android.youtube:id/skip_ad_button_text",
                            text = "Skip",
                            isClickable = false
                        )
                    )
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertTrue(result.isAdPlaying)
        assertFalse(result.isCountdownActive)
        assertNotNull(result.skipTarget)
        assertEquals(MatchReason.RESOURCE_ID, result.skipTarget?.matchedBy)
        assertEquals(2, result.skipTarget?.clickableNodeId)
    }

    @Test
    fun ignoresSkipButtonDuringCountdown() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/skip_ad_button_container",
                    isClickable = true,
                    children = listOf(
                        node(
                            id = 3,
                            viewId = "com.google.android.youtube:id/skip_ad_button_text",
                            text = "5",
                            isClickable = false
                        )
                    )
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNull(result.skipTarget)
        assertTrue(result.isAdPlaying)
        assertTrue(result.isCountdownActive)
    }

    @Test
    fun ignoresNonSkippableVideoWillPlayAfterAdMessage() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/skip_ad_button",
                    text = "Video will play after ad",
                    isClickable = false
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNull(result.skipTarget)
        assertTrue(result.isAdPlaying)
        assertTrue(result.isCountdownActive)
    }

    @Test
    fun matchesModernLithoSingleWordSkipWithSponsoredContext() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/player_fragment_container",
            children = listOf(
                node(
                    id = 2,
                    text = "Sponsored",
                    className = "android.widget.TextView"
                ),
                node(
                    id = 3,
                    className = "android.view.ViewGroup",
                    isClickable = true,
                    children = listOf(
                        node(
                            id = 4,
                            text = "Skip",
                            className = "android.widget.TextView",
                            isClickable = false
                        )
                    )
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertTrue(result.isAdPlaying)
        assertNotNull(result.skipTarget)
        assertEquals(MatchReason.CONTEXTUAL_SKIP_LABEL, result.skipTarget?.matchedBy)
        assertEquals(4, result.skipTarget?.nodeId)
        assertEquals(3, result.skipTarget?.clickableNodeId)
    }

    @Test
    fun matchesExplicitSkipAdsWithoutResourceId() {
        val root = node(
            id = 1,
            children = listOf(
                node(
                    id = 2,
                    contentDescription = "Skip Ads",
                    isClickable = true
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNotNull(result.skipTarget)
        assertEquals(MatchReason.EXPLICIT_SKIP_AD_LABEL, result.skipTarget?.matchedBy)
        assertEquals(2, result.skipTarget?.clickableNodeId)
    }

    @Test
    fun matchesLocalizedSkipAdLabel() {
        val root = node(
            id = 1,
            children = listOf(
                node(
                    id = 2,
                    text = "Omitir anuncio",
                    isClickable = true
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNotNull(result.skipTarget)
        assertEquals(MatchReason.EXPLICIT_SKIP_AD_LABEL, result.skipTarget?.matchedBy)
    }

    @Test
    fun doesNotClickSkipButtonInsideUnrelatedDialog() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/dialog_container",
            className = "android.app.AlertDialog",
            children = listOf(
                node(
                    id = 2,
                    text = "Try YouTube Premium",
                    className = "android.widget.TextView"
                ),
                node(
                    id = 3,
                    text = "Skip",
                    isClickable = true
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNull(result.skipTarget)
        assertFalse(result.isAdPlaying)
    }

    @Test
    fun doesNotTreatHomeFeedSponsoredCardAsPlayingVideoAd() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/results",
            children = listOf(
                node(
                    id = 2,
                    text = "Sponsored",
                    className = "android.widget.TextView"
                ),
                node(
                    id = 3,
                    text = "Skip",
                    isClickable = true
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertFalse(result.isAdPlaying)
        assertNull(result.skipTarget)
    }

    @Test
    fun returnsNullClickableIdForNonClickableLithoSkipNodeForGestureFallback() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/modern_ad_badge",
                    text = "Sponsored"
                ),
                node(
                    id = 3,
                    text = "Skip",
                    isClickable = false,
                    bounds = NodeBounds(820, 500, 1020, 580)
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNotNull(result.skipTarget)
        assertNull(result.skipTarget?.clickableNodeId)
        assertEquals(920f, result.skipTarget?.bounds?.centerX)
        assertEquals(540f, result.skipTarget?.bounds?.centerY)
    }

    @Test
    fun ignoresInvisibleOrZeroSizeSkipNode() {
        val root = node(
            id = 1,
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/skip_ad_button",
                    text = "Skip",
                    isVisibleToUser = false,
                    isClickable = true
                ),
                node(
                    id = 3,
                    viewId = "com.google.android.youtube:id/skip_ad_button",
                    text = "Skip",
                    isVisibleToUser = true,
                    isClickable = true,
                    bounds = NodeBounds(0, 0, 0, 0)
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNull(result.skipTarget)
    }

    @Test
    fun ignoresDisabledSkipAdButton() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/skip_ad_button",
                    text = "Skip",
                    isClickable = true,
                    isEnabled = false
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNull(result.skipTarget)
        assertTrue(result.isAdPlaying)
    }

    @Test
    fun ignoresSkipInCountdownText() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/modern_skip_ad_text",
                    text = "Skip in 3",
                    isClickable = true
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNull(result.skipTarget)
        assertTrue(result.isAdPlaying)
        assertTrue(result.isCountdownActive)
    }

    @Test
    fun matchesLocalizedSingleWordSkipWhenAdContextIsPresent() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/player_overlays",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/ad_badge",
                    text = "Anuncio"
                ),
                node(
                    id = 3,
                    text = "  Saltar  ",
                    isClickable = true
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertTrue(result.isAdPlaying)
        assertNotNull(result.skipTarget)
        assertEquals(MatchReason.CONTEXTUAL_SKIP_LABEL, result.skipTarget?.matchedBy)
        assertEquals(3, result.skipTarget?.clickableNodeId)
    }

    @Test
    fun handlesNullRootSafely() {
        val result = SkipButtonMatcher.analyze(null)
        assertNull(result.skipTarget)
        assertFalse(result.isAdPlaying)
        assertFalse(result.isCountdownActive)
    }

    @Test
    fun rejectsConflictingCountdownTextAndSkipAdContentDescription() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/skip_ad_button",
                    text = "Skip in 3",
                    contentDescription = "Skip ad",
                    isClickable = true
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNull(result.skipTarget)
        assertTrue(result.isAdPlaying)
        assertTrue(result.isCountdownActive)
    }

    @Test
    fun rejectsUnrelatedSkipWhenSponsoredCardIsBesideMiniPlayer() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/root",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/watch_player",
                    children = listOf(
                        node(id = 3, text = "Now playing music video")
                    )
                ),
                node(
                    id = 4,
                    viewId = "com.google.android.youtube:id/feed_card",
                    children = listOf(
                        node(id = 5, text = "Sponsored"),
                        node(id = 6, text = "Skip", isClickable = true)
                    )
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNull(result.skipTarget)
        assertFalse(result.isAdPlaying)
    }

    @Test
    fun rejectsGenericSkipButtonOutsidePlayerAdSubtree() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/onboarding_container",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/skip_button",
                    text = "Skip",
                    isClickable = true
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNull(result.skipTarget)
        assertFalse(result.isAdPlaying)
    }

    @Test
    fun acceptsGenericSkipButtonInsidePlayerSubtreeWithAdEvidence() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    text = "Sponsored",
                    className = "android.widget.TextView"
                ),
                node(
                    id = 3,
                    viewId = "com.google.android.youtube:id/skip_button",
                    text = "Skip",
                    isClickable = true
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNotNull(result.skipTarget)
        assertTrue(result.isAdPlaying)
        assertEquals(3, result.skipTarget?.clickableNodeId)
    }

    @Test
    fun propagatesCountdownRejectionToSkipAdDescendants() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/skip_ad_button_container",
                    isClickable = true,
                    children = listOf(
                        node(id = 3, text = "5", isClickable = false),
                        node(id = 4, contentDescription = "Skip ad", isClickable = false)
                    )
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNull(result.skipTarget)
        assertTrue(result.isAdPlaying)
        assertTrue(result.isCountdownActive)
    }

    @Test
    fun propagatesCountdownRejectionFromUnknownIdClickableWrapperToSkipAdChild() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    viewId = null,
                    contentDescription = "Skip in 5",
                    isClickable = true,
                    children = listOf(
                        node(
                            id = 3,
                            text = "Skip ad",
                            isClickable = false
                        )
                    )
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertNull(result.skipTarget)
        assertTrue(result.isAdPlaying)
        assertTrue(result.isCountdownActive)
    }

    @Test
    fun derivesSameTargetIdentityAcrossWrapperToLabelTransition() {
        val wrapperBounds = NodeBounds(760, 480, 1040, 560)
        val labelBounds = NodeBounds(790, 495, 1010, 545)

        val scanWithWrapperId = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    viewId = "com.google.android.youtube:id/skip_ad_button_container",
                    isClickable = true,
                    bounds = wrapperBounds,
                    children = listOf(
                        node(id = 3, text = "Skip ad", isClickable = false, bounds = labelBounds)
                    )
                )
            )
        )

        val scanWithOnlyLabelMatch = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    viewId = null,
                    isClickable = true,
                    bounds = wrapperBounds,
                    children = listOf(
                        node(id = 3, text = "Skip ad", isClickable = false, bounds = labelBounds)
                    )
                )
            )
        )

        val first = SkipButtonMatcher.analyze(scanWithWrapperId).skipTarget
        val second = SkipButtonMatcher.analyze(scanWithOnlyLabelMatch).skipTarget
        assertNotNull(first)
        assertNotNull(second)
        assertEquals(MatchReason.RESOURCE_ID, first?.matchedBy)
        assertEquals(MatchReason.EXPLICIT_SKIP_AD_LABEL, second?.matchedBy)
        assertTrue(first!!.identity.matchesSameControl(second!!.identity))
    }

    @Test
    fun standaloneNumericLabelDoesNotTriggerAdPlayingOrAuthorizeGenericSkip() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(id = 2, text = "30", className = "android.widget.TextView"),
                node(id = 3, text = "0:30", className = "android.widget.TextView"),
                node(id = 4, text = "Skip", isClickable = true)
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertFalse(result.isAdPlaying)
        assertFalse(result.isCountdownActive)
        assertNull(result.skipTarget)
    }

    @Test
    fun invisibleCountdownNodeOutsidePlayerDoesNotTriggerAdPlaying() {
        val root = node(
            id = 1,
            children = listOf(
                node(
                    id = 2,
                    contentDescription = "Skip in 5",
                    isVisibleToUser = false
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertFalse(result.isAdPlaying)
        assertFalse(result.isCountdownActive)
        assertNull(result.skipTarget)
    }

    @Test
    fun recognizesContainedWrapperToNestedSkipChildWithDistinctNonNullIds() {
        val wrapperBounds = NodeBounds(760, 480, 1040, 560)
        val nestedBounds = NodeBounds(795, 495, 1005, 545)
        val distinctBounds = NodeBounds(680, 620, 940, 700)

        val wrapperId = SkipTargetIdentity("skip_ad_button_container", wrapperBounds)
        val nestedId = SkipTargetIdentity("modern_skip_ad_text", nestedBounds)
        val distinctId = SkipTargetIdentity("modern_skip_ad_text", distinctBounds)

        assertTrue(wrapperId.matchesSameControl(nestedId))
        assertTrue(nestedId.matchesSameControl(wrapperId))
        assertFalse(wrapperId.matchesSameControl(distinctId))

        // Two 100px-wide controls offset horizontally by 40px overlap centers but neither contains the other.
        val offsetLeft = SkipTargetIdentity("skip_ad_button", NodeBounds(800, 500, 900, 560))
        val offsetRight = SkipTargetIdentity("modern_skip_ad_text", NodeBounds(840, 500, 940, 560))
        assertFalse(offsetLeft.matchesSameControl(offsetRight))
        assertFalse(offsetRight.matchesSameControl(offsetLeft))
    }

    @Test
    fun hiddenCountdownInsideGenericSkipDoesNotAuthorizeSiblingSkipOrAdPlaying() {
        val root = node(
            id = 1,
            viewId = "com.google.android.youtube:id/watch_player",
            children = listOf(
                node(
                    id = 2,
                    text = "Skip",
                    isClickable = true,
                    children = listOf(
                        node(
                            id = 3,
                            text = "Skip in 5",
                            isVisibleToUser = false
                        )
                    )
                ),
                node(
                    id = 4,
                    text = "Skip",
                    isClickable = true
                )
            )
        )

        val result = SkipButtonMatcher.analyze(root)
        assertFalse(result.isAdPlaying)
        assertFalse(result.isCountdownActive)
        assertNull(result.skipTarget)
    }
}
