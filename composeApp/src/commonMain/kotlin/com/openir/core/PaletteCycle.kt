package com.openir.core

/**
 * Favourite palettes: the subset the palette-cycle hotkey (`P`) and the colour-bar tap cycle through. The full list stays one menu tap away, so a
 * growing palette list never makes cycling tedious. Stored as a comma-separated list of enum names; unknown names (for example from
 * a newer profile) are ignored.
 */
object PaletteCycle {
    /** The original nine palettes: the default favourites, so cycling behaves exactly as it did before the list grew. */
    val DEFAULT_FAVORITES: List<Palette> = listOf(
        Palette.IRONBOW, Palette.WHITE_HOT, Palette.BLACK_HOT, Palette.LAVA, Palette.RAINBOW,
        Palette.INFERNO, Palette.VIRIDIS, Palette.ARCTIC, Palette.GRAYSCALE,
    )

    /** Parses a stored list. Null / blank / nothing recognised -> [DEFAULT_FAVORITES]. Result is de-duplicated, in enum order. */
    fun parse(csv: String?): List<Palette> {
        if (csv.isNullOrBlank()) return DEFAULT_FAVORITES
        val names = csv.split(',').map { it.trim() }.toSet()
        val found = Palette.entries.filter { it.name in names }
        return found.ifEmpty { DEFAULT_FAVORITES }
    }

    fun encode(favorites: List<Palette>): String = favorites.sortedBy { it.ordinal }.joinToString(",") { it.name }

    /** Adds or removes [p]. The last favourite can never be removed, so cycling always has somewhere to go. */
    fun toggle(favorites: List<Palette>, p: Palette): List<Palette> {
        val set = favorites.toMutableSet()
        if (p in set) { if (set.size > 1) set.remove(p) } else set.add(p)
        return set.sortedBy { it.ordinal }
    }

    /**
     * The palette the palette-cycle hotkey (`P`) selects after [current]: the next favourite in enum order, wrapping around. If [current] is not a favourite
     * (picked from the full menu), this is the next favourite after it. An empty list falls back to [DEFAULT_FAVORITES].
     */
    fun next(current: Palette, favorites: List<Palette>): Palette {
        val f = favorites.ifEmpty { DEFAULT_FAVORITES }.sortedBy { it.ordinal }
        return f.firstOrNull { it.ordinal > current.ordinal } ?: f.first()
    }
}
