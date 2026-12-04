package com.openirstudio.device.thermalmaster

import com.openirstudio.device.*

object ThermalMasterDriverFactory : ThermalCameraDriverFactory {
    override val id = "thermalmaster"
    override val profiles = listOf(ThermalMasterProfiles.P3, ThermalMasterProfiles.P1)
    override fun create(connection: UsbConnection, profile: CameraDeviceProfile): ThermalCameraDriver = ThermalMasterDriver(connection, profile)
}
