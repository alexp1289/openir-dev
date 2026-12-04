package com.openirstudio.diag

import com.openirstudio.platform.DIAGNOSTICS_LOGS_PATH
import java.awt.Desktop
import java.io.File

/** Desktop log files: `diagnostics/logs` inside the user's save folder when set, otherwise `~/Pictures/OpenIR`. */
class DesktopLogStore(private val customFolder: () -> String?) : LogStore, ReportStore {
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

    // ---- ReportStore: openir-log-*.md / openir-crash-*.md live beside the text logs ----
    override fun describeReportLocation() = dir().path
    override fun appendReport(fileName: String, text: String): Boolean = DiagnosticReports.isReport(fileName) && append(fileName, text)
    override fun listReports(): List<String> =
        runCatching { dir().list()?.filter(DiagnosticReports::isReport)?.sorted() }.getOrNull() ?: emptyList()
    override fun readReport(fileName: String): String? =
        runCatching { File(dir(), fileName).takeIf { DiagnosticReports.isReport(fileName) && it.isFile }?.readText(Charsets.UTF_8) }.getOrNull()
    override fun deleteReport(fileName: String): Boolean =
        runCatching { DiagnosticReports.isReport(fileName) && File(dir(), fileName).delete() }.getOrDefault(false)
    override fun shareReport(fileName: String, subject: String): String? = share(fileName, subject)
}
