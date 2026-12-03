package com.openirstudio.platform

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

/**
 * Where exports go, in priority order:
 *  1. a Storage Access Framework tree the user picked (internal storage, SD card, USB OTG) with a persisted grant;
 *  2. the root-level `/storage/emulated/0/OpenIR` folder (plus `Photos` / `Videos` when separate) when All Files
 *     Access has been granted;
 *  3. MediaStore `Pictures/OpenIR` / `Movies/OpenIR` (no permission needed).
 */
class AndroidStorage(private val context: Context) : StorageService {

    private fun hasAllFiles(): Boolean = Environment.isExternalStorageManager()

    /** `/storage/emulated/0/OpenIR[/Photos|/Videos]`. */
    private fun rootDir(kind: FileKind, separate: Boolean): File {
        val root = File(Environment.getExternalStorageDirectory(), "OpenIR")
        kind.diagnosticsPath?.let { return File(root, it) }
        if (!separate) return root
        return File(root, if (kind == FileKind.VIDEO) "Videos" else "Photos")
    }

    private fun isVideoFolder(kind: FileKind) = kind == FileKind.VIDEO || kind == FileKind.VIDEO_DATA

    private fun folderKind(kind: FileKind) = when {
        kind.diagnosticsPath != null -> kind
        isVideoFolder(kind) -> FileKind.VIDEO
        else -> FileKind.PHOTO
    }

    private fun mediaStoreLabel(kind: FileKind) = when (kind) {
        FileKind.DIAGNOSTICS_LOGS, FileKind.DIAGNOSTICS_USB -> "Documents/OpenIR/${kind.diagnosticsPath}"
        FileKind.PHOTO -> "Pictures/OpenIR"
        FileKind.VIDEO -> "Movies/OpenIR"
        else -> "Documents/OpenIR"
    }

    override fun defaultFolderLabel(kind: FileKind, separate: Boolean) =
        if (hasAllFiles()) rootDir(folderKind(kind), separate).path
        else mediaStoreLabel(kind)

    override fun describe(location: String?, kind: FileKind, separate: Boolean): String {
        if (location.isNullOrBlank()) return defaultFolderLabel(kind, separate)
        val uri = Uri.parse(location)
        val name = runCatching { DocumentFile.fromTreeUri(context, uri)?.name }.getOrNull()
        val base = name ?: Uri.decode(uri.lastPathSegment ?: location)
        return kind.diagnosticsPath?.let { "$base/$it" } ?: base
    }

    override suspend fun write(location: String?, kind: FileKind, fileName: String, mime: String, bytes: ByteArray, separate: Boolean): SaveResult =
        withContext(Dispatchers.IO) {
            if (!location.isNullOrBlank()) {
                val r = runCatching { writeSaf(Uri.parse(location), kind, fileName, mime, bytes) }
                if (r.isSuccess) return@withContext SaveResult.Saved("Saved ${r.getOrThrow()}")
                // Graceful fallback (e.g. SD card ejected or permission revoked).
                val fb = runCatching { writeDefault(kind, fileName, mime, bytes, separate) }
                return@withContext if (fb.isSuccess) SaveResult.Saved("Chosen folder unavailable (SD card removed?). Saved to ${fb.getOrThrow()}")
                else SaveResult.Failed("Could not save: ${r.exceptionOrNull()?.message}")
            }
            runCatching { SaveResult.Saved("Saved ${writeDefault(kind, fileName, mime, bytes, separate)}") as SaveResult }
                .getOrElse { SaveResult.Failed("Could not save: ${it.message}") }
        }

    private fun targetDir(tree: Uri, kind: FileKind): DocumentFile {
        val root = DocumentFile.fromTreeUri(context, tree)
        require(root != null && root.exists() && root.canWrite()) { "Save folder not accessible" }
        val path = kind.diagnosticsPath ?: return root
        var cur: DocumentFile = root
        for (seg in path.split('/')) {
            cur = cur.findFile(seg)?.takeIf { it.isDirectory } ?: cur.createDirectory(seg) ?: error("Cannot create $path folder")
        }
        return cur
    }

    private fun writeSaf(tree: Uri, kind: FileKind, fileName: String, mime: String, bytes: ByteArray): String {
        val dir = targetDir(tree, kind)
        val file = dir.createFile(mime, fileName) ?: error("Cannot create file")
        context.contentResolver.openOutputStream(file.uri)?.use { it.write(bytes) } ?: error("Cannot open output")
        return "${dir.name ?: "folder"}/${file.name ?: fileName}"
    }

    private fun writeDefault(kind: FileKind, fileName: String, mime: String, bytes: ByteArray, separate: Boolean): String {
        if (hasAllFiles()) {
            val r = runCatching {
                val dir = rootDir(folderKind(kind), separate)
                check(dir.isDirectory || dir.mkdirs()) { "Cannot create ${dir.path}" }
                val f = File(dir, fileName)
                f.writeBytes(bytes)
                MediaScannerConnection.scanFile(context, arrayOf(f.path), arrayOf(mime), null)
                "${dir.path}/$fileName"
            }
            if (r.isSuccess) return r.getOrThrow() // otherwise fall back cleanly to MediaStore below
        }
        val rel = mediaStoreLabel(kind)
        val collection = when (kind) {
            FileKind.PHOTO -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            FileKind.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection, values) ?: error("MediaStore insert failed")
        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Cannot open output")
        values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        context.contentResolver.update(uri, values, null, null)
        return "$rel/$fileName"
    }

