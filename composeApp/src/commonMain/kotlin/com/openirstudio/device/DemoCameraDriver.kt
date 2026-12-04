package com.openirstudio.device

import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

private const val DEMO_FPS = 25
private const val DEMO_NUC_SECONDS = 90
private const val DEMO_NUC_HOLD_MS = 500L

/** Synthetic camera used automatically whenever no hardware is attached. Self-contained: shares nothing with real drivers. */
val DemoProfile = CameraDeviceProfile(
    id = "demo", displayName = "Demo Mode (simulated)", manufacturer = "OpenIR",
    driverName = "Built-in demo driver", protocolName = "Simulated (no USB)",
    vendorId = 0, productId = 0, width = 256, height = 192, nativeFps = DEMO_FPS,
    gainModes = listOf(GainMode.HIGH, GainMode.LOW), capabilities = CameraCapabilities(manualShutter = true, gainSwitching = true), isSimulated = true,
    autoNucIntervalSeconds = DEMO_NUC_SECONDS,
    highGainRange = -20.0..150.0, lowGainRange = 0.0..550.0,
    factoryRawToCelsius = { raw, _ -> raw / 64.0 - 273.15 },
)

/**
 * Simulated 256x192 thermal scene (PCB-like board with pulsing components, a moving hot spot and a moving
 * cold spot). Emits exactly one newly simulated frame every 40 ms (25 Hz) on an absolute monotonic
 * schedule: no interpolation, no duplicated frames. Also simulates the ~90 s mechanical NUC pause.
 */
class DemoCameraDriver : ThermalCameraDriver {
    override val profile = DemoProfile
    private val w = profile.width
    private val h = profile.height
    private val periodMs = profile.frameIntervalMs
    private val clock = TimeSource.Monotonic
    private var epoch = clock.markNow()
    private var tick = 0L
    private var serial = 0L
    private var gain = GainMode.HIGH
    private var shutterRequested = false
    private val nucEveryFrames = DEMO_NUC_SECONDS.toLong() * DEMO_FPS
    private val base = FloatArray(w * h)

    override suspend fun open() {
        epoch = clock.markNow(); tick = 0
        // Static scene: ambient gradient + warm board + fixed components.
        for (y in 0 until h) for (x in 0 until w) {
            var t = 23.0 + 1.5 * (x.toDouble() / w) - 0.8 * (y.toDouble() / h)
            if (x in 28..228 && y in 24..168) t += 7.5 // board
            for (c in COMPONENTS) {
                val dx = x - c.x; val dy = y - c.y
                t += c.peak * exp(-(dx * dx + dy * dy) / (2 * c.sigma * c.sigma))
            }
            base[y * w + x] = t.toFloat()
        }
    }

    override suspend fun readFrame(): ThermalFrame? {
        if (shutterRequested || (tick > 0 && tick % nucEveryFrames == 0L)) {
            shutterRequested = false
            delay(DEMO_NUC_HOLD_MS) // genuine frames pause during the shutter cycle; last frame stays on screen
            epoch = clock.markNow(); tick = 1
        }
        // Absolute schedule: frame n is due at epoch + n * 40 ms. If we fell behind, re-anchor instead of bursting.
        val due = epoch + (tick * periodMs).milliseconds
        val wait = -due.elapsedNow()
        if (wait.isPositive()) delay(wait) else if (wait < (-periodMs).milliseconds) { epoch = clock.markNow(); tick = 0 }
        val frame = render(tick)
        tick++
        return frame
    }

    private fun render(n: Long): ThermalFrame {
        val t = n / DEMO_FPS.toDouble()
        val raw = IntArray(w * h)
        // Moving hot spot (soldering iron tip) and cold spot (ice cube), Lissajous paths.
        val hx = w / 2 + 80 * sin(t * 0.45); val hy = h / 2 + 55 * cos(t * 0.31 + 1.0)
        val cx = w / 2 + 85 * cos(t * 0.27 + 2.0); val cy = h / 2 + 50 * sin(t * 0.39)
        val pulse = 0.6 + 0.4 * sin(2 * PI * t / 4.0)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                var temp = base[i].toDouble()
                val dhx = x - hx; val dhy = y - hy
                val dh = dhx * dhx + dhy * dhy
                if (dh < 1600) temp += 55.0 * exp(-dh / (2 * 7.0 * 7.0))
                val dcx = x - cx; val dcy = y - cy
                val dc = dcx * dcx + dcy * dcy
                if (dc < 2500) temp -= 20.0 * exp(-dc / (2 * 9.0 * 9.0))
                if (x in 100..130 && y in 70..100) temp += 6.0 * pulse // pulsing chip
                temp += noise(i, n) * 0.06 // sensor NETD-like noise, deterministic per frame
                raw[i] = ((temp + 273.15) * 64.0).toInt()
            }
        }
        return ThermalFrame(profile, gain, raw, serial++)
    }

    private fun noise(i: Int, n: Long): Double {
        var v = (i * 374761393L) xor (n * 668265263L)
        v = (v xor (v ushr 13)) * 1274126177L
        v = v xor (v ushr 16)
        return ((v and 0xFFFF).toDouble() / 32768.0) - 1.0
    }

    override suspend fun setGain(gain: GainMode) { this.gain = gain }
    override suspend fun triggerShutter() { shutterRequested = true }
    override fun close() {}

    private class Component(val x: Int, val y: Int, val sigma: Double, val peak: Double)
    private companion object {
        val COMPONENTS = listOf(
            Component(60, 50, 6.0, 14.0), Component(190, 60, 5.0, 20.0), Component(70, 140, 9.0, 9.0),
            Component(180, 135, 4.0, 26.0), Component(145, 100, 3.5, 17.0),
        )
    }
}
