package com.openirstudio.platform

import com.openirstudio.device.CameraDriverRegistry
import com.openirstudio.diag.DiagnosticLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** One-time Linux USB permission setup: installs a udev rule via `pkexec` (native graphical password prompt). */
object LinuxUsbAccess : UsbAccessHelper {
    const val RULE_FILE = "/etc/udev/rules.d/99-openir-thermal.rules"

    /** Generated from the camera driver registry, so a newly registered camera gets USB access automatically. */
    override val rule = buildString {
        appendLine("# OpenIR: allow non-root access to supported thermal cameras")
        CameraDriverRegistry.Default.usbIds.forEach { (vid, pid) ->
            appendLine("SUBSYSTEM==\"usb\", ATTRS{idVendor}==\"${hex4(vid)}\", ATTRS{idProduct}==\"${hex4(pid)}\", MODE=\"0666\"")
        }
    }

    private fun hex4(v: Int) = v.toString(16).padStart(4, '0')

    private const val RELOAD = "udevadm control --reload-rules && udevadm trigger"

    override val manualCommand = "sudo tee $RULE_FILE > /dev/null <<'EOF'\n${rule}EOF\nsudo sh -c '$RELOAD'"

    /** Script run as root by pkexec: write the rule, then reload + re-trigger udev so it applies without a reboot. */
    internal val rootScript = "cat > $RULE_FILE <<'EOF'\n${rule}EOF\n$RELOAD"

    override suspend fun grant(): String? = withContext(Dispatchers.IO) {
        try {
            val p = ProcessBuilder("pkexec", "sh", "-c", rootScript).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            if (!p.waitFor(120, TimeUnit.SECONDS)) { p.destroyForcibly(); return@withContext "Timed out waiting for the password prompt." }
            when (val code = p.exitValue()) {
                0 -> { DiagnosticLogger.i("USB", "Installed $RULE_FILE via pkexec"); null }
                126 -> "Permission request was cancelled."
                else -> { DiagnosticLogger.w("USB", "pkexec failed (exit $code): $out"); "Could not set up USB access automatically (pkexec exit code $code)." }
            }
        } catch (e: java.io.IOException) {
            DiagnosticLogger.w("USB", "pkexec unavailable", e)
            "The graphical password prompt (pkexec) is not available on this system."
        }
    }
}
