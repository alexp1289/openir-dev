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
import com.openir.core.Calibration
import com.openir.core.DenoiseMode
import com.openir.core.NormPoint
import com.openir.core.RoiBox
import com.openir.core.RoiStats
import com.openir.settings.AppSettings
import androidx.compose.ui.unit.sp
import com.openir.ui.overlayTextStyle
import com.openir.ui.OpenIrState
import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Pins the contracts the ROI performance work relies on (immutable frames, generation bumps, a rebuilt-only-when-needed raw -> Celsius table)
 * and measures the table against the per-pixel conversion. The benchmark prints its numbers (see the system-out of this class in the test
 * report, or run `./gradlew :composeApp:desktopTest --tests com.openir.RoiPerfStateTest -i`) and only asserts that the table is exact and faster.
 */
class RoiPerfStateTest {
    private val profiles = CameraDriverRegistry.Default.profiles.filter { !it.isSimulated }
    private val p = profiles.first()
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
    private val settings = AppSettings(MapSettings()).also { it.activateCamera(p.id, simulated = false) }
    private val state = OpenIrState(
        PlatformServices(usb, storage, object : FolderPicker { override suspend fun pickFolder() = null }, PlatformCapabilities()),
        settings, CoroutineScope(Dispatchers.Default + Job()),
    )
    private var serial = 0L
    private var now = 0L
    private fun feed(profile: com.openir.device.CameraDeviceProfile = p, seed: Int = 0): IntArray {
        val raw = IntArray(profile.pixelCount) { 14_000 + (it * 31 + seed * 17) % 1_400 }
        state.consume(ThermalFrame(profile, GainMode.HIGH, raw, ++serial), now); now += 40
        return raw
    }

    // ---- frames are immutable once published ----
    @Test fun noStageWritesIntoAPublishedFrame() {
        settings.denoise = DenoiseMode.HIGH
        state.setOrientation(settings.orientation.copy(mirrorH = true)) // a non-identity orientation allocates a new array too
        val incoming = ArrayList<Pair<IntArray, IntArray>>(); val shown = ArrayList<Pair<IntArray, IntArray>>()
        repeat(12) { i ->
            val raw = IntArray(p.pixelCount) { 14_000 + (it * 31 + i * 17) % 1_400 }
            incoming += raw to raw.copyOf()
            state.consume(ThermalFrame(p, GainMode.HIGH, raw, ++serial), now); now += 40
            state.frame!!.raw.let { shown += it to it.copyOf() }
            state.roi = RoiBox(NormPoint(0.1f, 0.1f), NormPoint(0.9f, 0.9f))
            state.radiometryLut() // anything that reads frames in the background must not change them either
        }
        for ((a, copy) in incoming + shown) assertTrue(a.contentEquals(copy), "a frame array changed after it was published")
        assertEquals(12, shown.map { System.identityHashCode(it.first) }.toSet().size, "each frame owns a fresh array (no pooling)")
    }

    // ---- generation counter ----
    @Test fun epochBumpsWhenPositionsOrSerialsChangeMeaning() {
        feed(); val e0 = state.measurementEpoch.value
        feed(); assertEquals(e0, state.measurementEpoch.value, "an ordinary frame is the same epoch")
        state.setOrientation(settings.orientation.copy(rotation = settings.orientation.rotation.next))
        val e1 = state.measurementEpoch.value; assertTrue(e1 > e0, "rotate")
        state.setOrientation(settings.orientation) // unchanged orientation is a no-op
        assertEquals(e1, state.measurementEpoch.value)
        val other = profiles.firstOrNull { it.id != p.id } ?: return
        feed(other); assertTrue(state.measurementEpoch.value > e1, "a different camera starts a new epoch (serials restart there)")
    }

    // ---- radiometry table ----
    @Test fun tableIsNullBeforeTheFirstFrameThenBuiltOncePerRadiometrySetup() {
        assertNull(state.radiometryLut())
        feed()
        val a = state.radiometryLut()!!
        feed(seed = 3)
        assertSame(a, state.radiometryLut(), "new frames do not rebuild it")
        settings.emissivity = 0.6
        val b = state.radiometryLut()!!
        assertNotEquals(System.identityHashCode(a), System.identityHashCode(b), "environment change rebuilds it")
        settings.setCalibration(p.id, GainMode.HIGH, Calibration(1.05, 0.2))
        val c = state.radiometryLut()!!
        assertNotEquals(System.identityHashCode(b), System.identityHashCode(c), "calibration change rebuilds it")
        for (raw in listOf(0, 12_000, 14_500, 15_399, 30_000, 65_535)) assertEquals(state.celsius(raw), c.celsius(raw), "count $raw")
        assertSame(c, state.radiometryLut())
    }

    @Test fun overlayTextStylesAreRememberedPerSize() {
        assertSame(overlayTextStyle(13.sp), overlayTextStyle(13.sp))
        assertNotEquals(System.identityHashCode(overlayTextStyle(13.sp)), System.identityHashCode(overlayTextStyle(12.sp)))
        assertEquals(13.sp, overlayTextStyle(13.sp).fontSize)
    }

