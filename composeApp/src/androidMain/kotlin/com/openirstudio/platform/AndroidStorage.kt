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

    // ---- Files screen: list / rename / tag ------------------------------------------------------------------

    /** Parent folder of each listed SAF document (SAF single-document URIs cannot reveal their parent). */
    private val safParents = HashMap<String, DocumentFile>()
    private val metaDir get() = File(context.filesDir, "meta")

    private fun isMediaStoreId(id: String) = id.startsWith("content://media/")
    private fun isFileId(id: String) = !id.startsWith("content://")

    private fun metaFor(name: String): CaptureMeta =
        CaptureMetaJson.decode(runCatching { File(metaDir, name.substringBeforeLast('.') + CaptureNames.META_SUFFIX).takeIf { it.isFile }?.readText() }.getOrNull())

    override suspend fun listCaptures(location: String?, videoLocation: String?, separate: Boolean): List<StoredFile> = withContext(Dispatchers.IO) {
        val out = mutableListOf<StoredFile>()
        val seen = HashSet<String>()
        fun add(f: StoredFile) { if (seen.add(f.id)) out += f }
        for (video in listOf(false, true)) {
            val loc = if (video) (if (separate) videoLocation else location) else location
            val kind = if (video) FileKind.VIDEO else FileKind.PHOTO
            val safOk = !loc.isNullOrBlank() && runCatching { listSaf(Uri.parse(loc), ::add) }.isSuccess
            if (safOk) continue
            if (hasAllFiles()) {
                val dir = rootDir(kind, separate)
                dir.listFiles { f -> f.isFile && f.extension.lowercase() in CaptureNames.captureExtensions }.orEmpty().forEach { f ->
                    val meta = CaptureMetaJson.decode(runCatching { File(dir, f.nameWithoutExtension + CaptureNames.META_SUFFIX).takeIf { it.isFile }?.readText() }.getOrNull())
                    add(StoredFile(f.path, f.name, f.extension.equals("mp4", true), f.length(), f.lastModified(), meta))
                }
            } else runCatching { listMediaStore(video, ::add) }
        }
        out.sortedByDescending { it.modifiedMs }
    }

    private fun listSaf(tree: Uri, add: (StoredFile) -> Unit) {
        val root = DocumentFile.fromTreeUri(context, tree)
        require(root != null && root.exists()) { "Save folder not accessible" }
        val all = root.listFiles()
        val metas = all.filter { it.name?.endsWith(CaptureNames.META_SUFFIX) == true }.associateBy { it.name }
        for (d in all) {
            val n = d.name ?: continue
            if (!d.isFile || n.substringAfterLast('.', "").lowercase() !in CaptureNames.captureExtensions) continue
            safParents[d.uri.toString()] = root
            val meta = metas[n.substringBeforeLast('.') + CaptureNames.META_SUFFIX]?.let { m ->
                CaptureMetaJson.decode(runCatching { context.contentResolver.openInputStream(m.uri)?.use { it.readBytes().decodeToString() } }.getOrNull())
            } ?: CaptureMeta()
            add(StoredFile(d.uri.toString(), n, n.endsWith(".mp4", true), d.length(), d.lastModified(), meta))
        }
    }

    private fun listMediaStore(video: Boolean, add: (StoredFile) -> Unit) {
        val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        context.contentResolver.query(collection, cols, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf(mediaStoreLabel(if (video) FileKind.VIDEO else FileKind.PHOTO) + "%"), null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (name.substringAfterLast('.', "").lowercase() !in CaptureNames.captureExtensions) continue
                val uri = android.content.ContentUris.withAppendedId(collection, c.getLong(0))
                add(StoredFile(uri.toString(), name, video, c.getLong(2), c.getLong(3) * 1000, metaFor(name)))
            }
        }
    }

    override suspend fun updateCapture(location: String?, videoLocation: String?, separate: Boolean, file: StoredFile, newBaseName: String, meta: CaptureMeta): RenameResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = CaptureNames.sanitize(newBaseName, file.extension)
                if (base.isEmpty()) return@runCatching RenameResult.Failed("Enter a file name")
                when {
                    isFileId(file.id) -> updateFile(file, base, meta)
                    isMediaStoreId(file.id) -> updateMediaStore(file, base, meta)
                    else -> updateSaf(file, base, meta)
                }
            }.getOrElse { RenameResult.Failed(it.message ?: "Rename failed") }
        }

    private fun updateFile(file: StoredFile, base: String, meta: CaptureMeta): RenameResult {
        val src = File(file.id)
        if (!src.isFile) return RenameResult.Failed("File no longer exists")
        val dir = src.parentFile ?: return RenameResult.Failed("Folder not accessible")
        var finalBase = file.baseName
        if (base != file.baseName) {
            val target = File(dir, "$base.${file.extension}")
            val sameFile = target.exists() && target.canonicalFile == src.canonicalFile
            if (target.exists() && !sameFile) return RenameResult.Exists
            val comps = CaptureNames.companionExtensions.map { File(dir, "${file.baseName}.$it") to File(dir, "$base.$it") }
            if (comps.any { (from, to) -> from.exists() && to.exists() && to.canonicalFile != from.canonicalFile }) return RenameResult.Exists
            if (!src.renameTo(target)) return RenameResult.Failed("Could not rename (is the file in use?)")
            comps.forEach { (from, to) -> if (from.exists()) from.renameTo(to) }
            MediaScannerConnection.scanFile(context, arrayOf(src.path, target.path), null, null)
            finalBase = base
        }
        val metaFile = File(dir, finalBase + CaptureNames.META_SUFFIX)
        if (meta.isEmpty) metaFile.delete() else metaFile.writeText(CaptureMetaJson.encode(meta))
        return RenameResult.Ok("$finalBase.${file.extension}")
    }

    private fun updateSaf(file: StoredFile, base: String, meta: CaptureMeta): RenameResult {
        val uri = Uri.parse(file.id)
        val parent = safParents[file.id] ?: return RenameResult.Failed("Folder not accessible (reopen Files)")
        var finalBase = file.baseName
        if (base != file.baseName) {
            if (parent.findFile("$base.${file.extension}") != null) return RenameResult.Exists
            val comps = CaptureNames.companionExtensions.map { ext -> parent.findFile("${file.baseName}.$ext") to ext }.filter { it.first != null }
            if (comps.any { (_, ext) -> parent.findFile("$base.$ext") != null }) return RenameResult.Exists
            val doc = DocumentFile.fromSingleUri(context, uri) ?: return RenameResult.Failed("File no longer exists")
            if (!doc.renameTo("$base.${file.extension}")) return RenameResult.Failed("Could not rename (is the file in use?)")
            comps.forEach { (c, ext) -> c?.renameTo("$base.$ext") }
            finalBase = base
        }
        val metaName = finalBase + CaptureNames.META_SUFFIX
        val existing = parent.findFile(metaName)
        if (meta.isEmpty) existing?.delete()
        else {
            val m = existing ?: parent.createFile("application/json", metaName.removeSuffix(".json")) ?: return RenameResult.Failed("Could not save note")
            if (m.name != metaName) m.renameTo(metaName)
            context.contentResolver.openOutputStream(m.uri, "wt")?.use { it.write(CaptureMetaJson.encode(meta).encodeToByteArray()) } ?: return RenameResult.Failed("Could not save note")
        }
        return RenameResult.Ok("$finalBase.${file.extension}")
    }

    private fun updateMediaStore(file: StoredFile, base: String, meta: CaptureMeta): RenameResult {
        val uri = Uri.parse(file.id)
        val resolver = context.contentResolver
        var finalBase = file.baseName
        if (base != file.baseName) {
            val newName = "$base.${file.extension}"
            val collection = if (file.isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val exists = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf(newName, mediaStoreLabel(if (file.isVideo) FileKind.VIDEO else FileKind.PHOTO) + "%"), null)?.use { it.count > 0 } ?: false
            if (exists) return RenameResult.Exists
            val v = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }
            if (resolver.update(uri, v, null, null) <= 0) return RenameResult.Failed("Could not rename")
            // Raw sidecars live in Documents/OpenIR (Files collection): follow along when present.
            val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            for (ext in listOf("oir", "oirs")) runCatching {
                resolver.query(files, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("${file.baseName}.$ext", "Documents/OpenIR%"), null)?.use { c ->
                    if (c.moveToFirst()) resolver.update(android.content.ContentUris.withAppendedId(files, c.getLong(0)), ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, "$base.$ext") }, null, null)
                }
            }
            File(metaDir, file.baseName + CaptureNames.META_SUFFIX).takeIf { it.exists() }?.delete()
            finalBase = base
        }
        // MediaStore will not accept .json beside photos, so notes live in app storage in this mode.
        metaDir.mkdirs()
        val mf = File(metaDir, finalBase + CaptureNames.META_SUFFIX)
        if (meta.isEmpty) mf.delete() else mf.writeText(CaptureMetaJson.encode(meta))
        return RenameResult.Ok("$finalBase.${file.extension}")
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
