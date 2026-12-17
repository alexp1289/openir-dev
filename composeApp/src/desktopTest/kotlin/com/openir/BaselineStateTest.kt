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
import com.openir.ui.OpenIrState
import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Drives the real [OpenIrState] live path (`consume`) with the B-key ΔT baseline; no camera is started. */
class BaselineStateTest {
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
    private val state = OpenIrState(
        PlatformServices(usb, storage, object : FolderPicker { override suspend fun pickFolder() = null }, PlatformCapabilities()),
        AppSettings(MapSettings()), CoroutineScope(Dispatchers.Default + Job()),
    )
    private var serial = 0L
    private var now = 0L

    /** A ramp whose counts rise by [step] per frame so every frame differs from the baseline. */
    private fun feed(gain: GainMode, base: Int, step: Int = 0) {
        state.consume(ThermalFrame(p, gain, IntArray(p.pixelCount) { base + step + it % 400 }, ++serial), now); now += 40
    }

    @Test fun renderReusesItsBuffersAcrossFrames() {
        feed(GainMode.HIGH, 14_000); state.toggleBaseline(); assertTrue(state.baselineActive)
        feed(GainMode.HIGH, 14_000, 50)
        val ids = state.baselineBufferIdentities(); ids.forEach { assertNotNull(it) }
        repeat(50) { k -> feed(GainMode.HIGH, 14_000, 60 + k) }
        state.baselineBufferIdentities().forEachIndexed { i, b -> assertSame(ids[i], b, "baseline buffer #$i was reallocated while streaming") }
        assertTrue(state.baselineActive)
    }

    @Test fun gainSwitchMidBaselineStaysCleanInCelsius() {
        feed(GainMode.HIGH, 14_000)
        val baseC = FloatArray(p.pixelCount) { p.rawToCelsius(14_000 + it % 400, GainMode.HIGH).toFloat() }
        state.toggleBaseline(); assertEquals(1f, state.baselineHalfC) // first render after capture: zero change, half-range floor
        val before = state.baselineBufferIdentities()
        feed(GainMode.LOW, 9_000)
        assertTrue(state.baselineActive, "a gain switch must not drop the baseline: it is stored in °C")
        state.baselineBufferIdentities().forEachIndexed { i, b -> assertSame(before[i], b) }
        var peak = 0f
        for (i in baseC.indices) peak = max(peak, abs(p.rawToCelsius(9_000 + i % 400, GainMode.LOW).toFloat() - baseC[i]))
        val expected = 1f + (max(peak, 1f) - 1f) * 0.15f // BaselineDelta.nextHalf smoothing
        assertEquals(expected, state.baselineHalfC, 0.05f, "ΔT must be (LOW-gain °C) - (HIGH-gain baseline °C), not a raw-count difference")
        feed(GainMode.HIGH, 14_000) // and back again: change is ~0 °C again, still active
        assertTrue(state.baselineActive)
    }

    @Test fun toggleClearsAndRecapturesWithoutLeakingOldBaseline() {
        feed(GainMode.HIGH, 14_000); state.toggleBaseline(); val first = state.baselineBufferIdentities()[0]
        state.toggleBaseline(); assertFalse(state.baselineActive); assertEquals(null, state.baselineBufferIdentities()[0])
        state.toggleBaseline(); assertTrue(state.baselineActive)
        assertTrue(first !== state.baselineBufferIdentities()[0]) // a fresh capture is a new array, never a stale one
    }
}
