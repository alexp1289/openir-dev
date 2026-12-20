package com.openir

import com.openir.core.NormPoint
import com.openir.core.RoiBox
import com.openir.core.LineProbe
import com.openir.core.SpotSet
import com.openir.core.DenoiseMode
import com.openir.device.CameraDeviceProfile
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
import com.openir.ui.OirStream
import com.openir.ui.OpenIrState
import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Drives the real [OpenIrState] through playback with an in-memory file; no camera is started, so live and playback never compete. */
class PlaybackStateTest {
    private val profiles = CameraDriverRegistry.Default.profiles.filter { !it.isSimulated }
    private val p = profiles.first()
    private val files = HashMap<String, ByteArray>()

    private val storage = object : StorageService {
        override fun defaultFolderLabel(kind: FileKind) = ""
        override fun describe(location: String?, kind: FileKind) = ""
        override suspend fun write(location: String?, kind: FileKind, fileName: String, mime: String, bytes: ByteArray) = SaveResult.Saved("")
        override fun openFolder(location: String?, kind: FileKind) = false
        override suspend fun openInput(file: StoredFile): RandomAccessInput? = files[file.id]?.let { MemInput(it) }
    }
    private val usb = object : UsbTransport {
        override fun listDevices() = emptyList<UsbDeviceDescriptor>()
        override suspend fun open(device: UsbDeviceDescriptor): UsbConnection? = null
    }
    private val job = Job()
    private val state = OpenIrState(
        PlatformServices(usb, storage, object : FolderPicker { override suspend fun pickFolder() = null }, PlatformCapabilities()),
        AppSettings(MapSettings()), CoroutineScope(Dispatchers.Default + job),
    )

    /** Frame k: a ramp whose maximum (and mean) rises with k, so every analysis result differs per frame. */
    private fun ramp(k: Int, prof: CameraDeviceProfile = p) = IntArray(prof.pixelCount) { 14_000 + k * 100 + it % 500 }
    private fun file(name: String, n: Int): StoredFile {
        var b = OirStream.header(p)
        for (k in 0 until n) b += OirStream.record(k * 40L, GainMode.HIGH, ramp(k))
        files[name] = b
        return StoredFile(name, name, false, b.size.toLong(), 0)
    }
    private fun open(n: Int = 20) = runBlocking { state.openPlayback(file("rec.oirs", n)) }
    private fun pump(now: Long) = runBlocking { state.pumpPlayback(now) }

    @Test fun opensAndShowsTheFirstFrameThroughTheNormalPipeline() {
        open(); val pb = assertNotNull(state.playback); pump(0)
        assertContentEquals(ramp(0), state.frame!!.raw)
        assertEquals(14_000 + 499, state.analysis!!.max.raw)
        assertNotNull(state.image); assertEquals(pb.source.profile.width, state.analysis!!.frame.profile.width)
        assertEquals(14_000 + 499, state.spanHi) // auto span follows the playback frame
    }

    @Test fun scrubStepAndPlayUpdateTheFrameAndAnalysis() {
        open(); val pb = state.playback!!; pump(0)
        pb.seek(10); pump(10); assertEquals(14_000 + 1000 + 499, state.analysis!!.max.raw)
        pb.step(-1); pump(20); assertEquals(14_000 + 900 + 499, state.analysis!!.max.raw); assertFalse(pb.playing)
        pb.play(); pump(30); pump(30 + 80) // 1x: 80 ms is two recorded frames
        assertEquals(11, pb.index); assertEquals(14_000 + 1100 + 499, state.analysis!!.max.raw)
    }

