package com.openir.device.thermalmaster

import com.openir.device.CameraDeviceProfile
import com.openir.device.ThermalCameraDriver
import com.openir.device.ThermalCameraDriverFactory
import com.openir.device.UsbConnection
import com.openir.device.thermalmaster.p1.ThermalMasterP1
import com.openir.device.thermalmaster.p3.ThermalMasterP3

/** Thermal Master brand entry registered in `CameraDriverRegistry.Default`; delegates each profile to its own model package. */
object ThermalMasterDriverFactory : ThermalCameraDriverFactory {
    private val models: List<ThermalMasterModel> = listOf(ThermalMasterP3, ThermalMasterP1)

    override val id = "thermalmaster"
    override val profiles = models.map { it.profile }
    override fun create(connection: UsbConnection, profile: CameraDeviceProfile): ThermalCameraDriver =
        (models.firstOrNull { it.profile.id == profile.id } ?: error("Unknown Thermal Master model ${profile.id}")).createDriver(connection)
}
