package com.openir

import com.openir.platform.FriendlyMessages
import com.openir.settings.AppSettings
import com.openir.settings.HudTimeout
import com.openir.ui.Screen
import com.openir.ui.SettingsAvailability
import com.openir.ui.SettingsCatalog
import com.openir.ui.SettingsSearch
import com.openir.ui.helpGuideTexts
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Guards the beginner-friendliness pass: defaults, first-run state, Help coverage, wording and search. */
class FriendlyDefaultsTest {
    private val all = SettingsAvailability(hasUsbSetup = true, hasBrightnessBoost = true, hasMicrophone = true, hasAllFilesAccess = true, hasVisibleCamera = true)

    @Test fun hudHidesAfterTenSecondsByDefault() = assertEquals(10, AppSettings(MapSettings()).hudTimeout.seconds)

    @Test fun photosAreSavedForPlaybackByDefaultButLargeVideoDataIsOptIn() {
        val s = AppSettings(MapSettings())
        assertTrue(s.saveRawSidecar); assertFalse(s.recordRadiometric)
    }

    @Test fun anExplicitChoiceBeatsTheNewDefault() {
        val store = MapSettings("saveRawSidecar" to "false", "hudTimeout" to "S5")
        val s = AppSettings(store)
        assertFalse(s.saveRawSidecar); assertEquals(HudTimeout.S5, s.hudTimeout) // existing users keep what they chose
    }

    @Test fun firstRunTipShowsOnceAndStaysDismissed() {
        val store = MapSettings()
        assertFalse(AppSettings(store).firstRunTipShown)
        AppSettings(store).firstRunTipShown = true
        assertTrue(AppSettings(store).firstRunTipShown)
    }

    @Test fun helpGuideCoversEveryFeatureAForNewUserCanSee() {
        val texts = helpGuideTexts().map { it.second.lowercase() }
        for (needle in listOf("line profile", "histogram", "isotherm", "alarm", "δt", "log csv", "demo mode", "rotate", "clean view", "keyboard", "up to 5", "clear all",
            "press and hold lock span", "press and hold files", "tap the bar", "play back")) assertTrue(texts.any { needle in it }, "Help guide never mentions “$needle”")
    }

    @Test fun shortcutsCardListsOnlyShortcutsThatExist() {
        val card = helpGuideTexts().first { "Keyboard" in it.first }.second
        for (k in listOf("Space", "R:", "N:", "L:", "P:", "H:", "3:", "Esc")) assertTrue(k in card, k)
        assertFalse("B:" in card, "B (baseline ΔT) is not implemented, so it must not be documented")
    }

    @Test fun userFacingTextUsesUsSpelling() {
        val texts = helpGuideTexts().map { it.second } + SettingsCatalog.all.flatMap { listOf(it.title, it.summary) }
        for (t in texts) assertFalse(Regex("colour|favourite", RegexOption.IGNORE_CASE).containsMatchIn(t), "British spelling in: ${t.take(60)}")
    }

    @Test fun renamedPlaybackSettingsAreStillFoundByTheirOldNames() {
        for (q in listOf("oir", "sidecar", "raw 16-bit", "radiometric stream", "oirs")) {
            val hits = SettingsSearch.search(q, all).map { it.entry.id }
            assertTrue("raw_sidecar" in hits || "record_radiometric" in hits, "“$q” finds neither playback setting")
        }
        assertEquals(Screen.SETTINGS_CAPTURE, SettingsCatalog.RAW_SIDECAR.screen)
        assertFalse(SettingsCatalog.RAW_SIDECAR.title.contains("sidecar", true)) // plain name first, jargon only in search keywords
    }

    @Test fun everySwitchSettingExplainsItself() {
        val switches = listOf(SettingsCatalog.OVERLAYS_IN_MEDIA, SettingsCatalog.RAW_SIDECAR, SettingsCatalog.RADIOMETRIC_JSON, SettingsCatalog.RECORD_RADIOMETRIC, SettingsCatalog.PRECISE,
            SettingsCatalog.SCALE_BAR, SettingsCatalog.HISTOGRAM, SettingsCatalog.CENTER_SPOT, SettingsCatalog.HOT_SPOT, SettingsCatalog.COLD_SPOT, SettingsCatalog.SPOT2,
            SettingsCatalog.ISOTHERM, SettingsCatalog.ALARM_HIGH, SettingsCatalog.ALARM_LOW, SettingsCatalog.ALARM_SOUND, SettingsCatalog.INVERT)
        for (e in switches) assertTrue(e.summary.length > 20, "${e.id} has no plain-language line")
    }

    @Test fun errorMessagesSayWhatToDo() {
        val fixes = listOf(FriendlyMessages.saveFailed("disk full"), FriendlyMessages.SAVE_FOLDER_UNAVAILABLE, FriendlyMessages.encoderFailed("x"), FriendlyMessages.cannotOpen("a.oirs"),
            FriendlyMessages.playbackStopped("io"), FriendlyMessages.MIC_DENIED, FriendlyMessages.NO_PICTURE_YET)
        for (m in fixes) assertTrue(Regex("check|try|choose|copy|allow|restart|wait|pick", RegexOption.IGNORE_CASE).containsMatchIn(m), "no advice in: $m")
        assertTrue("disk full" in FriendlyMessages.saveFailed("disk full")) // the platform's own reason is kept for bug reports
        assertFalse(FriendlyMessages.saveFailed(null).contains("null"))
    }

    @Test fun storageWarningCoversPhotosVideoAndCsvNotOnlyPlayback() {
        val w = FriendlyMessages.SLOW_STORAGE_WARNING.lowercase()
        for (k in listOf("photos", "csv", "video", "skip frames", "sd card", "ssd")) assertTrue(k in w, k)
    }
}
