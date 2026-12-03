package com.openirstudio.diag

import com.openirstudio.platform.DIAGNOSTICS_LOGS_PATH
import java.awt.Desktop
import java.io.File

/** Desktop log files: `diagnostics/logs` inside the user's save folder when set, otherwise `~/Pictures/OpenIR`. */
class DesktopLogStore(private val customFolder: () -> String?) : LogStore {
    private fun dir(): File {
        val custom = customFolder()?.takeIf { it.isNotBlank() }
        return File(if (custom != null) File(custom) else File(System.getProperty("user.home"), "Pictures/OpenIR"), DIAGNOSTICS_LOGS_PATH)
    }
    private fun isLog(n: String) = n.startsWith("OpenIR_Log_") && n.endsWith(".txt")

    override fun describeLocation() = dir().path

    override fun append(fileName: String, text: String): Boolean = runCatching {
        val d = dir().also { it.mkdirs() }
        File(d, fileName).appendText(text, Charsets.UTF_8)
        true
    }.getOrDefault(false)

    override fun listLogs(): List<String> =
        runCatching { dir().list()?.filter(::isLog)?.sorted() }.getOrNull() ?: emptyList()

    override fun delete(fileName: String): Boolean = runCatching { isLog(fileName) && File(dir(), fileName).delete() }.getOrDefault(false)

    override fun share(fileName: String, subject: String): String? {
        val d = dir().also { it.mkdirs() }
        runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) Desktop.getDesktop().open(d)
            else ProcessBuilder("xdg-open", d.path).start()
        }
        return "Log file: ${File(d, fileName).path}. Attach it to your report."
    }
}
