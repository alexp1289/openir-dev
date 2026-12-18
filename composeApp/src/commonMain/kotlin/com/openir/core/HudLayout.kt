package com.openir.core

import kotlin.math.max
import kotlin.math.min

/** Pure (dp) layout rules for the edge HUD, kept free of Compose so they can be unit-tested for clipping. */
object HudLayout {
    /**
     * Splits the bottom-bar items into rows of at most [perRow] slots. An item for which [startsPair] is true is joined with the
     * next one (two slots wide in total), and a joined pair is never split across two rows.
     */
    fun <T> chunkKeepingPairs(items: List<T>, perRow: Int, startsPair: (T) -> Boolean): List<List<T>> {
        val rows = mutableListOf<List<T>>()
        var cur = mutableListOf<T>()
        var i = 0
        while (i < items.size) {
            val width = if (startsPair(items[i]) && i + 1 < items.size) 2 else 1
            if (cur.isNotEmpty() && cur.size + width > perRow) { rows += cur; cur = mutableListOf() }
            repeat(width) { cur += items[i + it] }
            i += width
        }
        if (cur.isNotEmpty()) rows += cur
        return rows
    }

    /** Height of each colour-bar endpoint pill (Max / Min). */
    const val ENDPOINT_PILL_DP = 36f
    /** Padding inside the scale card (top and bottom) and gap between pills and gradient. */
    const val CARD_PAD_DP = 8f
    const val GAP_DP = 8f
    /** Compact lower bound for the gradient strip; it only shrinks below this when the screen is shorter still. */
    const val MIN_GRADIENT_DP = 48f
    const val MAX_CARD_DP = 360f

    /** Everything in the scale card except the gradient: two pills, two gaps, top + bottom padding. */
    const val FIXED_DP = 2 * ENDPOINT_PILL_DP + 2 * GAP_DP + 2 * CARD_PAD_DP

    /** Card height: all vertical room between the top HUD controls and the bottom bar, capped at [MAX_CARD_DP]. */
    fun cardHeightDp(viewportDp: Float, topInsetDp: Float, bottomInsetDp: Float): Float =
        max(0f, min(MAX_CARD_DP, viewportDp - topInsetDp - bottomInsetDp))

    /** Height the gradient strip receives (it takes whatever the pills leave, never negative). */
    fun gradientDp(cardDp: Float): Float = max(0f, cardDp - FIXED_DP)

    /** True when both endpoint pills fit completely inside a card of [cardDp]. */
    fun pillsFit(cardDp: Float): Boolean = cardDp >= FIXED_DP

    /** Bottom action bar label size so [items] single-line labels fit [widthDp] (no truncation, no scrolling). */
    fun bottomBarFontSp(widthDp: Float, items: Int): Float {
        val per = widthDp / max(1, items)
        return when { per >= 72f -> 13f; per >= 64f -> 12f; per >= 56f -> 11f; else -> 10f }
    }
}
