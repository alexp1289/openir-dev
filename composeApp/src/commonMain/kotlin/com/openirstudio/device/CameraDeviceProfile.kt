package com.openirstudio.device

import com.openirstudio.protocol.ThermalMasterProtocol as P

enum class GainMode(val label: String) { HIGH("High Gain"), LOW("Low Gain") }

/**
 * Describes one camera model to the UI / analysis engine. The UI never hard-codes a sensor size,
 * frame rate or temperature range: everything is read from the active profile.
 */
class CameraDeviceProfile(
    val id: String,
    val displayName: String,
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
) {
    val frameIntervalMs: Long get() = 1000L / nativeFps
    val pixelCount: Int get() = width * height

    fun rangeCelsius(gain: GainMode) = if (gain == GainMode.HIGH) highGainRange else lowGainRange

    /** Decoded factory radiometric equation (raw 16-bit word -> deg C), before any user calibration. */
    fun rawToCelsius(raw: Int, @Suppress("UNUSED_PARAMETER") gain: GainMode): Double = P.rawToCelsius(raw)

    companion object {
        val ThermalMasterP3 = CameraDeviceProfile(
            id = "thermalmaster-p3", displayName = "Thermal Master P3",
            vendorId = P.VENDOR_ID, productId = P.PRODUCT_ID_P3,
            width = 256, height = 192, nativeFps = P.NATIVE_FPS,
            gainModes = listOf(GainMode.HIGH, GainMode.LOW), supportsShutter = true, isSimulated = false,
            autoNucIntervalSeconds = P.AUTO_NUC_INTERVAL_SECONDS,
            highGainRange = P.HIGH_GAIN_MIN_C..P.HIGH_GAIN_MAX_C, lowGainRange = P.LOW_GAIN_MIN_C..P.LOW_GAIN_MAX_C,
        )
        val ThermalMasterP1 = CameraDeviceProfile(
            id = "thermalmaster-p1", displayName = "Thermal Master P1",
            vendorId = P.VENDOR_ID, productId = P.PRODUCT_ID_P1,
            width = 160, height = 120, nativeFps = P.NATIVE_FPS,
            gainModes = listOf(GainMode.HIGH, GainMode.LOW), supportsShutter = true, isSimulated = false,
            autoNucIntervalSeconds = P.AUTO_NUC_INTERVAL_SECONDS,
            highGainRange = P.HIGH_GAIN_MIN_C..P.HIGH_GAIN_MAX_C, lowGainRange = P.LOW_GAIN_MIN_C..P.LOW_GAIN_MAX_C,
        )
        /** Synthetic camera used automatically whenever no hardware is attached. Mirrors the P3 geometry. */
        val Demo = CameraDeviceProfile(
            id = "demo", displayName = "Demo Mode (simulated)",
            vendorId = 0, productId = 0,
            width = 256, height = 192, nativeFps = P.NATIVE_FPS,
            gainModes = listOf(GainMode.HIGH, GainMode.LOW), supportsShutter = true, isSimulated = true,
            autoNucIntervalSeconds = P.AUTO_NUC_INTERVAL_SECONDS,
            highGainRange = P.HIGH_GAIN_MIN_C..P.HIGH_GAIN_MAX_C, lowGainRange = P.LOW_GAIN_MIN_C..P.LOW_GAIN_MAX_C,
        )
    }
}

/** One genuine sensor frame. [raw] is the unscaled native 16-bit radiometric matrix (row-major, width*height). */
class ThermalFrame(
    val profile: CameraDeviceProfile,
    val gain: GainMode,
    val raw: IntArray,
    val serial: Long,
)
