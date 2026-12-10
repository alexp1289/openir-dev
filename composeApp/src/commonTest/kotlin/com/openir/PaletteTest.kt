package com.openir

import com.openir.core.BakedPalettes
import com.openir.core.Palette
import com.openir.core.PaletteCycle
import com.openir.core.PaletteGroup
import com.openir.core.decodeBakedTable
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PaletteTest {
    private fun r(c: Int) = (c shr 16) and 0xFF
    private fun g(c: Int) = (c shr 8) and 0xFF
    private fun b(c: Int) = c and 0xFF
    private fun lin(v: Int): Double { val c = v / 255.0; return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4) }
    /** Relative luminance (Rec. 709 weights on linearised sRGB), 0..1. */
    private fun luminance(c: Int) = 0.2126 * lin(r(c)) + 0.7152 * lin(g(c)) + 0.0722 * lin(b(c))
    private fun lum(p: Palette) = p.table(false).map(::luminance)

    // ---- persistence contract ------------------------------------------------------------------------------------

    /** Palettes are persisted by enum name: the original nine must never be renamed or reordered. */
    @Test fun originalNinePalettesKeepNamesAndOrder() {
        assertEquals(
            listOf("IRONBOW", "WHITE_HOT", "BLACK_HOT", "LAVA", "RAINBOW", "INFERNO", "VIRIDIS", "ARCTIC", "GRAYSCALE"),
            Palette.entries.take(9).map { it.name },
        )
        assertEquals(setOf("MAGMA", "PLASMA", "CIVIDIS", "TURBO"), Palette.entries.drop(9).map { it.name }.toSet())
    }

    @Test fun unknownOrMissingNameFallsBackToIronbow() {
        assertEquals(Palette.IRONBOW, Palette.fromName(null))
        assertEquals(Palette.IRONBOW, Palette.fromName("SOME_FUTURE_PALETTE"))
        assertEquals(Palette.TURBO, Palette.fromName("TURBO"))
    }

    // ---- every table, normal and inverted ------------------------------------------------------------------------

    @Test fun everyTableHas256OpaqueEntries() {
        for (p in Palette.entries) for (inv in listOf(false, true)) {
            val t = p.table(inv)
            assertEquals(256, t.size, "${p.name} inverted=$inv")
            assertTrue(t.all { (it ushr 24) == 0xFF }, "${p.name} inverted=$inv has a non-opaque entry")
        }
    }

    @Test fun invertedTableIsExactReverse() {
        for (p in Palette.entries) assertEquals(p.table(false).reversed(), p.table(true).toList(), p.name)
    }

    @Test fun colorAtUsesTableEndsAndClamps() {
        for (p in Palette.entries) for (inv in listOf(false, true)) {
            val t = p.table(inv)
            assertEquals(t[0], p.colorAt(0.0, inv)); assertEquals(t[255], p.colorAt(1.0, inv))
            assertEquals(t[0], p.colorAt(-3.0, inv)); assertEquals(t[255], p.colorAt(9.0, inv))
        }
    }

    @Test fun tablesAreNotDegenerate() {
        for (p in Palette.entries) {
            val t = p.table(false)
            assertTrue(t.toSet().size >= 128, "${p.name} has only ${t.toSet().size} distinct colours")
            assertTrue(t.first() != t.last(), "${p.name} start equals end")
        }
    }

    @Test fun tableIsCachedNotRebuiltPerCall() {
        for (p in Palette.entries) { assertTrue(p.table(false) === p.table(false)); assertTrue(p.table(true) === p.table(true)) }
    }

    // ---- baked table decoding ------------------------------------------------------------------------------------

    @Test fun decoderRejectsWrongLengthAndBadDigits() {
        assertFailsWith<IllegalArgumentException> { decodeBakedTable(BakedPalettes.MAGMA.dropLast(6), false) }
        assertFailsWith<IllegalArgumentException> { decodeBakedTable(BakedPalettes.MAGMA + "000000", false) }
        assertFailsWith<IllegalArgumentException> { decodeBakedTable("G".repeat(256 * 6), false) }
    }

    @Test fun decoderReadsRrggbbAndInverts() {
        val ramp = (0 until 256).joinToString("") { "%02X%02X%02X".format(it, 255 - it, 7) }
        val t = decodeBakedTable(ramp, false)
        assertEquals(0xFF000000.toInt() or (3 shl 16) or (252 shl 8) or 7, t[3])
        assertEquals(t.reversed(), decodeBakedTable(ramp, true).toList())
    }

    @Test fun bakedPalettesUseBakedTablesExactly() {
        assertEquals(decodeBakedTable(BakedPalettes.MAGMA, false).toList(), Palette.MAGMA.table(false).toList())
        assertEquals(decodeBakedTable(BakedPalettes.PLASMA, false).toList(), Palette.PLASMA.table(false).toList())
        assertEquals(decodeBakedTable(BakedPalettes.CIVIDIS, false).toList(), Palette.CIVIDIS.table(false).toList())
        assertEquals(decodeBakedTable(BakedPalettes.TURBO, false).toList(), Palette.TURBO.table(false).toList())
    }

    /** Anchor values (first / middle / last entry) taken from the generator output: they catch accidental edits of a table. */
    @Test fun bakedTablesMatchAnchorValues() {
        fun rgb(p: Palette, i: Int) = p.table(false)[i] and 0xFFFFFF
        assertEquals(listOf(0x000004, 0xB73779, 0xFCFDBF), listOf(0, 128, 255).map { rgb(Palette.MAGMA, it) })
        assertEquals(listOf(0x0D0887, 0xCC4778, 0xF0F921), listOf(0, 128, 255).map { rgb(Palette.PLASMA, it) })
        assertEquals(listOf(0x00224E, 0x7D7C78, 0xFEE838), listOf(0, 128, 255).map { rgb(Palette.CIVIDIS, it) })
        assertEquals(listOf(0x30123B, 0xA4FC3C, 0x7A0403), listOf(0, 128, 255).map { rgb(Palette.TURBO, it) })
    }

    // ---- perceptual properties -----------------------------------------------------------------------------------

    /** Largest single-step luminance drop allowed (0.1 % of full scale) to absorb 8-bit rounding. */
    private val eps = 0.001

    @Test fun perceptualMapsHaveRisingLuminance() {
        // Turbo is deliberately NOT here: it is a rainbow-style map (dark purple -> green -> dark red), so its luminance is not monotonic.
        for (p in listOf(Palette.VIRIDIS, Palette.INFERNO, Palette.MAGMA, Palette.PLASMA, Palette.CIVIDIS)) {
            val y = lum(p)
            for (i in 0 until 255) assertTrue(y[i + 1] - y[i] >= -eps, "${p.name} luminance drops at index $i (${y[i]} -> ${y[i + 1]})")
            assertTrue(y[255] - y[0] > 0.5, "${p.name} should span a wide luminance range")
        }
    }

    @Test fun monochromeMapsAreMonotonic() {
        for (p in listOf(Palette.WHITE_HOT, Palette.GRAYSCALE)) { val y = lum(p); for (i in 0 until 255) assertTrue(y[i + 1] - y[i] >= -eps, p.name) }
        val y = lum(Palette.BLACK_HOT); for (i in 0 until 255) assertTrue(y[i + 1] - y[i] <= eps, "BLACK_HOT")
    }

    @Test fun turboIsExemptFromMonotonicLuminanceButIsStillTurbo() {
        val y = lum(Palette.TURBO)
        assertTrue((0 until 255).any { y[it + 1] < y[it] - 0.005 }, "Turbo's luminance is expected to rise and fall")
        val t = Palette.TURBO.table(false)
        assertTrue(b(t[0]) > r(t[0]) && b(t[0]) > g(t[0]), "Turbo starts blue-purple")
        assertTrue(r(t[255]) > g(t[255]) && r(t[255]) > b(t[255]), "Turbo ends dark red")
    }

    /** Cividis is built to be readable with red-green colour-vision deficiency: it stays on the blue-to-yellow axis. */
    @Test fun cividisStaysOnTheBlueYellowAxis() {
        val t = Palette.CIVIDIS.table(false)
        assertTrue(t.all { kotlin.math.abs(r(it) - g(it)) <= 60 }, "red and green stay close together")
        assertTrue(b(t[0]) > r(t[0]) + 40, "cold end is blue")
        assertTrue(r(t[255]) > b(t[255]) + 100, "hot end is yellow")
        val v = Palette.VIRIDIS.table(false) // Viridis uses a strong green channel; this guards against swapping Cividis for it
        assertTrue(v.any { kotlin.math.abs(r(it) - g(it)) > 100 })
    }

    // ---- grouping and menu order ---------------------------------------------------------------------------------

    @Test fun everyPaletteIsInExactlyOneGroupAndShownOnce() {
        assertEquals(Palette.entries.size, Palette.displayOrder.size)
        assertEquals(Palette.entries.toSet(), Palette.displayOrder.toSet())
        assertEquals(Palette.entries.size, PaletteGroup.entries.sumOf { Palette.inGroup(it).size })
        assertEquals(
            listOf(Palette.IRONBOW, Palette.WHITE_HOT, Palette.BLACK_HOT, Palette.LAVA, Palette.RAINBOW, Palette.ARCTIC, Palette.GRAYSCALE),
            Palette.inGroup(PaletteGroup.THERMAL),
        )
        assertEquals(
            listOf(Palette.INFERNO, Palette.VIRIDIS, Palette.MAGMA, Palette.PLASMA, Palette.CIVIDIS, Palette.TURBO),
            Palette.inGroup(PaletteGroup.SCIENTIFIC),
        )
    }

    // ---- favourites / P-hotkey cycling ---------------------------------------------------------------------------

    @Test fun defaultFavouritesAreTheOriginalNineSoCyclingIsUnchanged() {
        assertEquals(Palette.entries.take(9), PaletteCycle.DEFAULT_FAVORITES)
        assertEquals(Palette.entries.take(9), PaletteCycle.parse(null))
        // Same walk the old `entries[(ordinal + 1) % size]` made over the original nine, and the new palettes are skipped.
        var p = Palette.IRONBOW; val walk = mutableListOf<Palette>()
        repeat(10) { p = PaletteCycle.next(p, PaletteCycle.DEFAULT_FAVORITES); walk += p }
        assertEquals(Palette.entries.take(9).drop(1) + listOf(Palette.IRONBOW, Palette.WHITE_HOT), walk)
    }

    @Test fun cycleSkipsNonFavouritesAndWraps() {
        val favs = listOf(Palette.IRONBOW, Palette.TURBO)
        assertEquals(Palette.TURBO, PaletteCycle.next(Palette.IRONBOW, favs))
        assertEquals(Palette.IRONBOW, PaletteCycle.next(Palette.TURBO, favs))
        assertEquals(Palette.TURBO, PaletteCycle.next(Palette.MAGMA, favs)) // current is not a favourite: next favourite after it
        assertEquals(Palette.IRONBOW, PaletteCycle.next(Palette.TURBO, listOf(Palette.TURBO, Palette.IRONBOW)))
        assertEquals(Palette.WHITE_HOT, PaletteCycle.next(Palette.IRONBOW, emptyList())) // empty falls back to the defaults
    }

    @Test fun favouritesRoundTripAndIgnoreUnknownNames() {
        val favs = listOf(Palette.TURBO, Palette.IRONBOW, Palette.MAGMA)
        assertEquals("IRONBOW,MAGMA,TURBO", PaletteCycle.encode(favs))
        assertEquals(listOf(Palette.IRONBOW, Palette.MAGMA, Palette.TURBO), PaletteCycle.parse(PaletteCycle.encode(favs)))
        assertEquals(listOf(Palette.LAVA), PaletteCycle.parse("NOT_A_PALETTE, LAVA ,LAVA"))
        assertEquals(PaletteCycle.DEFAULT_FAVORITES, PaletteCycle.parse("NOT_A_PALETTE"))
        assertEquals(PaletteCycle.DEFAULT_FAVORITES, PaletteCycle.parse("  "))
    }

    @Test fun toggleAddsRemovesAndKeepsAtLeastOne() {
        val added = PaletteCycle.toggle(listOf(Palette.IRONBOW), Palette.MAGMA)
        assertEquals(listOf(Palette.IRONBOW, Palette.MAGMA), added)
        assertEquals(listOf(Palette.IRONBOW), PaletteCycle.toggle(added, Palette.MAGMA))
        assertEquals(listOf(Palette.IRONBOW), PaletteCycle.toggle(listOf(Palette.IRONBOW), Palette.IRONBOW)) // last favourite stays
    }

    @Test fun favouritesReportCountsWithoutEchoingText() {
        assertFalse(PaletteCycle.report(null).hadFallback); assertFalse(PaletteCycle.report("  ").hadFallback) // nothing stored: nothing to report
        assertFalse(PaletteCycle.report("IRONBOW,TURBO").hadFallback)
        val partial = PaletteCycle.report("IRONBOW,FUTURE_ONE,TURBO,,")
        assertEquals(3, partial.stored); assertEquals(2, partial.kept); assertEquals(1, partial.dropped); assertTrue(partial.hadFallback); assertFalse(partial.usedDefaults)
        val none = PaletteCycle.report("NOPE,ALSO_NOPE")
        assertTrue(none.usedDefaults && none.hadFallback); assertEquals(PaletteCycle.DEFAULT_FAVORITES.size, none.kept)
        assertEquals(PaletteCycle.parse("IRONBOW,FUTURE_ONE,TURBO").size, PaletteCycle.report("IRONBOW,FUTURE_ONE,TURBO").kept) // report agrees with parse
    }

    @Test fun settingsNotesNameTheFallbackButNeverTheStoredText() {
        val store = com.russhwolf.settings.MapSettings()
        assertTrue(com.openir.settings.AppSettings(store).paletteFallbackNotes().isEmpty())
        store.putString("palette", "SECRET_FUTURE_PALETTE"); store.putString("paletteFavorites", "IRONBOW,SECRET_FUTURE_PALETTE")
        val notes = com.openir.settings.AppSettings(store).paletteFallbackNotes()
        assertEquals(2, notes.size)
        assertTrue(notes.none { "SECRET" in it }, notes.toString())
        assertTrue(notes[0].contains("Ironbow") && notes[1].contains("2 stored, 1 kept"), notes.toString())
        store.putString("palette", "TURBO"); store.putString("paletteFavorites", "IRONBOW,TURBO")
        assertTrue(com.openir.settings.AppSettings(store).paletteFallbackNotes().isEmpty())
    }
}
