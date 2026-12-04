package com.openirstudio.device.thermalmaster

import com.openirstudio.device.CameraDeviceProfile
import com.openirstudio.device.ThermalCameraDriver
import com.openirstudio.device.ThermalCameraDriverFactory
import com.openirstudio.device.UsbConnection
import com.openirstudio.device.thermalmaster.p1.ThermalMasterP1
import com.openirstudio.device.thermalmaster.p3.ThermalMasterP3

/** Thermal Master brand entry registered in `CameraDriverRegistry.Default`; delegates each profile to its own model package. */
object ThermalMasterDriverFactory : ThermalCameraDriverFactory {
    private val models: List<ThermalMasterModel> = listOf(ThermalMasterP3, ThermalMasterP1)

    override val id = "thermalmaster"
    override val profiles = models.map { it.profile }
    override fun create(connection: UsbConnection, profile: CameraDeviceProfile): ThermalCameraDriver =
        (models.firstOrNull { it.profile.id == profile.id } ?: error("Unknown Thermal Master model ${profile.id}")).createDriver(connection)
}
