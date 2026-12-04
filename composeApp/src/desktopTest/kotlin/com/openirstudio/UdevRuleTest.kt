package com.openirstudio

import com.openirstudio.device.CameraDriverRegistry
import com.openirstudio.platform.LinuxUsbAccess
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class UdevRuleTest {
    private fun hex4(v: Int) = v.toString(16).padStart(4, '0')

    @Test fun generatedRuleCoversEveryRegisteredCamera() {
        for ((vid, pid) in CameraDriverRegistry.Default.usbIds)
            assertTrue("""ATTRS{idVendor}=="${hex4(vid)}", ATTRS{idProduct}=="${hex4(pid)}"""" in LinuxUsbAccess.rule, "missing ${hex4(vid)}:${hex4(pid)}")
    }

    /** Guards the packaged rules file against drifting from the registry (skipped when run outside the repo layout). */
    @Test fun packagedRuleFileMatchesRegistry() {
        val f = listOf("../packaging/linux/99-openir-studio.rules", "packaging/linux/99-openir-studio.rules").map(::File).firstOrNull { it.exists() } ?: return
        val text = f.readText()
        for ((vid, pid) in CameraDriverRegistry.Default.usbIds)
            assertTrue("""ATTRS{idVendor}=="${hex4(vid)}", ATTRS{idProduct}=="${hex4(pid)}"""" in text, "packaging rule missing ${hex4(vid)}:${hex4(pid)}")
    }
}
