package com.openir

import com.openir.device.CameraDriverRegistry
import com.openir.device.GainMode
import com.openir.device.ThermalFrame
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
import com.openir.core.MeasureMode
import com.openir.ui.OpenIrState
import com.openir.ui.SettingsAvailability
import com.openir.ui.SettingsCatalog
import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Settings and the HUD read and write one [AppSettings] / [OpenIrState]. These tests pin that down: a change made the way the HUD makes it
 * shows up in what the Settings screen reads, a change made the way Settings makes it shows up in what the HUD reads, and the saved values
 * come back after a restart (a new [AppSettings] over the same store).
 */
class SettingsHudSyncTest {
    private val p = CameraDriverRegistry.Default.profiles.first { !it.isSimulated }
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
    private val store = MapSettings()
    private val settings = AppSettings(store).also { it.activateCamera(p.id, simulated = false) }
    private val state = OpenIrState(
        PlatformServices(usb, storage, object : FolderPicker { override suspend fun pickFolder() = null }, PlatformCapabilities()),
        settings, CoroutineScope(Dispatchers.Default + Job()),
    )
    private var serial = 0L
    private var now = 0L
    private fun feed() { state.consume(ThermalFrame(p, GainMode.HIGH, IntArray(p.pixelCount) { 14_000 + it % 400 }, ++serial), now); now += 40 }
    /** What the next launch would see. */
    private fun restarted() = AppSettings(store).also { it.activateCamera(p.id, simulated = false) }

    @Test fun measuringRowAndHudButtonsShareOneState() {
        assertEquals(MeasureMode.OFF, state.measureMode, "starts off")
        state.setMeasureMode(MeasureMode.SPOT)            // Settings row
        assertTrue(settings.showSpots); assertEquals(MeasureMode.SPOT, state.measureMode, "the HUD Spot button is lit")
        state.tapMeasureButton(MeasureMode.LINE)          // HUD Line button
        assertEquals(MeasureMode.LINE, state.measureMode, "the Settings row shows Line")
        state.tapMeasureButton(MeasureMode.SPOT)
        assertEquals(MeasureMode.SPOT, state.measureMode, "tapping the other button switches to it")
        state.tapMeasureButton(MeasureMode.SPOT)
        assertEquals(MeasureMode.OFF, state.measureMode, "tapping the lit button turns measuring off"); assertFalse(settings.showSpots)
        assertTrue(restarted().showSpots.not(), "off is saved")
        state.setMeasureMode(MeasureMode.SPOT)
        assertTrue(restarted().showSpots, "Spot is saved across restarts")
    }

    @Test fun lineIsNeverKeptAcrossARestart() {
        state.setMeasureMode(MeasureMode.LINE)
        val next = OpenIrState(state.services, restarted(), CoroutineScope(Dispatchers.Default + Job()))
        assertEquals(MeasureMode.SPOT, next.measureMode, "the saved Spots switch comes back on, but the tool starts as Spot, never Line")
    }

    @Test fun turningMeasuringOffFromEitherSideClearsPlacedMeasurements() {
        feed()
        for (viaSettings in listOf(true, false)) {
            state.setMeasureMode(MeasureMode.SPOT)
            state.spots = state.spots.add(com.openir.core.NormPoint(0.5f, 0.5f))
            assertTrue(state.hasMeasurements, "a spot is placed")
            if (viaSettings) state.setMeasureMode(MeasureMode.OFF) else state.tapMeasureButton(MeasureMode.SPOT)
            assertFalse(state.hasMeasurements, "turning measuring off clears the spots (viaSettings=$viaSettings)")
        }
    }

    @Test fun switchingBetweenSpotAndLineKeepsPlacedSpots() {
        state.setMeasureMode(MeasureMode.SPOT)
        state.spots = state.spots.add(com.openir.core.NormPoint(0.25f, 0.5f))
        state.tapMeasureButton(MeasureMode.LINE); state.tapMeasureButton(MeasureMode.SPOT)
        assertEquals(1, state.spots.size, "only turning measuring off clears")
    }

    @Test fun lineIsNotAvailableInTheLegacyS2Flow() {
        settings.spot2Enabled = true
        state.setMeasureMode(MeasureMode.SPOT); state.setMeasureMode(MeasureMode.LINE)
        assertEquals(MeasureMode.SPOT, state.measureMode, "Line is refused while S2 is on")
        settings.spot2Enabled = false
        state.setMeasureMode(MeasureMode.LINE); settings.spot2Enabled = true
        assertEquals(MeasureMode.SPOT, state.measureMode, "a leftover Line tool reads as Spot while S2 is on")
    }

