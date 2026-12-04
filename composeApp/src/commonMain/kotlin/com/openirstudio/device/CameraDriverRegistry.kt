package com.openirstudio.device

import com.openirstudio.device.thermalmaster.ThermalMasterDriverFactory

/**
 * One camera family. Registering a factory in [CameraDriverRegistry] is the *only* step needed to make
 * OpenIR recognise, open and describe a new camera: shared code never names a concrete driver or VID/PID.
 */
interface ThermalCameraDriverFactory {
    /** Stable id of the driver module (e.g. `thermalmaster`). */
    val id: String
    /** Every camera model this driver serves, each with its own native resolution and capabilities. */
    val profiles: List<CameraDeviceProfile>
    /** Builds a driver bound to an opened USB [connection]; [profile] is one of [profiles]. */
    fun create(connection: UsbConnection, profile: CameraDeviceProfile): ThermalCameraDriver
}

/** Registry of supported camera drivers; resolves a USB VID/PID to the driver and profile that serve it. */
class CameraDriverRegistry(val factories: List<ThermalCameraDriverFactory>) {
    /** All supported camera profiles, in registration order. */
    val profiles: List<CameraDeviceProfile> get() = factories.flatMap { it.profiles }

    /** Distinct manufacturers of real (non-simulated) cameras, in registration order. */
    val manufacturers: List<String> get() = profiles.filter { !it.isSimulated }.map { it.manufacturer }.distinct()

    /** Real (non-simulated) camera models made by [manufacturer], in registration order. */
    fun modelsOf(manufacturer: String): List<CameraDeviceProfile> = profiles.filter { !it.isSimulated && it.manufacturer == manufacturer }

    /** Distinct VID/PID pairs of every supported camera (udev rules, Windows driver binding, device filters). */
    val usbIds: List<Pair<Int, Int>> get() = profiles.map { it.vendorId to it.productId }.distinct()

    fun profileFor(vendorId: Int, productId: Int): CameraDeviceProfile? =
        profiles.firstOrNull { it.vendorId == vendorId && it.productId == productId }

    fun factoryFor(profile: CameraDeviceProfile): ThermalCameraDriverFactory? =
        factories.firstOrNull { f -> f.profiles.any { it.id == profile.id } }

    /** Creates a fresh driver for [profile]; every plug-in / swap gets a new instance with no shared state. */
    fun createDriver(profile: CameraDeviceProfile, connection: UsbConnection): ThermalCameraDriver =
        (factoryFor(profile) ?: error("No driver registered for ${profile.id}")).create(connection, profile)

    companion object {
        /** The registry used by the app. Add new camera drivers here and nowhere else. */
        val Default = CameraDriverRegistry(listOf(ThermalMasterDriverFactory))
    }
}
