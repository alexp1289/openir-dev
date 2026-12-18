package com.openir.diag

import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.openir.platform.DIAGNOSTICS_LOGS_PATH
import com.openir.platform.DIAGNOSTICS_DIR
import com.openir.platform.FolderCaseMigration
import com.openir.platform.OPENIR_ROOT_DIR
import java.io.File
import java.io.FileOutputStream

/**
 * Log files live where exports go, inside a `Diagnostics/Logs` subfolder: the user-picked SAF folder, else the root `/OpenIR` folder (All Files Access),
 * else `Downloads/OpenIR/Diagnostics/Logs` (MediaStore, no permission; the exact same hierarchy as `/OpenIR`), else an app-specific `OpenIR` folder (no permission needed). Writes try each location in that order.
 */
class AndroidLogStore(context: Context, private val customLocation: () -> String?) : ReportStore {
    private val context = context.applicationContext

    /** `OpenIR_Log_*.txt` files written by older versions into the logs root. */
    private fun isOldTextLog(n: String) = n.startsWith("OpenIR_Log_") && n.endsWith(".txt")

    private interface Dir {
        fun label(): String
        /** File names in [sub] (a folder relative to the logs root; empty = the root itself). */
        fun names(sub: String): List<String>
        /** Creates the [sub] folder when missing. */
        fun ensure(sub: String)
        /** Renames folders older versions created in lowercase (`diagnostics/logs/manual`, …) to their current names. */
        fun migrateLegacyNames() {}
        fun append(sub: String, name: String, text: String): Boolean
        fun read(sub: String, name: String): ByteArray?
        fun delete(sub: String, name: String): Boolean
    }

    private inner class FileDir(private val dir: File) : Dir {
        override fun label() = dir.path
        private fun at(sub: String) = if (sub.isEmpty()) dir else File(dir, sub)
        override fun names(sub: String) = at(sub).list()?.toList() ?: emptyList()
        override fun ensure(sub: String) { val d = at(sub); check(d.isDirectory || d.mkdirs()) { "Cannot create ${d.path}" } }
        override fun append(sub: String, name: String, text: String): Boolean {
            ensure(sub)
            val d = at(sub)
            FileOutputStream(File(d, name), true).use { it.write(text.encodeToByteArray()) }
            return true
        }
        override fun read(sub: String, name: String) = File(at(sub), name).takeIf { it.isFile }?.readBytes()
        override fun delete(sub: String, name: String) = File(at(sub), name).delete()
    }

