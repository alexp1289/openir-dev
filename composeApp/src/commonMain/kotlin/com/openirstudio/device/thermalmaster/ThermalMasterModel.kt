package com.openirstudio.device.thermalmaster

import com.openirstudio.device.CameraDeviceProfile
import com.openirstudio.device.ThermalCameraDriver
import com.openirstudio.device.UsbConnection

/**
 * One Thermal Master camera model. Each model lives in its own subpackage (`p3/`, `p1/`, later e.g. `p2pro/`) and owns its
 * profile and its driver entry point, so changing one model can never alter another. Add a model by creating its package
 * and listing it in [ThermalMasterDriverFactory.models].
 */
internal interface ThermalMasterModel {
    val profile: CameraDeviceProfile
    /** Always a fresh driver instance (no shared mutable state between plug-ins). */
    fun createDriver(connection: UsbConnection): ThermalCameraDriver
}
