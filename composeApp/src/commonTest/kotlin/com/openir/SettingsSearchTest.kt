package com.openir

import com.openir.ui.Screen
import com.openir.ui.SettingsAvailability
import com.openir.ui.SettingsCatalog
import com.openir.ui.SettingsSearch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SettingsSearchTest {
    private val all = SettingsAvailability(hasUsbSetup = true, hasBrightnessBoost = true, hasMicrophone = true, hasAllFilesAccess = true, hasVisibleCamera = true)
    private val none = SettingsAvailability(hasUsbSetup = false, hasBrightnessBoost = false, hasMicrophone = false, hasAllFilesAccess = false, hasVisibleCamera = false)
    private fun ids(q: String, a: SettingsAvailability = all) = SettingsSearch.search(q, a).map { it.entry.id }

    // ---- catalog integrity (guards against drift when entries are added) ----
    @Test fun idsAreUniqueAndAnchorParentsExist() {
        val ids = SettingsCatalog.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "duplicate ids")
        for (e in SettingsCatalog.all) assertTrue(e.parentId == null || e.parentId in ids, "${e.id} has unknown parent ${e.parentId}")
    }

    @Test fun everyEntryHasTitleAndRoutesToARealSettingsPage() {
        for (e in SettingsCatalog.all) {
            assertTrue(e.title.isNotBlank(), e.id)
            assertNotNull(generateSequence(e.screen) { if (it == Screen.LIVE) null else it.parent }.firstOrNull { it == Screen.SETTINGS }, "${e.id} is not under Settings")
            assertTrue(e.screen != Screen.SETTINGS && e.screen != Screen.LIVE, "${e.id} must open a sub-page")
        }
    }

    @Test fun cameraModelsAreNeverHardcodedInTheIndex() {
        val text = SettingsCatalog.all.joinToString(" ") { it.title + it.summary + it.keywords.joinToString(" ") }.lowercase()
        for (banned in listOf("p3", "thermal master", "flir", "seek", "topdon", "infiray")) assertFalse(banned in text.split(' ', '/', ',', '.'), banned)
    }

    // ---- matching ----
    @Test fun blankAndWhitespaceQueriesReturnNothing() {
        for (q in listOf("", "   ", "\t", "···", "°°", "--")) assertTrue(ids(q).isEmpty(), "'$q'")
    }

    @Test fun nonsenseQueryReturnsNothing() = assertTrue(ids("zzzqx").isEmpty())

    @Test fun matchingIsCaseAndPunctuationInsensitive() {
        assertTrue("hud_timeout" in ids("AUTO-HIDE"))
        assertTrue("hud_timeout" in ids("autohide".replace("autohide", "auto hide")))
        assertTrue("precise_decimals" in ids("0.1°"))
        assertTrue("spot2" in ids("ΔT"))
    }

    @Test fun titlePrefixBeatsKeywordBeatsSummary() {
        val r = ids("palette")
        // "Invert palette" (title) must outrank entries that only list "palette" as an alias.
        assertTrue(r.indexOf("invert_palette") < r.indexOf("colormap"), r.toString())
        assertEquals("colormap", ids("colormap").first())
    }

    @Test fun synonymsFindTheRightSetting() {
        assertEquals("save_folder", ids("sd card").first())
        assertEquals("isotherm", ids("threshold").first())
        assertTrue("theme" in ids("dark mode"))
        assertTrue("csv_rate" in ids("csv"))
        assertTrue("rotation" in ids("upside down"))
    }

    @Test fun multiWordQueriesRequireEveryToken() {
        assertEquals("alarm_high", ids("high alarm").first())
        assertTrue(ids("high zzz").isEmpty())
    }

    @Test fun partialWordsMatchWhileTyping() {
        assertTrue("histogram" in ids("hist"))
        assertTrue("brightness" in ids("bri"))
    }

    // ---- availability / routing ----
    @Test fun platformOnlyEntriesAreHiddenWhenUnavailable() {
        assertTrue("record_audio" in ids("microphone") && "record_audio" !in ids("microphone", none))
        assertTrue("brightness" !in ids("brightness", none))
        assertTrue("usb" !in ids("winusb", none) && "usb" in ids("winusb"))
        assertTrue("visible_camera" !in ids("webcam", none))
        assertTrue("all_files" !in ids("all files", none))
    }

    @Test fun conditionalRowJumpsToItsParentWithAnExplanationWhileTheParentIsOff() {
        val j = SettingsCatalog.jump(SettingsCatalog.HISTOGRAM_LOG)
        assertEquals(Screen.SETTINGS_HUD, j.screen)
        assertEquals(SettingsCatalog.HISTOGRAM.id, j.anchorId)
        val note = assertNotNull(j.note)
        assertTrue("Histogram: logarithmic counts" in note && "Live histogram" in note && "turned on" in note, note)
    }

    @Test fun conditionalRowJumpsToItselfOnceTheParentIsOn() {
        val j = SettingsCatalog.jump(SettingsCatalog.HISTOGRAM_LOG, setOf(SettingsCatalog.HISTOGRAM.id))
        assertEquals(SettingsCatalog.HISTOGRAM_LOG.id, j.anchorId)
        assertEquals(null, j.note)
    }

    @Test fun ordinaryEntriesAnchorToThemselvesWithNoNote() {
        for (e in SettingsCatalog.all.filter { it.parentId == null }) {
            val j = SettingsCatalog.jump(e)
            assertEquals(e.id, j.anchorId, e.id); assertEquals(null, j.note, e.id)
        }
    }

    @Test fun resultsRouteToTheOwningPage() {
        assertEquals(Screen.SETTINGS_DISPLAY, SettingsCatalog.jump(SettingsCatalog.COLORMAP).screen)
        assertEquals(Screen.SETTINGS_CAPTURE, SettingsCatalog.jump(SettingsCatalog.CSV_RATE).screen)
        assertEquals(Screen.DEBUG_LOGS, SettingsCatalog.jump(SettingsCatalog.DEBUG_LOGS).screen) // nested two levels deep
    }

    @Test fun breadcrumbsNameThePageAndSection() {
        assertEquals("Display & GPU › Colormap", SettingsCatalog.breadcrumb(SettingsCatalog.INVERT))
        assertEquals("HUD & Overlays › Readouts", SettingsCatalog.breadcrumb(SettingsCatalog.SCALE_BAR))
        assertEquals("Settings", SettingsCatalog.breadcrumb(SettingsCatalog.REFLECTED))
    }

    @Test fun oneLetterMatchesImmediatelyAndWordStartsRankFirst() {
        val r = ids("h")
        assertTrue(r.isNotEmpty() && "hud_timeout" in r && "histogram" in r)
        val firstMidWord = r.indexOfFirst { id -> SettingsCatalog.all.first { it.id == id }.title.lowercase().split(' ', '-', '/', '(').none { w -> w.startsWith("h") } }
        val lastWordStart = r.indexOfLast { id -> SettingsCatalog.all.first { it.id == id }.title.lowercase().split(' ', '-', '/', '(').any { w -> w.startsWith("h") } }
        assertTrue(firstMidWord == -1 || lastWordStart < firstMidWord, "title word-starts must rank before other matches")
    }

    @Test fun eachExtraLetterOnlyNarrowsTheResults() {
        for (word in listOf("histogram", "colormap", "alarm", "mirror horizontally", "save folder")) {
            var prev = SettingsCatalog.all.map { it.id }.toSet()
            for (n in 1..word.length) {
                val cur = ids(word.take(n)).toSet()
                assertTrue(prev.containsAll(cur), "'${word.take(n)}' added results not present for '${word.take(n - 1)}'")
                prev = cur
            }
            assertTrue(prev.isNotEmpty(), word)
        }
    }

    @Test fun trailingSpaceDoesNotChangeResults() = assertEquals(ids("alarm"), ids("alarm  "))

    @Test fun keystrokeFilteringIsCheap() {
        val big = (1..2000).map { i -> com.openir.ui.SettingEntry("e$i", Screen.SETTINGS_HUD, "Setting number $i", "Readouts", "summary $i", listOf("alias$i")) }
        SettingsSearch.search("s", all, big) // warm up
        val t0 = kotlin.time.TimeSource.Monotonic.markNow()
        repeat(20) { SettingsSearch.search("setting 19", all) }
        assertTrue(t0.elapsedNow().inWholeMilliseconds < 500, "catalog search must stay far below a frame budget")
    }

    @Test fun veryLongQueryIsHandled() = assertTrue(ids("x".repeat(500)).isEmpty())
}
