package com.openir.diag

import com.openir.platform.DIAGNOSTICS_LOGS_PATH
import com.openir.platform.FolderCaseMigration
import java.awt.Desktop
import java.io.File

/** Desktop diagnostic reports: `Diagnostics/Logs` inside the user's save folder when set, otherwise `~/Pictures/OpenIR`. */
class DesktopLogStore(private val customFolder: () -> String?) : ReportStore {
    private fun root(): File {
        val custom = customFolder()?.takeIf { it.isNotBlank() }
        return if (custom != null) File(custom) else File(System.getProperty("user.home"), "Pictures/OpenIR")
    }
    private fun dir(): File = File(root(), DIAGNOSTICS_LOGS_PATH)
    /** `OpenIR_Log_*.txt` files written by older versions into the logs root. */
    private fun isOldTextLog(n: String) = n.startsWith("OpenIR_Log_") && n.endsWith(".txt")

    // ---- ReportStore: reports live in Logs/Manual, Logs/Background, and Logs/Crashes; older ones may sit in the Logs/ root ----
    private fun fileOf(r: SavedReport) = File(if (r.legacy) dir() else File(dir(), r.category.dir), r.fileName)

    override fun describeReportLocation() = dir().path

    override fun prepareFolders() {
        FolderCaseMigration.migrateRoot(root())
        runCatching { ReportCategory.entries.forEach { File(dir(), it.dir).mkdirs() } }
    }

    override fun clearReports(): Int {
        val n = listReports().count { deleteReport(it) } +
            (runCatching { dir().listFiles()?.filter { it.isFile && isOldTextLog(it.name) }?.count { it.delete() } }.getOrNull() ?: 0)
        prepareFolders()
        return n
    }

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