    private inner class SafDir(private val tree: Uri) : Dir {
        private fun root() = DocumentFile.fromTreeUri(context, tree)?.takeIf { it.exists() && it.canWrite() }
        override fun label() = (runCatching { DocumentFile.fromTreeUri(context, tree)?.name }.getOrNull() ?: "chosen folder") + "/$DIAGNOSTICS_LOGS_PATH"
        /** The `Diagnostics/Logs[/sub]` folder of the chosen tree; created when [create] and missing. */
        private fun diag(sub: String, create: Boolean): DocumentFile? {
            val r = root() ?: return null
            var cur: DocumentFile = r
            for (seg in (DIAGNOSTICS_LOGS_PATH + if (sub.isEmpty()) "" else "/$sub").split('/')) {
                cur = cur.findFile(seg)?.takeIf { it.isDirectory } ?: (if (create) cur.createDirectory(seg) else null) ?: return null
            }
            return cur
        }
        override fun names(sub: String) = diag(sub, false)?.listFiles()?.filter { it.isFile }?.mapNotNull { it.name } ?: emptyList()
        override fun ensure(sub: String) { diag(sub, true) }
        override fun migrateLegacyNames() {
            fun rename(parent: DocumentFile, old: String, new: String): DocumentFile? {
                val kids = parent.listFiles().filter { it.isDirectory }
                val child = kids.firstOrNull { it.name == old }
                if (child == null || old == new) return kids.firstOrNull { it.name == new }
                if (kids.any { it.name == new }) return null // both exist: leave the old one alone
                // Two steps so a case-only rename also works on case-insensitive volumes (FAT/exFAT cards).
                if (!child.renameTo(".openir-rename-${System.nanoTime()}")) return child
                return if (child.renameTo(new)) child else child.also { it.renameTo(old) }
            }
            val r = root() ?: return
            val d = rename(r, "diagnostics", DIAGNOSTICS_DIR) ?: return
            rename(d, "usb", "USB")
            val logs = rename(d, "logs", "Logs") ?: return
            rename(logs, "manual", "Manual"); rename(logs, "background", "Background"); rename(logs, "crashes", "Crashes")
        }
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

    /** `Downloads/OpenIR/Diagnostics/Logs[/sub]` through MediaStore.Downloads: the fallback root when All Files Access is declined. */
    private inner class DownloadsDir : Dir {
        private val collection: Uri get() = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        override fun label() = "Downloads/OpenIR/$DIAGNOSTICS_LOGS_PATH"
        private fun rel(sub: String) = "Download/OpenIR/$DIAGNOSTICS_LOGS_PATH" + (if (sub.isEmpty()) "" else "/$sub") + "/"
        private fun find(sub: String, name: String): Uri? =
            context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(name, rel(sub)), null)?.use { c ->
                if (c.moveToFirst()) ContentUris.withAppendedId(collection, c.getLong(0)) else null
            }
        override fun names(sub: String): List<String> =
            context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(rel(sub)), null)?.use { c ->
                buildList { while (c.moveToNext()) c.getString(0)?.let(::add) }
            } ?: emptyList()
        /** MediaStore creates the folder chain with the first file written into it. */
        override fun ensure(sub: String) {}
        override fun append(sub: String, name: String, text: String): Boolean {
            val uri = find(sub, name) ?: context.contentResolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, if (name.endsWith(".md")) "text/markdown" else "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, rel(sub))
            }) ?: return false
            val out = context.contentResolver.openOutputStream(uri, "wa") ?: return false
            out.use { it.write(text.encodeToByteArray()) }
            return true
        }
        override fun read(sub: String, name: String): ByteArray? =
            find(sub, name)?.let { u -> context.contentResolver.openInputStream(u)?.use { it.readBytes() } }
        override fun delete(sub: String, name: String) = find(sub, name)?.let { context.contentResolver.delete(it, null, null) > 0 } == true
    }

    private fun hasAllFiles() = Environment.isExternalStorageManager()

    private fun dirs(): List<Dir> = buildList {
        customLocation()?.takeIf { it.isNotBlank() }?.let { add(SafDir(Uri.parse(it))) }
        if (hasAllFiles()) add(FileDir(File(File(Environment.getExternalStorageDirectory(), OPENIR_ROOT_DIR), DIAGNOSTICS_LOGS_PATH)))
        else add(DownloadsDir())
        add(FileDir(File(File(context.getExternalFilesDir(null) ?: context.filesDir, "OpenIR"), DIAGNOSTICS_LOGS_PATH)))
    }

    // ---- ReportStore: reports live in Logs/Manual, Logs/Background, and Logs/Crashes; older ones may sit in the Logs/ root ----
    override fun describeReportLocation(): String = dirs().first().label()

    override fun prepareFolders() {
        dirs().forEach { d -> runCatching { d.migrateLegacyNames() } }
        listOfNotNull(
            if (hasAllFiles()) File(Environment.getExternalStorageDirectory(), OPENIR_ROOT_DIR) else null,
            File(context.getExternalFilesDir(null) ?: context.filesDir, "OpenIR"),
        ).forEach(FolderCaseMigration::migrateRoot)
        dirs().forEach { d -> ReportCategory.entries.forEach { c -> runCatching { d.ensure(c.dir) } } }
    }

    override fun clearReports(): Int {
        val n = listReports().count { deleteReport(it) } + dirs().sumOf { d ->
            runCatching { d.names("").filter(::isOldTextLog).count { d.delete("", it) } }.getOrDefault(0)
        }
        prepareFolders()
        return n
    }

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
