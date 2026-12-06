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
        factoryRawToCelsius = { raw, _ -> P.rawToCelsius(raw) },
    )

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
