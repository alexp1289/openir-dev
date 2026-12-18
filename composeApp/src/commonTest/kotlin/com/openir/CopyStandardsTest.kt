package com.openir

import com.openir.platform.FriendlyMessages
import com.openir.ui.Onboarding
import com.openir.ui.SettingsCatalog
import com.openir.ui.helpGuideTexts
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Locks the user-facing copy standards from CLAUDE.md ("Copy & Writing Standards") for the text that tests can reach. */
class CopyStandardsTest {
    private val messages: List<String> = listOf(
        FriendlyMessages.saveFailed("x"), FriendlyMessages.SAVE_FOLDER_UNAVAILABLE, FriendlyMessages.NO_PICTURE_YET, FriendlyMessages.ORIENTATION_BUSY,
        FriendlyMessages.NO_VIDEO_SUPPORT, FriendlyMessages.MIC_DENIED, FriendlyMessages.MIC_UNAVAILABLE, FriendlyMessages.encoderFailed("x"),
        FriendlyMessages.cannotOpen("a.oir"), FriendlyMessages.cannotRead("a.oir", "x"), FriendlyMessages.playbackStopped("x"),
        FriendlyMessages.RECORDING_FAILED_HINT, FriendlyMessages.DROPPED_FRAMES_HINT, FriendlyMessages.SLOW_STORAGE_WARNING,
    )
    private val onboarding: List<String> = listOf(
        Onboarding.WELCOME_TITLE, Onboarding.WELCOME_INTRO, Onboarding.DEMO_TITLE, Onboarding.DEMO_BODY, Onboarding.HELP_TITLE, Onboarding.HELP_BODY,
        Onboarding.STORAGE_TITLE, Onboarding.STORAGE_BODY, Onboarding.STORAGE_CURRENT_DEFAULT, Onboarding.STORAGE_CURRENT_CUSTOM, Onboarding.STORAGE_SLOW_TITLE,
        Onboarding.STORAGE_SLOW_BODY, Onboarding.STORAGE_ALL_FILES_TITLE, Onboarding.STORAGE_ALL_FILES_BODY, Onboarding.STORAGE_ALLOW_ALL_FILES,
        Onboarding.STORAGE_CHOOSE_FOLDER, Onboarding.STORAGE_KEEP_DEFAULT, Onboarding.STORAGE_LATER,
    )
    // Search keywords may keep British spellings and aliases on purpose, so only titles and summaries are checked.
    private val catalog: List<String> = SettingsCatalog.all.flatMap { listOf(it.title, it.summary) }
    private val all: List<String> = helpGuideTexts().map { it.second } + messages + onboarding + catalog

    @Test fun usesRealEllipsisCharactersNotThreeDots() {
        for (t in all) assertFalse("..." in t, "three dots in: ${t.take(70)}")
    }

    @Test fun usesUsSpelling() {
        val british = Regex("colour|favourite|centre|cancelled|initialis|recognis|behaviour|\\bgrey\\b", RegexOption.IGNORE_CASE)
        for (t in all) assertFalse(british.containsMatchIn(t), "British spelling in: ${t.take(70)}")
    }

    @Test fun usesUnspacedEmDashesAndNeverDoubleHyphens() {
        for (t in all) { assertFalse(" — " in t || " -- " in t || "--" in t, "spaced em dash or double hyphen in: ${t.take(70)}") }
    }

    @Test fun usesTheOxfordCommaInSimpleLists() {
        val missing = Regex("\\b[A-Za-z0-9]+, [A-Za-z0-9]+ (and|or) [A-Za-z0-9]+")
        for (t in all) assertFalse(missing.containsMatchIn(t), "missing Oxford comma in: ${missing.find(t)?.value} … ${t.take(70)}")
    }

    @Test fun namesTheHelpGuideWithTitleCase() {
        for (t in all) assertFalse("Help guide" in t, "write “Help Guide” in: ${t.take(70)}")
    }

    @Test fun onboardingStorageButtonsAndHeadingsUseTitleCase() {
        val titleCased = listOf(
            Onboarding.STORAGE_TITLE, Onboarding.STORAGE_CURRENT_DEFAULT, Onboarding.STORAGE_SLOW_TITLE, Onboarding.STORAGE_ALL_FILES_TITLE,
            Onboarding.STORAGE_ALLOW_ALL_FILES, Onboarding.STORAGE_CHOOSE_FOLDER, Onboarding.STORAGE_KEEP_DEFAULT,
        )
        val small = setOf("a", "an", "and", "for", "in", "of", "on", "or", "the", "to", "your")
        for (t in titleCased) for (w in t.split(' ').withIndex()) {
            val word = w.value.trimStart('(').trimEnd('…', ':', ')', ',')
            if (word.isEmpty() || word[0] == '/' || !word[0].isLetter()) continue
            assertTrue(word[0].isUpperCase() || (w.index > 0 && word in small), "“$word” should be capitalized in “$t”")
        }
    }

    @Test fun storageNotesTalkAboutYourFiles() {
        assertTrue("your files" in Onboarding.STORAGE_SLOW_BODY.lowercase())
        assertTrue("your files" in FriendlyMessages.SLOW_STORAGE_WARNING.lowercase())
    }
}