    override suspend fun openOutput(location: String?, kind: FileKind, fileName: String, mime: String, separate: Boolean): StorageOutput? =
        withContext(Dispatchers.IO) {
            runCatching { createOutput(location, kind, fileName, mime, separate) }.getOrNull()
        }

    private fun createOutput(location: String?, kind: FileKind, fileName: String, mime: String, separate: Boolean): StorageOutput {
        // 1) user-picked SAF tree
        if (!location.isNullOrBlank()) {
            val r = runCatching {
                val dir = targetDir(Uri.parse(location), kind)
                val file = dir.createFile(mime, fileName) ?: error("Cannot create file")
                val pfd = context.contentResolver.openFileDescriptor(file.uri, "rw") ?: error("Cannot open output")
                AndroidStorageOutput("${dir.name ?: "folder"}/${file.name ?: fileName}", null, pfd, onAbort = { runCatching { file.delete() } })
            }
            if (r.isSuccess) return r.getOrThrow()
        }
        // 2) root /OpenIR with All Files Access
        if (hasAllFiles()) {
            val r = runCatching {
                val dir = rootDir(folderKind(kind), separate)
                check(dir.isDirectory || dir.mkdirs()) { "Cannot create ${dir.path}" }
                val f = File(dir, fileName)
                val pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
                AndroidStorageOutput(f.path, f.path, pfd, { f.delete() }) {
                    MediaScannerConnection.scanFile(context, arrayOf(f.path), arrayOf(mime), null)
                }
            }
            if (r.isSuccess) return r.getOrThrow()
        }
        // 3) MediaStore Movies/OpenIR (or Pictures/OpenIR)
        val collection = if (kind == FileKind.VIDEO) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, mediaStoreLabel(kind))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection, values) ?: error("MediaStore insert failed")
        val pfd = context.contentResolver.openFileDescriptor(uri, "rw") ?: error("Cannot open output")
        return AndroidStorageOutput("${mediaStoreLabel(kind)}/$fileName", null, pfd, { context.contentResolver.delete(uri, null, null) }) {
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
        }
    }

    override fun openFolder(location: String?, kind: FileKind, separate: Boolean): Boolean {
        val docUri: Uri
        if (location.isNullOrBlank()) {
            val rel: String
            if (hasAllFiles()) {
                // With separate folders the parent /OpenIR is the most useful place: it shows Photos and Videos.
                val dir = rootDir(FileKind.PHOTO, false).also { it.mkdirs() }
                if (separate) { File(dir, "Photos").mkdirs(); File(dir, "Videos").mkdirs() }
                val sub = kind.diagnosticsPath
                rel = if (sub != null && File(dir, sub).let { it.isDirectory || it.mkdirs() }) "OpenIR/$sub" else "OpenIR"
            } else rel = mediaStoreLabel(kind)
            docUri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$rel")
        } else {
            val tree = Uri.parse(location)
            // Prefer the diagnostics/ subfolder (created on demand); fall back to the chosen parent folder.
            val sub = if (kind.diagnosticsPath != null) runCatching { targetDir(tree, kind) }.getOrNull() else null
            val docId = sub?.let { runCatching { DocumentsContract.getDocumentId(it.uri) }.getOrNull() } ?: DocumentsContract.getTreeDocumentId(tree)
            docUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
        }
        val dirType = DocumentsContract.Document.MIME_TYPE_DIR
        val attempts = buildList<Intent> {
            // Files / Documents UI browsing the folder directly.
            for (pkg in listOf("com.google.android.documentsui", "com.android.documentsui")) {
                add(Intent(Intent.ACTION_VIEW).setDataAndType(docUri, dirType).setPackage(pkg))
            }
            add(Intent(Intent.ACTION_VIEW).setDataAndType(docUri, dirType))
            // Last resort: whichever file manager the system offers. Never ACTION_OPEN_DOCUMENT_TREE here:
            // that is the "Use this folder" permission picker, reserved for Settings > Save Folder.
            add(Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, docUri))
        }
        for (i in attempts) {
            val ok = runCatching {
                context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            }.isSuccess
            if (ok) return true
        }
        return false
    }
}

class AndroidStorageOutput(
    override val description: String,
    override val filePath: String?,
    val pfd: ParcelFileDescriptor,
    private val onAbort: () -> Unit,
    private val onFinish: () -> Unit = {},
) : StorageOutput {
    private val stream: OutputStream by lazy { ParcelFileDescriptor.AutoCloseOutputStream(pfd) }
    override fun write(bytes: ByteArray, offset: Int, length: Int) = stream.write(bytes, offset, length)
    override fun finish() { runCatching { stream.flush() }; runCatching { pfd.close() }; onFinish() }
    override fun abort() { runCatching { pfd.close() }; onAbort() }
}

/** Android 11+ All Files Access (MANAGE_EXTERNAL_STORAGE): sideloaded personal builds only. */
class AndroidAllFilesAccess(private val context: Context) : AllFilesAccess {
    override fun isGranted() = Environment.isExternalStorageManager()

    override fun request() {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK
        try {
            context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(flags))
        } catch (e: ActivityNotFoundException) {
            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(flags)) }
        }
    }
}