    @Test fun hotAndColdMarkersFollowOnlyTheirOwnSwitches() {
        assertTrue(settings.showHotSpot && settings.showColdSpot, "on by default")
        state.setMeasureMode(MeasureMode.SPOT); state.setMeasureMode(MeasureMode.OFF)
        assertTrue(settings.showHotSpot && settings.showColdSpot, "turning measuring off leaves them alone")
        settings.showHotSpot = false
        state.setMeasureMode(MeasureMode.SPOT)
        assertFalse(settings.showHotSpot, "turning measuring on does not bring them back")
        assertTrue(settings.showColdSpot)
    }

    @Test fun spotsStartOffOnAFreshInstall() { assertFalse(AppSettings(MapSettings()).showSpots) }

    @Test fun lockSpanSwitchAndHudButtonShareOneState() {
        feed()
        state.setSpanLockActive(true)
        assertTrue(state.spanLockActive); assertTrue(settings.spanLocked)
        state.setSpanLockActive(true); assertTrue(state.spanLockActive, "setting the same value again changes nothing")
        state.toggleSpanLock()                            // HUD button unlocks
        assertFalse(state.spanLockActive); assertFalse(settings.spanLocked)
        state.toggleSpanLock(); state.setSpanLockActive(false)
        assertFalse(state.spanLockActive, "Settings switch unlocks what the HUD button locked")
        state.toggleSpanLock()
        assertTrue(restarted().spanLocked, "saved across restarts")
    }

    @Test fun manualSpanShowsAsLockedInSettings() {
        settings.spanManual = true
        assertTrue(state.spanLockActive, "a typed-in span counts as locked, on the HUD and in Settings")
        state.setSpanLockActive(false)
        assertFalse(settings.spanManual); assertFalse(state.spanLockActive)
    }

    @Test fun baselineSwitchAndHudButtonShareOneState() {
        feed()
        state.toggleBaseline(); assertTrue(state.baselineActive)
        state.toggleBaseline(); assertFalse(state.baselineActive)
    }

    @Test fun gainFromEitherSideUpdatesTheSavedMode() {
        state.setGain(false); assertFalse(settings.gainHigh)
        assertFalse(restarted().gainHigh, "saved for this camera")
        state.setGain(true); assertTrue(settings.gainHigh)
    }

    @Test fun orientationFromEitherSideUpdatesTheSameSetting() {
        val hudNext = settings.orientation.copy(rotation = settings.orientation.rotation.next)
        state.setOrientation(hudNext)                     // HUD Rotate chip
        assertEquals(hudNext.rotation.degrees, settings.rotationDeg)
        state.setOrientation(settings.orientation.copy(mirrorH = true)) // Settings mirror switch
        assertTrue(settings.mirrorH); assertEquals(hudNext.rotation.degrees, settings.rotationDeg, "rotation is untouched by the mirror switch")
        val again = restarted()
        assertEquals(hudNext.rotation.degrees, again.rotationDeg); assertTrue(again.mirrorH)
    }

    @Test fun orientationIsPerCameraAndDoesNotLeak() {
        state.setOrientation(settings.orientation.copy(mirrorV = true))
        settings.activateCamera("some-other-camera", simulated = false)
        assertFalse(settings.mirrorV, "another camera starts from its own values")
        settings.activateCamera(p.id, simulated = false)
        assertTrue(settings.mirrorV)
    }

    /** Every plain shared toggle: the Settings row and the HUD control are the same property, so a write on one side is the read on the other and it persists. */
    @Test fun sharedPlainSettingsRoundTripAndPersist() {
        data class Case(val name: String, val set: (AppSettings, Int) -> Unit, val get: (AppSettings) -> Any?, val want: Any?)
        val cases = listOf(
            Case("pipEnabled", { s, _ -> s.pipEnabled = true }, { it.pipEnabled }, true),
            Case("pipMirror", { s, _ -> s.pipMirror = true }, { it.pipMirror }, true),
            Case("cleanView", { s, _ -> s.cleanView = true }, { it.cleanView }, true),
            Case("invertPalette", { s, _ -> s.invertPalette = true }, { it.invertPalette }, true),
            Case("palette", { s, _ -> s.palette = com.openir.core.Palette.VIRIDIS }, { it.palette }, com.openir.core.Palette.VIRIDIS),
            Case("unit", { s, _ -> s.unit = com.openir.core.TempUnit.FAHRENHEIT }, { it.unit }, com.openir.core.TempUnit.FAHRENHEIT),
            Case("captureVideo", { s, _ -> s.captureVideo = true }, { it.captureVideo }, true),
            Case("showScaleBar", { s, _ -> s.showScaleBar = false }, { it.showScaleBar }, false),
            Case("showHistogram", { s, _ -> s.showHistogram = true }, { it.showHistogram }, true),
            Case("showCenterSpot", { s, _ -> s.showCenterSpot = false }, { it.showCenterSpot }, false),
            Case("showHotSpot", { s, _ -> s.showHotSpot = false }, { it.showHotSpot }, false),
            Case("showColdSpot", { s, _ -> s.showColdSpot = false }, { it.showColdSpot }, false),
            Case("spot2Enabled", { s, _ -> s.spot2Enabled = true }, { it.spot2Enabled }, true),
            Case("isothermEnabled", { s, _ -> s.isothermEnabled = true }, { it.isothermEnabled }, true),
            Case("hudTimeout", { s, _ -> s.hudTimeout = com.openir.settings.HudTimeout.S30 }, { it.hudTimeout }, com.openir.settings.HudTimeout.S30),
            Case("includeOverlaysInMedia", { s, _ -> s.includeOverlaysInMedia = false }, { it.includeOverlaysInMedia }, false),
        )
        cases.forEach { c ->
            c.set(settings, 0)
            assertEquals(c.want, c.get(settings), "${c.name} reads back what was written")
            assertEquals(c.want, c.get(restarted()), "${c.name} survives a restart")
        }
    }

