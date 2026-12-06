package com.openir.device.thermalmaster.p3

import com.openir.device.CameraCapabilities
import com.openir.device.CameraDeviceProfile
import com.openir.device.GainMode
import com.openir.device.ThermalCameraDriver
import com.openir.device.UsbConnection
import com.openir.device.thermalmaster.ThermalMasterBulkDriver
import com.openir.device.thermalmaster.ThermalMasterFeatures
import com.openir.device.thermalmaster.ThermalMasterModel
import com.openir.device.thermalmaster.ThermalMasterProtocol as P

/** Thermal Master P3 (0x45A2, 256x192): this model's profile and driver entry point. Edits here never affect other models. */
object ThermalMasterP3 : ThermalMasterModel {
    const val PRODUCT_ID = 0x45A2

    override val profile = CameraDeviceProfile(
        id = "thermalmaster-p3", displayName = "Thermal Master P3", manufacturer = "Thermal Master",
        driverName = "Thermal Master driver", protocolName = "Raw radiometric USB stream (vendor control + bulk)",
        vendorId = P.VENDOR_ID, productId = PRODUCT_ID, width = 256, height = 192, nativeFps = P.NATIVE_FPS,
        gainModes = listOf(GainMode.HIGH, GainMode.LOW), capabilities = CameraCapabilities(manualShutter = true, gainSwitching = true, telemetry = true, hardwareNucState = true), isSimulated = false,
        autoNucIntervalSeconds = P.AUTO_NUC_INTERVAL_SECONDS,
        highGainRange = P.HIGH_GAIN_MIN_C..P.HIGH_GAIN_MAX_C, lowGainRange = P.LOW_GAIN_MIN_C..P.LOW_GAIN_MAX_C,
        factoryRawToCelsius = { raw, gain -> if (gain == GainMode.LOW) lowGainCelsius(raw) else P.rawToCelsius(raw) },
    )

    /**
     * PROVISIONAL empirical LOW-gain curve (matrix raw -> degC), fitted to one settled sweep of a physical P3 (fw P30-1A00800061):
     * freezer 14800 = -18 C, fridge 15050 = 3 C, interior wall 15350 = 20 C, face 22268 = 34.5 C. In LOW gain the raw is NOT
     * `u16 / 64 - 273.15` (that is HIGH gain only). Piecewise-linear, hence strictly increasing; outside the anchors the nearest
     * segment's slope is continued and the result is clamped to [-273.15, 550] C. The vendor derives this from a flash-resident
     * 8192-entry NUC_T table that is not read yet; replace these anchors with it when it is. Accuracy between the 20 C and 34.5 C
     * anchors is poor (one steep segment) until more mid-range points are measured.
     */
    internal val LOW_GAIN_RAW = intArrayOf(14800, 15050, 15350, 22268)
    internal val LOW_GAIN_C = doubleArrayOf(-18.0, 3.0, 20.0, 34.5)

    internal fun lowGainCelsius(raw: Int): Double {
        val n = LOW_GAIN_RAW.size
        val i = when { raw <= LOW_GAIN_RAW[1] -> 0; raw >= LOW_GAIN_RAW[n - 2] -> n - 2; else -> (1 until n - 2).first { raw < LOW_GAIN_RAW[it + 1] } }
        val slope = (LOW_GAIN_C[i + 1] - LOW_GAIN_C[i]) / (LOW_GAIN_RAW[i + 1] - LOW_GAIN_RAW[i])
        return (LOW_GAIN_C[i] + (raw - LOW_GAIN_RAW[i]) * slope).coerceIn(-273.15, P.LOW_GAIN_MAX_C)
    }

    override fun createDriver(connection: UsbConnection): ThermalCameraDriver = ThermalMasterP3Driver(connection)
}

/**
 * The P3 opts into every protocol feature: command status polling, identity registers (firmware / part / serial / sensor id),
 * housekeeping telemetry and the hardware-driven NUC hold. The P1 has not been verified with these and keeps the legacy behaviour.
 */
internal class ThermalMasterP3Driver(
    connection: UsbConnection,
    clockMs: (() -> Long)? = null,
    sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) : ThermalMasterBulkDriver(
    connection, ThermalMasterP3.profile,
    ThermalMasterFeatures(statusPolling = true, identityRegisters = true, telemetry = true, hardwareNuc = true, gainQuietMs = com.openir.device.thermalmaster.ThermalMasterProtocol.GAIN_QUIET_MS),
    clockMs, sleep,
)
