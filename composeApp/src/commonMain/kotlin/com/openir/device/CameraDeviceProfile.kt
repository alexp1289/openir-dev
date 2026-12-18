package com.openir.device

enum class GainMode(val label: String) { HIGH("High Gain"), LOW("Low Gain") }

/**
 * Describes one camera model to the UI / analysis engine. The UI never hard-codes a sensor size,
 * frame rate, temperature range or radiometric equation: everything is read from the active profile.
 *
 * Concrete profiles (VID/PID, resolution, factory equation) live next to their driver, e.g.
 * the per-model objects in `device/thermalmaster/p3/` and `p1/`; this class stays vendor-neutral.
 */
class CameraDeviceProfile(
    val id: String,
    val displayName: String,
    val manufacturer: String,
    /** Human-readable name of the driver module that serves this camera. */
    val driverName: String,
    /** Wire protocol spoken by the driver (informational, shown in the camera details view). */
    val protocolName: String,
    val vendorId: Int,
    val productId: Int,
    val width: Int,
    val height: Int,
    val nativeFps: Int,
    val gainModes: List<GainMode>,
    /** Optional hardware features; shared code gates controls and commands on this, never on the camera model. */
    val capabilities: CameraCapabilities,
    val isSimulated: Boolean,
    /** Camera-initiated automatic NUC period, if the sensor does one on its own. */
    val autoNucIntervalSeconds: Int?,
    private val highGainRange: ClosedFloatingPointRange<Double>,
    private val lowGainRange: ClosedFloatingPointRange<Double>,
    /** Decoded factory radiometric equation (raw 16-bit word -> deg C), before any user calibration. */
    private val factoryRawToCelsius: (raw: Int, gain: GainMode) -> Double,
) {
    init {
        require(width > 0 && height > 0 && nativeFps > 0) { "Invalid sensor geometry for $id" }
        require(gainModes.isNotEmpty()) { "$id must declare at least one gain mode" }
        require(!capabilities.gainSwitching || gainModes.size > 1) { "$id claims gain switching with a single gain mode" }
    }

    val frameIntervalMs: Long get() = 1000L / nativeFps
    val pixelCount: Int get() = width * height
    /** Exact sensor aspect ratio (width : height). */
    val aspectRatio: Float get() = width.toFloat() / height

    fun rangeCelsius(gain: GainMode) = if (gain == GainMode.HIGH) highGainRange else lowGainRange

    fun rawToCelsius(raw: Int, gain: GainMode): Double = factoryRawToCelsius(raw, gain)

    /**
     * Same camera with width and height swapped: the profile of a frame the core has rotated by 90 / 270 degrees.
     * The id, ranges and equation are unchanged, so calibration and settings stay keyed to the real camera.
     */
    fun transposed(): CameraDeviceProfile = CameraDeviceProfile(
        id, displayName, manufacturer, driverName, protocolName, vendorId, productId, height, width, nativeFps,
        gainModes, capabilities, isSimulated, autoNucIntervalSeconds, highGainRange, lowGainRange, factoryRawToCelsius,
    )
}

/**
 * The driver-to-core boundary: one genuine sensor frame in the sensor's native pixel grid.
 *
 * Everything vendor-specific (packet framing, endianness, word unpacking, the factory raw -> deg C equation) happens inside the
 * camera's driver module. The core only sees [raw] (the unscaled native 16-bit radiometric matrix, row-major, width*height, treated
 * as opaque monotonic sensor counts) and [celsius], the same matrix converted by the profile's own factory equation.
 *
 * **A published frame is immutable.** Nothing may write to [raw] after the frame leaves the driver: every driver, the orientation
 * step, and the denoiser allocate a fresh array per frame, and playback frames each own theirs. Background readers (the histogram
 * worker today, ROI workers later) rely on this to read [raw] without copying or locking, and the frame-keyed caches compare it by
 * identity. Do not pool or reuse these arrays to save allocations unless every reader is changed to copy first
 * (`FrameImmutabilityTest` guards the current behavior).
 */
class ThermalFrame(
    val profile: CameraDeviceProfile,
    val gain: GainMode,
    val raw: IntArray,
    val serial: Long,
    /** What the camera itself reported alongside this frame (shutter / NUC state, sun-protect flags); null when it reports nothing. */
    val hardware: FrameHardwareStatus? = null,
) {
    /** Factory-calibrated temperature of every pixel in deg C (before any user calibration), same layout as [raw]. */
    val celsius: FloatArray by lazy(LazyThreadSafetyMode.NONE) { FloatArray(raw.size) { profile.rawToCelsius(raw[it], gain).toFloat() } }
}