    @Test fun importingAProfileUpdatesWhatBothSidesRead() {
        settings.importJson("""{"format":"openir-settings","version":1,"settings":{"showSpots":"true","cleanView":"true","spanLocked":"true"}}""")
        assertTrue(settings.showSpots); assertTrue(settings.cleanView); assertTrue(state.spanLockActive)
    }

    @Test fun temperatureUnitStartsAsCelsiusWhateverTheLocale() {
        val saved = java.util.Locale.getDefault()
        try {
            for (l in listOf(java.util.Locale.US, java.util.Locale.GERMANY, java.util.Locale.UK, java.util.Locale.JAPAN, java.util.Locale("en", "LR"))) {
                java.util.Locale.setDefault(l)
                assertEquals(com.openir.core.TempUnit.CELSIUS, AppSettings(MapSettings()).unit, "first run is °C in $l")
            }
        } finally { java.util.Locale.setDefault(saved) }
    }

    @Test fun temperatureUnitFromEitherSideDrivesEveryReadout() {
        settings.unit = com.openir.core.TempUnit.FAHRENHEIT                   // HUD °F button
        assertEquals(com.openir.core.TempUnit.FAHRENHEIT, settings.unit)      // what the Settings row shows
        assertEquals("212.0°F", settings.unit.format(100.0, settings.decimals), "spots, scale bar, and overlays format through settings.unit")
        settings.unit = com.openir.core.TempUnit.KELVIN                       // Settings row
        assertEquals(com.openir.core.TempUnit.KELVIN, settings.unit)          // what the HUD highlights
        assertEquals("373 K", settings.unit.format(100.0, 0))
        assertEquals(com.openir.core.TempUnit.KELVIN, restarted().unit, "an explicit choice survives a restart")
        settings.unit = com.openir.core.TempUnit.CELSIUS
        assertEquals(com.openir.core.TempUnit.CELSIUS, restarted().unit, "choosing °C again is saved too")
    }

    @Test fun view3dAndShutterModeShareOneStateWithTheHud() {
        state.view3d = true                               // Settings switch / HUD 3D View button / the 3 hotkey all write this one flag
        assertTrue(state.view3d)
        state.view3d = !state.view3d; assertFalse(state.view3d)
        settings.captureVideo = true                      // Settings choice or HUD Photo / Video button
        assertTrue(restarted().captureVideo, "shutter mode is saved")
        assertEquals(MeasureMode.OFF, OpenIrState(state.services, AppSettings(MapSettings()), CoroutineScope(Dispatchers.Default + Job())).measureMode, "measuring starts off")
        assertFalse(OpenIrState(state.services, AppSettings(MapSettings()), CoroutineScope(Dispatchers.Default + Job())).view3d, "3D view starts off")
    }

    @Test fun placedHudTogglesAreInTheCatalogOnTheRightPages() {
        fun page(id: String) = SettingsCatalog.all.first { it.id == id }.screen
        assertEquals(com.openir.ui.Screen.SETTINGS_DISPLAY, page("view_3d"))
        assertEquals(com.openir.ui.Screen.SETTINGS_HUD, page("measuring"))
        assertEquals(com.openir.ui.Screen.SETTINGS_CAPTURE, page("capture_mode"))
        assertFalse(SettingsCatalog.CAPTURE_MODE_ENTRY.available(SettingsAvailability(hasVideoRecording = false)), "hidden where video recording is unavailable")
    }

    @Test fun newSettingsRowsAreInTheSearchCatalog() {
        val ids = SettingsCatalog.all.map { it.id }
        listOf("measuring", "clean_view", "lock_span", "baseline", "gain", "temperature_unit", "view_3d", "capture_mode").forEach { assertTrue(it in ids, "$it is searchable") }
        assertFalse(SettingsCatalog.GAIN.available(SettingsAvailability()), "Gain mode is hidden for a camera without gain switching")
        assertTrue(SettingsCatalog.GAIN.available(SettingsAvailability(hasGainSwitching = true)))
    }
}
