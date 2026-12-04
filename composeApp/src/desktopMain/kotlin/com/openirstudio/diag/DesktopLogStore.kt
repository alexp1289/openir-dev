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

    // ---- ReportStore: reports live in logs/manual, logs/background and logs/crashes; older ones may sit in the logs/ root ----
    private fun fileOf(r: SavedReport) = File(if (r.legacy) dir() else File(dir(), r.category.dir), r.fileName)

    override fun describeReportLocation() = dir().path

    override fun appendReport(category: ReportCategory, fileName: String, text: String): Boolean = runCatching {
        if (!DiagnosticReports.isReport(fileName)) return false
        val d = File(dir(), category.dir)
        check(d.isDirectory || d.mkdirs()) { "Cannot create ${d.path}" }
        File(d, fileName).appendText(text, Charsets.UTF_8)
        true
    }.getOrDefault(false)

    override fun listReports(): List<SavedReport> = runCatching {
        val root = dir()
        buildList {
            for (c in ReportCategory.entries) File(root, c.dir).list()?.filter(DiagnosticReports::isReport)?.forEach { add(SavedReport(c, it)) }
            root.list()?.filter { DiagnosticReports.isReport(it) && File(root, it).isFile }?.forEach { add(SavedReport(DiagnosticReports.legacyCategory(it), it, legacy = true)) }
        }
    }.getOrDefault(emptyList())

    override fun readReport(report: SavedReport): String? =
        runCatching { fileOf(report).takeIf { DiagnosticReports.isReport(report.fileName) && it.isFile }?.readText(Charsets.UTF_8) }.getOrNull()

    override fun deleteReport(report: SavedReport): Boolean =
        runCatching { DiagnosticReports.isReport(report.fileName) && fileOf(report).delete() }.getOrDefault(false)

    override fun shareReport(report: SavedReport, subject: String): String? {
        val f = fileOf(report)
        val d = dir().also { it.mkdirs() }
        runCatching {
            val open = f.parentFile?.takeIf { it.isDirectory } ?: d
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) Desktop.getDesktop().open(open)
            else ProcessBuilder("xdg-open", open.path).start()
        }
        return "Log file: ${f.path}. Attach it to your report."
    }
}
