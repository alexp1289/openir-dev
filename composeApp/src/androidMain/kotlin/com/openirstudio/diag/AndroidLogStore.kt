package com.openirstudio.diag

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.openirstudio.platform.DIAGNOSTICS_LOGS_PATH
import java.io.File
import java.io.FileOutputStream

/**
 * Log files live where exports go, inside a `diagnostics/logs` subfolder: the user-picked SAF folder, else the root `/OpenIR` folder (All Files Access),
 * else an app-specific `OpenIR` folder (no permission needed). Writes try each location in that order.
 */
class AndroidLogStore(context: Context, private val customLocation: () -> String?) : LogStore, ReportStore {
    private val context = context.applicationContext

    private fun isLog(n: String) = n.startsWith("OpenIR_Log_") && n.endsWith(".txt")

    private interface Dir {
        fun label(): String
        /** File names in [sub] (a folder relative to the logs root; empty = the root itself). */
        fun names(sub: String): List<String>
        fun append(sub: String, name: String, text: String): Boolean
        fun read(sub: String, name: String): ByteArray?
        fun delete(sub: String, name: String): Boolean
    }

    private inner class FileDir(private val dir: File) : Dir {
        override fun label() = dir.path
        private fun at(sub: String) = if (sub.isEmpty()) dir else File(dir, sub)
        override fun names(sub: String) = at(sub).list()?.toList() ?: emptyList()
        override fun append(sub: String, name: String, text: String): Boolean {
            val d = at(sub)
            check(d.isDirectory || d.mkdirs()) { "Cannot create ${d.path}" }
            FileOutputStream(File(d, name), true).use { it.write(text.encodeToByteArray()) }
            return true
        }
        override fun read(sub: String, name: String) = File(at(sub), name).takeIf { it.isFile }?.readBytes()
        override fun delete(sub: String, name: String) = File(at(sub), name).delete()
    }

    private inner class SafDir(private val tree: Uri) : Dir {
        private fun root() = DocumentFile.fromTreeUri(context, tree)?.takeIf { it.exists() && it.canWrite() }
        override fun label() = (runCatching { DocumentFile.fromTreeUri(context, tree)?.name }.getOrNull() ?: "chosen folder") + "/$DIAGNOSTICS_LOGS_PATH"
        /** The `diagnostics/logs[/sub]` folder of the chosen tree; created when [create] and missing. */
        private fun diag(sub: String, create: Boolean): DocumentFile? {
            val r = root() ?: return null
            var cur: DocumentFile = r
            for (seg in (DIAGNOSTICS_LOGS_PATH + if (sub.isEmpty()) "" else "/$sub").split('/')) {
                cur = cur.findFile(seg)?.takeIf { it.isDirectory } ?: (if (create) cur.createDirectory(seg) else null) ?: return null
            }
            return cur
        }
        override fun names(sub: String) = diag(sub, false)?.listFiles()?.filter { it.isFile }?.mapNotNull { it.name } ?: emptyList()
        override fun append(sub: String, name: String, text: String): Boolean {
            val r = diag(sub, true) ?: return false
            val f = r.findFile(name) ?: r.createFile(if (name.endsWith(".md")) "text/markdown" else "text/plain", name) ?: return false
            val out = context.contentResolver.openOutputStream(f.uri, "wa") ?: return false
            out.use { it.write(text.encodeToByteArray()) }
            return true
        }
        override fun read(sub: String, name: String): ByteArray? {
            val f = diag(sub, false)?.findFile(name) ?: return null
            return context.contentResolver.openInputStream(f.uri)?.use { it.readBytes() }
        }
        override fun delete(sub: String, name: String) = diag(sub, false)?.findFile(name)?.delete() == true
    }

    private fun hasAllFiles() = Environment.isExternalStorageManager()

    private fun dirs(): List<Dir> = buildList {
        customLocation()?.takeIf { it.isNotBlank() }?.let { add(SafDir(Uri.parse(it))) }
        if (hasAllFiles()) add(FileDir(File(File(Environment.getExternalStorageDirectory(), "OpenIR"), DIAGNOSTICS_LOGS_PATH)))
        add(FileDir(File(File(context.getExternalFilesDir(null) ?: context.filesDir, "OpenIR"), DIAGNOSTICS_LOGS_PATH)))
    }

    override fun describeLocation() = dirs().first().label()

    override fun append(fileName: String, text: String): Boolean =
        dirs().any { runCatching { it.append("", fileName, text) }.getOrDefault(false) }

    override fun listLogs(): List<String> =
        dirs().flatMap { runCatching { it.names("") }.getOrDefault(emptyList()) }.distinct().sorted().filter(::isLog)

    override fun delete(fileName: String): Boolean =
        isLog(fileName) && dirs().map { runCatching { it.delete("", fileName) }.getOrDefault(false) }.any { it }

    // ---- ReportStore: reports live in logs/manual, logs/background and logs/crashes; older ones may sit in the logs/ root ----
    override fun describeReportLocation(): String = describeLocation()

    override fun appendReport(category: ReportCategory, fileName: String, text: String): Boolean =
        DiagnosticReports.isReport(fileName) && dirs().any { runCatching { it.append(category.dir, fileName, text) }.getOrDefault(false) }

    override fun listReports(): List<SavedReport> = dirs().flatMap { d ->
        buildList {
            for (c in ReportCategory.entries) runCatching { d.names(c.dir) }.getOrDefault(emptyList()).filter(DiagnosticReports::isReport).forEach { add(SavedReport(c, it)) }
            runCatching { d.names("") }.getOrDefault(emptyList()).filter(DiagnosticReports::isReport).forEach { add(SavedReport(DiagnosticReports.legacyCategory(it), it, legacy = true)) }
        }
    }.distinct()

    override fun readReport(report: SavedReport): String? =
        if (!DiagnosticReports.isReport(report.fileName)) null
        else dirs().firstNotNullOfOrNull { runCatching { it.read(report.subDir, report.fileName) }.getOrNull() }?.decodeToString()

    override fun deleteReport(report: SavedReport): Boolean =
        DiagnosticReports.isReport(report.fileName) && dirs().map { runCatching { it.delete(report.subDir, report.fileName) }.getOrDefault(false) }.any { it }

    override fun shareReport(report: SavedReport, subject: String): String? {
        val data = readReport(report)?.encodeToByteArray() ?: return "Log file not found"
        return shareTextFile(context, report.fileName, data, subject)
    }

    override fun share(fileName: String, subject: String): String? {
        val data = dirs().firstNotNullOfOrNull { runCatching { it.read("", fileName) }.getOrNull() } ?: return "No log file to send yet"
        return shareTextFile(context, fileName, data, subject)
    }
}

/**
 * Opens the Android share sheet with [data] attached as [fileName]. A private copy is shared through FileProvider so it
 * works for any save location (SAF, /OpenIR, app storage). Returns an error message, or null on success.
 */
fun shareTextFile(context: Context, fileName: String, data: ByteArray, subject: String): String? = try {
    val shareDir = File(context.cacheDir, "share").also { it.mkdirs() }
    shareDir.listFiles()?.forEach { it.delete() }
    val copy = File(shareDir, fileName).also { it.writeBytes(data) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.logs", copy)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, subject).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
    null
} catch (e: Exception) {
    DiagnosticLogger.e("Diag", "Could not open share sheet", e)
    "Could not open the share sheet: ${e.message}"
}
