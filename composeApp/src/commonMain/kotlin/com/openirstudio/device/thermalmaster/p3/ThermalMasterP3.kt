package com.openirstudio.device.thermalmaster.p3

import com.openirstudio.device.CameraCapabilities
import com.openirstudio.device.CameraDeviceProfile
import com.openirstudio.device.GainMode
import com.openirstudio.device.ThermalCameraDriver
import com.openirstudio.device.UsbConnection
import com.openirstudio.device.thermalmaster.ThermalMasterBulkDriver
import com.openirstudio.device.thermalmaster.ThermalMasterModel
import com.openirstudio.device.thermalmaster.ThermalMasterProtocol as P

/** Thermal Master P3 (0x45A2, 256x192): this model's profile and driver entry point. Edits here never affect other models. */
object ThermalMasterP3 : ThermalMasterModel {
    const val PRODUCT_ID = 0x45A2

    override val profile = CameraDeviceProfile(
        id = "thermalmaster-p3", displayName = "Thermal Master P3", manufacturer = "Thermal Master",
        driverName = "Thermal Master driver", protocolName = "Raw radiometric USB stream (vendor control + bulk)",
        vendorId = P.VENDOR_ID, productId = PRODUCT_ID, width = 256, height = 192, nativeFps = P.NATIVE_FPS,
        gainModes = listOf(GainMode.HIGH, GainMode.LOW), capabilities = CameraCapabilities(manualShutter = true, gainSwitching = true), isSimulated = false,
        autoNucIntervalSeconds = P.AUTO_NUC_INTERVAL_SECONDS,
        highGainRange = P.HIGH_GAIN_MIN_C..P.HIGH_GAIN_MAX_C, lowGainRange = P.LOW_GAIN_MIN_C..P.LOW_GAIN_MAX_C,
        factoryRawToCelsius = { raw, _ -> P.rawToCelsius(raw) },
    )

    override fun createDriver(connection: UsbConnection): ThermalCameraDriver = ThermalMasterP3Driver(connection)
}

internal class ThermalMasterP3Driver(connection: UsbConnection) : ThermalMasterBulkDriver(connection, ThermalMasterP3.profile)