    // ---- diagnostics counters and the capture log ----
    @Test fun tableRebuildAndReuseCountersFollowRadiometryChanges() {
        feed()
        val g0 = state.lutStats.generation
        state.radiometryLut(); state.radiometryLut(); state.radiometryLut()
        assertEquals(g0 + 1, state.lutStats.generation, "first use builds once")
        assertEquals(2L, state.lutStats.hits, "the next two calls reuse it")
        feed(seed = 5); state.radiometryLut()
        assertEquals(g0 + 1, state.lutStats.generation, "a new frame does not rebuild")
        settings.emissivity = 0.8; state.radiometryLut()
        assertEquals(g0 + 2, state.lutStats.generation, "an environment change rebuilds and advances the generation")
        assertTrue(state.lutStats.lastBuildMs >= 0.0)
    }

    @Test fun uncalibratedCameraReadsTheStoreOnceThenIsRemembered() {
        val before = settings.calibrationStats.storeReads
        repeat(50) { settings.calibration(p.id, GainMode.HIGH) }
        assertEquals(before + 1, settings.calibrationStats.storeReads)
        assertTrue(settings.calibrationStats.defaultMisses >= 1 && settings.calibrationStats.memoHits >= 49)
    }

    @Test fun summaryIsWrittenOnlyDuringACaptureAndCarriesTheDemoTag() {
        com.openir.diag.OpenIrLogger.resetForTest()
        try {
            val demo = CameraDriverRegistry.Default.profiles.firstOrNull { it.isSimulated }
            feed(demo ?: p)
            state.logOptimizationSummary("outside a capture")
            assertTrue(com.openir.diag.OpenIrLogger.snapshot().none { it.tag == "Perf" }, "nothing is recorded when no capture is running")
            assertTrue(state.startLogCapture(listOf("header")))
            state.radiometryLut(); state.roi = RoiBox(NormPoint(0.1f, 0.1f), NormPoint(0.9f, 0.9f))
            state.endLogCapture()
            val perf = com.openir.diag.OpenIrLogger.pendingCapture.value!!.entries.filter { it.tag == "Perf" }.map { it.message }
            assertTrue(perf.any { it.startsWith("Optimization counters (Start Log baseline)") }, perf.toString())
            assertTrue(perf.any { it.startsWith("Optimization counters (End Log totals)") })
            for (k in listOf("Raw-to-temperature table: generation", "Measurement scans: active shapes", "Overlay labels:")) assertTrue(perf.any { k in it }, k)
            if (demo != null) assertTrue(perf.all { "[DEMO-SIMULATED]" in it }, "Demo Mode lines are tagged as simulated")
        } finally { com.openir.diag.OpenIrLogger.resetForTest() }
    }

    // ---- benchmark: per-pixel conversion vs the table ----
    @Test fun benchmarkTableAgainstPerPixelConversion() {
        settings.emissivity = 0.6 // a non-trivial environment so the conversion does real work
        val raw = feed()
        val w = p.width; val h = p.height
        val full = RoiBox(NormPoint(0f, 0f), NormPoint(1f, 1f))
        val tBuild0 = System.nanoTime(); val lut = state.radiometryLut()!!; val buildMs = (System.nanoTime() - tBuild0) / 1e6
        val perPixel: (Int) -> Double = state::celsius

        val a = RoiStats.measure(raw, w, h, full, perPixel); val b = RoiStats.measure(raw, w, h, full, lut)
        assertEquals(a.minC, b.minC); assertEquals(a.maxC, b.maxC); assertEquals(a.avgC, b.avgC); assertEquals(a.pixels, b.pixels)

        fun ns(rois: Int, iterations: Int, scan: () -> RoiStats): Double {
            repeat(200) { scan() } // warm-up so the JIT has compiled both loops
            var sink = 0.0
            val t0 = System.nanoTime()
            repeat(iterations) { repeat(rois) { sink += scan().avgC } }
            val per = (System.nanoTime() - t0) / iterations.toDouble()
            check(!sink.isNaN())
            return per
        }
        val lines = StringBuilder("ROI scan benchmark, ${w}x$h full-frame boxes (${w * h} pixels each); table build ${"%.2f".format(buildMs)} ms\n")
        lines.append("rois | per-pixel conversion (ms/frame) | table (ms/frame) | speed-up\n")
        var lastDirect = 0.0; var lastLut = 0.0
        for (rois in listOf(1, 4, 8)) {
            val d = ns(rois, 60) { RoiStats.measure(raw, w, h, full, perPixel) } / 1e6
            val l = ns(rois, 60) { RoiStats.measure(raw, w, h, full, lut) } / 1e6
            lines.append("%4d | %31.3f | %16.3f | %7.1fx\n".format(rois, d, l, d / l)); lastDirect = d; lastLut = l
        }
        println(lines)
        runCatching { java.io.File("build/roi-benchmark.txt").apply { parentFile?.mkdirs() }.writeText(lines.toString()) }
        assertTrue(lastLut < lastDirect, "the table must be faster than converting every pixel\n$lines")
    }
}
