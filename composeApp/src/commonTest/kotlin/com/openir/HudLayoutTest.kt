package com.openir

import com.openir.core.HudLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HudLayoutTest {
    // (viewport height after insets/padding, top inset, bottom inset) as used by Hud.kt in landscape: 64 top, 72 bottom.
    private fun landscapeCard(viewportDp: Float) = HudLayout.cardHeightDp(viewportDp, 64f, 72f)

    @Test fun compactLandscapePhonesKeepBothPillsInsideTheCard() {
        for (h in listOf(300f, 280f, 260f, 240f)) { // ~360dp tall phones minus system bars / HUD padding, down to very short windows
            val card = landscapeCard(h)
            assertTrue(HudLayout.pillsFit(card), "pills must fit in $card dp (viewport $h)")
            // Max pill + gap + gradient + gap + Min pill + paddings never exceed the card.
            assertTrue(HudLayout.FIXED_DP + HudLayout.gradientDp(card) <= card + 1e-3f)
        }
    }

    @Test fun gradientTakesTheRemainingSpaceAndNeverGoesNegative() {
        assertEquals(HudLayout.MAX_CARD_DP, landscapeCard(2000f))                       // capped on tall windows
        assertEquals(HudLayout.MAX_CARD_DP - HudLayout.FIXED_DP, HudLayout.gradientDp(HudLayout.MAX_CARD_DP))
        assertEquals(0f, HudLayout.gradientDp(50f))                                      // tiny card: pills win, gradient collapses
        assertEquals(0f, landscapeCard(100f))                                            // no negative heights
    }

    @Test fun compactLandscapeKeepsAtLeastTheCompactGradient() {
        assertTrue(HudLayout.gradientDp(landscapeCard(300f)) >= HudLayout.MIN_GRADIENT_DP)
    }

    @Test fun bottomBarLabelSizeShrinksInsteadOfTruncating() {
        assertEquals(13f, HudLayout.bottomBarFontSp(800f, 10))
        assertEquals(12f, HudLayout.bottomBarFontSp(650f, 10))
        assertEquals(11f, HudLayout.bottomBarFontSp(580f, 10))
        assertEquals(10f, HudLayout.bottomBarFontSp(480f, 10))
        // A 9.5sp-ish glyph budget: "Lock Span" (9 chars, ~0.55em each) fits one button at the chosen size on standard phone widths.
        for (w in listOf(640f, 700f, 780f, 850f)) {
            val per = w / 10f - 4f
            assertTrue(9 * 0.55f * HudLayout.bottomBarFontSp(w, 10) <= per + 4f, "label too wide at $w dp")
        }
    }
}