    @Test fun roiLineAndHistogramCachesFollowEveryPlaybackFrame() {
        open(); val pb = state.playback!!; pump(0)
        state.roi = RoiBox(NormPoint(0f, 0f), NormPoint(1f, 1f))
        state.line = LineProbe(NormPoint(0f, 0.5f), NormPoint(1f, 0.5f))
        fun roiMax() = state.roiCache.measure(state.analysis!!.frame.raw, p.width, p.height, state.roi!!, state.radiometryKey(), state::celsius).maxC
        val r0 = roiMax(); val l0 = state.lineProfile()!!.let { it.count to state.celsius(state.analysis!!.frame.raw[0]) }
        pb.seek(10); pump(1)
        assertTrue(roiMax() > r0 + 10, "ROI must re-measure the new frame (identity-keyed cache), $r0 -> ${roiMax()}")
        assertTrue(state.celsius(state.analysis!!.frame.raw[0]) > l0.second)
        assertNotNull(state.lineProfile())
        state.settings.showHistogram = true; state.histogram.active = true
        pb.seek(15); pump(2)
        val deadline = System.currentTimeMillis() + 3000
        while (state.histogram.stats().computed == 0 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(state.histogram.stats().computed > 0)
    }

    @Test fun palettesUnitsAndSpanApplyToThePlaybackFrame() {
        open(); pump(0)
        val before = state.image
        state.settings.palette = com.openir.core.Palette.entries.first { it != state.settings.palette }; state.render()
        assertTrue(state.image !== before)
        state.settings.spanLocked = true; val lo = state.spanLo; state.playback!!.seek(10); pump(1)
        assertEquals(lo, state.spanLo) // a locked span stays put while scrubbing
    }

    @Test fun denoiserNeverTouchesPlaybackFrames() {
        state.settings.denoise = DenoiseMode.HIGH
        open(); val pb = state.playback!!; pump(0)
        pb.seek(5); pump(1); pb.seek(4); pump(2); pb.seek(6); pump(3)
        assertContentEquals(ramp(6), state.frame!!.raw) // exactly the recorded counts, no averaged history from other frames
    }

    @Test fun liveFramesAreIgnoredWhileReviewing() {
        open(); pump(0); val shown = state.frame
        state.consume(ThermalFrame(p, GainMode.HIGH, ramp(99), 1), 5_000)
        assertSame(shown, state.frame)
        state.updateNuc(60_000); assertFalse(state.nucActive) // no "NUC shutter…" indicator over a file
        state.clearFrame(); assertSame(shown, state.frame)    // Idle / no-camera must not blank the file
    }

    @Test fun hardwareAndLiveOnlyActionsAreInert() {
        open(); pump(0)
        val o = state.settings.orientation
        state.setOrientation(o.copy(rotation = o.rotation.next))
        assertEquals(o, state.settings.orientation); assertNotNull(state.toast)
        assertFalse(state.highTempHint); assertFalse(state.orientationStale)
        state.startCsvLog(); assertFalse(state.csvLogging)
    }

    @Test fun exitRestoresTheLiveFlowCleanly() {
        open(); pump(0)
        state.spots = SpotSet().add(NormPoint(0.5f, 0.5f)); state.roi = RoiBox(NormPoint(0f, 0f), NormPoint(1f, 1f))
        state.exitPlayback()
        assertNull(state.playback); assertNull(state.frame); assertNull(state.rawFrame); assertFalse(state.nucActive)
        assertTrue(state.spots.isEmpty && state.roi == null) // no live camera: measurements belonged to the file
        // The next live frame is presented from scratch, with no history from the file.
        val live = ThermalFrame(p, GainMode.HIGH, ramp(50), 7)
        state.consume(live, 1_000)
        assertNotNull(state.frame); assertEquals(7L, state.frame!!.serial)
        assertEquals(14_000 + 5_000 + 499, state.analysis!!.max.raw)
    }

    @Test fun openingIsRefusedWhileACaptureNeedsTheCamera() {
        assertTrue(state.startLogCapture(listOf("test")))
        try {
            assertNotNull(state.playbackBlockReason())
            open(); assertNull(state.playback)
        } finally { state.endLogCapture(); com.openir.diag.OpenIrLogger.discardPending() }
        assertNull(state.playbackBlockReason())
    }

    @Test fun stopLogButtonIsHiddenIdleAndShownOnlyForAStandardHudLog() {
        val log = com.openir.diag.OpenIrLogger.captureState
        assertFalse(com.openir.ui.standardHudShowsStopLog(log.value.active, state.sessionHudMode), "idle: hidden")
        state.setHudMode(com.openir.ui.HudMode.STANDARD)
        assertTrue(state.startLogCapture(listOf("test")))
        try {
            assertTrue(com.openir.ui.standardHudShowsStopLog(log.value.active, state.sessionHudMode), "standard HUD log: shown")
            assertFalse(state.setHudMode(com.openir.ui.HudMode.DIAGNOSTIC), "HUD toggle is locked while logging")
            // Tapping it runs endLogAndDescribe: the capture ends, the description screen opens, and the HUD toggle unlocks.
            state.endLogAndDescribe()
            assertFalse(log.value.active); assertNull(state.sessionHudMode)
            assertEquals(com.openir.ui.Screen.DESCRIBE_LOG, state.screen)
            assertFalse(com.openir.ui.standardHudShowsStopLog(log.value.active, state.sessionHudMode), "after stop: hidden")
            assertTrue(state.setHudMode(com.openir.ui.HudMode.DIAGNOSTIC))
        } finally { com.openir.diag.OpenIrLogger.discardPending(); state.setHudMode(com.openir.ui.HudMode.STANDARD) }
        // Diagnostic HUD log: never offered.
        assertFalse(com.openir.ui.standardHudShowsStopLog(true, com.openir.ui.HudMode.DIAGNOSTIC))
    }

    @Test fun unreadableFilesToastAndKeepTheLiveView() {
        files["bad.oirs"] = "not a file at all".encodeToByteArray()
        runBlocking { state.openPlayback(StoredFile("bad.oirs", "bad.oirs", false, 17, 0)) }
        assertNull(state.playback); assertTrue(state.toast!!.contains("Not an OpenIR"))
    }

    @Test fun snapshotOpensAsAOneFramePlayback() {
        files["s.oir"] = com.openir.ui.OirFile.encode(p, GainMode.LOW, ramp(3))
        runBlocking { state.openPlayback(StoredFile("s.oir", "s.oir", false, 1, 0)) }
        pump(0)
        assertEquals(1, state.playback!!.source.frameCount); assertEquals(GainMode.LOW, state.frame!!.gain)
        assertContentEquals(ramp(3), state.frame!!.raw)
        state.playback!!.play(); assertFalse(state.playback!!.playing)
    }
}
