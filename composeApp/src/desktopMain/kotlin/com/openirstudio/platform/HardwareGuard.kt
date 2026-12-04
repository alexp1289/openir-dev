package com.openirstudio.platform

import com.openirstudio.diag.DiagnosticLogger
import org.jetbrains.skiko.GraphicsApi
import java.awt.GraphicsEnvironment
import javax.swing.JOptionPane
import kotlin.system.exitProcess

/**
 * Enforces 64-bit execution and hardware-accelerated rendering. There is intentionally no software fallback:
 * the app refuses to run rather than draw the thermal view on the CPU.
 */
object HardwareGuard {
    private const val REQUIREMENT =
        "OpenIR requires a 64-bit operating system with hardware GPU acceleration (Direct3D on Windows, OpenGL on Linux). " +
            "Software rendering and 32-bit systems are not supported."

    fun is64Bit(arch: String = System.getProperty("os.arch").orEmpty()): Boolean =
        arch.contains("64") || arch.contains("aarch64", ignoreCase = true)

    fun isHardware(api: GraphicsApi): Boolean =
        api == GraphicsApi.DIRECT3D || api == GraphicsApi.OPENGL || api == GraphicsApi.METAL

    /** Call first in `main()`, before any Compose/Skiko class is touched. */
    fun configureBeforeUi() {
        System.setProperty("skiko.fallbackToSoftware", "false")
        if (!is64Bit()) fail("This is a ${System.getProperty("os.arch")} (non-64-bit) Java runtime.")
    }

    /** Call once the window's render layer exists. Fails fast when the active API is software or unknown. */
    fun verifyRenderApi(api: GraphicsApi) {
        DiagnosticLogger.i("Render", "Active graphics API: $api, os.arch=${System.getProperty("os.arch")}, 64-bit=${is64Bit()}")
        if (!isHardware(api)) fail("The active render API is $api (hardware Direct3D/OpenGL is required).")
    }

    fun fail(detail: String, cause: Throwable? = null): Nothing {
        runCatching { DiagnosticLogger.e("Render", "Startup refused: $detail", cause) }
        System.err.println("OpenIR cannot start: $detail\n$REQUIREMENT")
        if (!GraphicsEnvironment.isHeadless()) {
            runCatching {
                JOptionPane.showMessageDialog(null, "$detail\n\n$REQUIREMENT", "OpenIR cannot start", JOptionPane.ERROR_MESSAGE)
            }
        }
        exitProcess(1)
    }
}
