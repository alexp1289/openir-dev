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
     * PROVISIONAL empirical LOW-gain curve (matrix raw -> degC), fitted to settled sweeps of a physical P3 (fw P30-1A00800061):
     * night sky 14520 = -22 C, freezer 14800 = -18 C, fridge 15050 = 3 C, interior wall 15296 = 20 C, face (indoors) 15500 = 34.5 C (the
     * outdoor face reading 15416 was lower because of the cold surroundings). In LOW gain the raw is NOT `u16 / 64 - 273.15` (that is HIGH gain only). Piecewise-linear, hence
     * strictly increasing. Beyond the outer anchors the curve continues at [LOW_GAIN_EXTENSION_COUNTS_PER_K] (the typical 12-15
     * counts/K seen between the middle anchors) and is clamped to [-273.15, 550] C. The vendor derives this from a flash-resident
     * 8192-entry NUC_T table that is not read yet; replace these anchors with it when it is. The anchor temperatures are scene
     * estimates (the sky's radiometric temperature is lower than the air's), so treat the cold end as approximate.
     */
    internal val LOW_GAIN_RAW = intArrayOf(14520, 14800, 15050, 15296, 15500)
    internal val LOW_GAIN_C = doubleArrayOf(-22.0, -18.0, 3.0, 20.0, 34.5)
    internal const val LOW_GAIN_EXTENSION_COUNTS_PER_K = 13.5

    internal fun lowGainCelsius(raw: Int): Double {
        val n = LOW_GAIN_RAW.size
        val t = when {
            raw <= LOW_GAIN_RAW[0] -> LOW_GAIN_C[0] + (raw - LOW_GAIN_RAW[0]) / LOW_GAIN_EXTENSION_COUNTS_PER_K
            raw >= LOW_GAIN_RAW[n - 1] -> LOW_GAIN_C[n - 1] + (raw - LOW_GAIN_RAW[n - 1]) / LOW_GAIN_EXTENSION_COUNTS_PER_K
            else -> {
                val i = (0 until n - 1).first { raw < LOW_GAIN_RAW[it + 1] }
                LOW_GAIN_C[i] + (raw - LOW_GAIN_RAW[i]) * (LOW_GAIN_C[i + 1] - LOW_GAIN_C[i]) / (LOW_GAIN_RAW[i + 1] - LOW_GAIN_RAW[i])
            }
        }
        return t.coerceIn(-273.15, P.LOW_GAIN_MAX_C)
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
    features: ThermalMasterFeatures = DEFAULT_FEATURES,
) : ThermalMasterBulkDriver(connection, ThermalMasterP3.profile, features, clockMs, sleep) {
    companion object {
        /** A P3 (fw P30-1A00800061, revision 00.00.02.18) answers 0x1010/0x91 and 0x1010/0x94 with command status 0x04, so they are never sent. */
        val DEFAULT_FEATURES = ThermalMasterFeatures(
            statusPolling = true, identityRegisters = true, telemetry = true, hardwareNuc = true, statusReads = true,
            readDeviceTemp = false, readVtempKn = false, stallShutterPolling = true, gainQuietMs = com.openir.device.thermalmaster.ThermalMasterProtocol.GAIN_QUIET_MS,
        )
    }
}
