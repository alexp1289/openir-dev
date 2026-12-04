package com.openirstudio.device

enum class GainMode(val label: String) { HIGH("High Gain"), LOW("Low Gain") }

/**
 * Describes one camera model to the UI / analysis engine. The UI never hard-codes a sensor size,
 * frame rate, temperature range or radiometric equation: everything is read from the active profile.
 *
 * Concrete profiles (VID/PID, resolution, factory equation) live next to their driver, e.g.
 * `ThermalMasterProfiles` in `ThermalMasterDriver.kt`; this class stays vendor-neutral.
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
    val supportsShutter: Boolean,
    val isSimulated: Boolean,
    /** Camera-initiated automatic NUC period, if the sensor does one on its own. */
    val autoNucIntervalSeconds: Int?,
    private val highGainRange: ClosedFloatingPointRange<Double>,
    private val lowGainRange: ClosedFloatingPointRange<Double>,
    /** Decoded factory radiometric equation (raw 16-bit word -> deg C), before any user calibration. */
    private val factoryRawToCelsius: (raw: Int, gain: GainMode) -> Double,
) {
    init { require(width > 0 && height > 0 && nativeFps > 0) { "Invalid sensor geometry for $id" } }

    val frameIntervalMs: Long get() = 1000L / nativeFps
    val pixelCount: Int get() = width * height
    /** Exact sensor aspect ratio (width : height). */
    val aspectRatio: Float get() = width.toFloat() / height

    fun rangeCelsius(gain: GainMode) = if (gain == GainMode.HIGH) highGainRange else lowGainRange

    fun rawToCelsius(raw: Int, gain: GainMode): Double = factoryRawToCelsius(raw, gain)
}

/** One genuine sensor frame. [raw] is the unscaled native 16-bit radiometric matrix (row-major, width*height). */
class ThermalFrame(
    val profile: CameraDeviceProfile,
    val gain: GainMode,
    val raw: IntArray,
    val serial: Long,
)
