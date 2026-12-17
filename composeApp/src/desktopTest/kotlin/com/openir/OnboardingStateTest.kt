package com.openir

import com.openir.device.UsbConnection
import com.openir.device.UsbDeviceDescriptor
import com.openir.device.UsbTransport
import com.openir.platform.FileKind
import com.openir.platform.FolderPicker
import com.openir.platform.PlatformCapabilities
import com.openir.platform.PlatformServices
import com.openir.platform.RandomAccessInput
import com.openir.platform.SaveResult
import com.openir.platform.StorageService
import com.openir.platform.StoredFile
import com.openir.settings.AppSettings
import com.openir.ui.OpenIrState
import com.openir.ui.Screen
import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** First-run onboarding flow: full-screen pages, never a card over the live view. */
class OnboardingStateTest {
    private val storage = object : StorageService {
        override fun defaultFolderLabel(kind: FileKind) = ""
        override fun describe(location: String?, kind: FileKind) = ""
        override suspend fun write(location: String?, kind: FileKind, fileName: String, mime: String, bytes: ByteArray) = SaveResult.Saved("")
        override fun openFolder(location: String?, kind: FileKind) = false
        override suspend fun openInput(file: StoredFile): RandomAccessInput? = null
    }
    private val usb = object : UsbTransport {
        override fun listDevices() = emptyList<UsbDeviceDescriptor>()
        override suspend fun open(device: UsbDeviceDescriptor): UsbConnection? = null
    }
    private fun stateOn(store: MapSettings) = OpenIrState(
        PlatformServices(usb, storage, object : FolderPicker { override suspend fun pickFolder() = null }, PlatformCapabilities()),
        AppSettings(store), CoroutineScope(Dispatchers.Default + Job()),
    )

    @Test fun firstLaunchStartsOnTheWelcomePageNotTheLiveView() {
        val st = stateOn(MapSettings())
        assertEquals(Screen.ONBOARDING, st.screen); assertEquals(0, st.onboardingPage)
        assertFalse(st.settings.firstRunTipShown) // not complete until the user finishes
    }

    @Test fun nextBackAndGetStartedWalkTheTwoPages() {
        val store = MapSettings(); val st = stateOn(store)
        st.onboardingNext(); assertEquals(1, st.onboardingPage)
        st.onboardingNext(); assertEquals(1, st.onboardingPage) // no page 3
        st.onboardingBack(); assertEquals(0, st.onboardingPage); assertEquals(Screen.ONBOARDING, st.screen)
        st.onboardingNext(); st.finishOnboarding()
        assertEquals(Screen.LIVE, st.screen); assertTrue(st.settings.firstRunTipShown)
        assertEquals(Screen.LIVE, stateOn(store).screen, "once finished, a restart goes straight to the live view")
    }

    @Test fun backOnTheFirstPageSkipsAndCompletesFirstRun() {
        val store = MapSettings(); val st = stateOn(store)
        st.onboardingBack()
        assertEquals(Screen.LIVE, st.screen); assertTrue(AppSettings(store).firstRunTipShown)
    }

    @Test fun helpLinkFinishesAndOpensTheHelpGuide() {
        val st = stateOn(MapSettings()); st.finishOnboarding(openHelp = true)
        assertEquals(Screen.SETTINGS_HELP, st.screen); assertTrue(st.settings.firstRunTipShown)
    }

    @Test fun replayFromHelpReopensOnPageOneAndReturnsToLive() {
        val st = stateOn(MapSettings().also { AppSettings(it).firstRunTipShown = true })
        assertEquals(Screen.LIVE, st.screen)
        st.screen = Screen.SETTINGS_HELP; st.onboardingNext(); st.openOnboarding()
        assertEquals(Screen.ONBOARDING, st.screen); assertEquals(0, st.onboardingPage)
        st.finishOnboarding(); assertEquals(Screen.LIVE, st.screen)
    }

    @Test fun finishingAlsoSpendsTheOneTimeAllFilesPrompt() {
        val st = stateOn(MapSettings()); assertFalse(st.settings.allFilesPrompted)
        st.finishOnboarding(); assertTrue(st.settings.allFilesPrompted) // no second storage pop-up over the live view
    }
}
