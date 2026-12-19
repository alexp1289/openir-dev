package com.openir.platform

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
 *  2. the root-level `/storage/emulated/0/OpenIR` folder (with `Photos/` and `Videos/` sub-folders) when All Files
 *     Access has been granted;
 *  3. MediaStore `Downloads/OpenIR` (no permission needed) with the exact same sub-folder hierarchy as `/OpenIR`.
 */
private const val DOWNLOADS_OPENIR = "Download/OpenIR"

class AndroidStorage(private val context: Context) : StorageService {

    private fun hasAllFiles(): Boolean = Environment.isExternalStorageManager()

    /** `/storage/emulated/0/OpenIR[/Photos|/Videos]`. */
    private fun rootDir(kind: FileKind): File {
        val root = File(Environment.getExternalStorageDirectory(), OPENIR_ROOT_DIR)
        val rel = openIrRelativeDir(kind)
        return if (rel.isEmpty()) root else File(root, rel)
    }

    /** MediaStore `RELATIVE_PATH` of [kind]: `Download/OpenIR/<same relative path as /OpenIR>`. */
    private fun mediaStoreLabel(kind: FileKind): String {
        val rel = openIrRelativeDir(kind)
        return if (rel.isEmpty()) DOWNLOADS_OPENIR else "$DOWNLOADS_OPENIR/$rel"
    }

    private val downloads: Uri get() = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    override fun defaultFolderLabel(kind: FileKind) =
        if (hasAllFiles()) rootDir(kind).path
        else mediaStoreLabel(kind).replace("Download/", "Downloads/")

    override fun describe(location: String?, kind: FileKind): String {
        if (location.isNullOrBlank()) return defaultFolderLabel(kind)
        val uri = Uri.parse(location)
        val name = runCatching { DocumentFile.fromTreeUri(context, uri)?.name }.getOrNull()
        val base = name ?: Uri.decode(uri.lastPathSegment ?: location)
        return openIrRelativeDir(kind).let { if (it.isEmpty()) base else "$base/$it" }
    }

    override suspend fun write(location: String?, kind: FileKind, fileName: String, mime: String, bytes: ByteArray): SaveResult =
        withContext(Dispatchers.IO) {
            if (!location.isNullOrBlank()) {
                val r = runCatching { writeSaf(Uri.parse(location), kind, fileName, mime, bytes) }
                if (r.isSuccess) return@withContext SaveResult.Saved("Saved ${r.getOrThrow()}")
                // Graceful fallback (e.g. SD card ejected or permission revoked).
                val fb = runCatching { writeDefault(kind, fileName, mime, bytes) }
                return@withContext if (fb.isSuccess) SaveResult.Saved("Your chosen folder isn't available (was the SD card removed?). Saved to ${fb.getOrThrow()} instead.")
                else SaveResult.Failed(FriendlyMessages.saveFailed(r.exceptionOrNull()?.message))
            }
            runCatching { SaveResult.Saved("Saved ${writeDefault(kind, fileName, mime, bytes)}") as SaveResult }
                .getOrElse { SaveResult.Failed(FriendlyMessages.saveFailed(it.message)) }
        }

    private fun targetDir(tree: Uri, kind: FileKind): DocumentFile {
        val root = DocumentFile.fromTreeUri(context, tree)
        require(root != null && root.exists() && root.canWrite()) { "Save folder not accessible" }
        val path = openIrRelativeDir(kind).ifEmpty { return root }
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

    private fun writeDefault(kind: FileKind, fileName: String, mime: String, bytes: ByteArray): String {
        if (hasAllFiles()) {
            val r = runCatching {
                val dir = rootDir(kind)
                check(dir.isDirectory || dir.mkdirs()) { "Cannot create ${dir.path}" }
                val f = File(dir, fileName)
                f.writeBytes(bytes)
                MediaScannerConnection.scanFile(context, arrayOf(f.path), arrayOf(mime), null)
                "${dir.path}/$fileName"
            }
            if (r.isSuccess) return r.getOrThrow() // otherwise fall back cleanly to MediaStore below
        }
        val rel = mediaStoreLabel(kind)
        val collection = downloads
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

    override suspend fun openOutput(location: String?, kind: FileKind, fileName: String, mime: String): StorageOutput? =
        withContext(Dispatchers.IO) {
            runCatching { createOutput(location, kind, fileName, mime) }.getOrNull()
        }

    private fun createOutput(location: String?, kind: FileKind, fileName: String, mime: String): StorageOutput {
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
                val dir = rootDir(kind)
                check(dir.isDirectory || dir.mkdirs()) { "Cannot create ${dir.path}" }
                val f = File(dir, fileName)
                val pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
                AndroidStorageOutput(f.path, f.path, pfd, { f.delete() }) {
                    MediaScannerConnection.scanFile(context, arrayOf(f.path), arrayOf(mime), null)
                }
            }
            if (r.isSuccess) return r.getOrThrow()
        }
        // 3) MediaStore Downloads/OpenIR (same hierarchy as /OpenIR)
        val collection = downloads
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, mediaStoreLabel(kind))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection, values) ?: error("MediaStore insert failed")
        val pfd = context.contentResolver.openFileDescriptor(uri, "rw") ?: error("Cannot open output")
        return AndroidStorageOutput("${mediaStoreLabel(kind).replace("Download/", "Downloads/")}/$fileName", null, pfd, { context.contentResolver.delete(uri, null, null) }) {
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

    override suspend fun listCaptures(location: String?): List<StoredFile> = withContext(Dispatchers.IO) {
        val out = mutableListOf<StoredFile>()
        val seen = HashSet<String>()
        fun add(f: StoredFile) { if (seen.add(f.id)) out += f }
        val safOk = !location.isNullOrBlank() && runCatching { listSaf(Uri.parse(location), ::add) }.isSuccess
        if (!safOk) {
            if (hasAllFiles()) {
                // Photos/, Videos/ and (captures from older versions) the root itself.
                for (dir in listOf(rootDir(FileKind.PHOTO), rootDir(FileKind.VIDEO), rootDir(FileKind.DATA)).distinct()) {
                    dir.listFiles { f -> f.isFile && f.extension.lowercase() in CaptureNames.captureExtensions }.orEmpty().forEach { f ->
                        val meta = CaptureMetaJson.decode(runCatching { File(dir, f.nameWithoutExtension + CaptureNames.META_SUFFIX).takeIf { it.isFile }?.readText() }.getOrNull())
                        add(StoredFile(f.path, f.name, f.extension.equals("mp4", true), f.length(), f.lastModified(), meta))
                    }
                }
            } else for (video in listOf(false, true)) runCatching { listMediaStore(video, ::add) }
        }
        out.sortedByDescending { it.modifiedMs }
    }

    /** Lists the `Photos/` and `Videos/` sub-folders of the chosen tree, plus its root (captures from older versions). */
    private fun listSaf(tree: Uri, add: (StoredFile) -> Unit) {
        val root = DocumentFile.fromTreeUri(context, tree)
        require(root != null && root.exists()) { "Save folder not accessible" }
        val dirs = listOf(root) + listOf(PHOTOS_DIR, VIDEOS_DIR).mapNotNull { n -> root.findFile(n)?.takeIf { it.isDirectory } }
        for (dir in dirs) {
            val all = dir.listFiles()
            val metas = all.filter { it.name?.endsWith(CaptureNames.META_SUFFIX) == true }.associateBy { it.name }
            for (d in all) {
                val n = d.name ?: continue
                if (!d.isFile || n.substringAfterLast('.', "").lowercase() !in CaptureNames.captureExtensions) continue
                safParents[d.uri.toString()] = dir
                val meta = metas[n.substringBeforeLast('.') + CaptureNames.META_SUFFIX]?.let { m ->
                    CaptureMetaJson.decode(runCatching { context.contentResolver.openInputStream(m.uri)?.use { it.readBytes().decodeToString() } }.getOrNull())
                } ?: CaptureMeta()
                add(StoredFile(d.uri.toString(), n, n.endsWith(".mp4", true), d.length(), d.lastModified(), meta))
            }
        }
    }

    private fun listMediaStore(video: Boolean, add: (StoredFile) -> Unit) {
        val collection = downloads
        val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        context.contentResolver.query(collection, cols, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf(mediaStoreLabel(if (video) FileKind.VIDEO else FileKind.PHOTO) + "/"), null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext !in CaptureNames.captureExtensions || (ext == "mp4") != video) continue
                val uri = android.content.ContentUris.withAppendedId(collection, c.getLong(0))
                add(StoredFile(uri.toString(), name, video, c.getLong(2), c.getLong(3) * 1000, metaFor(name)))
            }
        }
    }

    // ---- Playback: list and read .oir / .oirs ----------------------------------------------------------------------------------

    override suspend fun listRadiometric(location: String?): List<StoredFile> = withContext(Dispatchers.IO) {
        val out = mutableListOf<StoredFile>()
        val seen = HashSet<String>()
        fun add(f: StoredFile) { if (seen.add(f.id)) out += f }
        fun isRad(name: String) = name.substringAfterLast('.', "").lowercase() in CaptureNames.radiometricExtensions
        val safOk = !location.isNullOrBlank() && runCatching {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(location))
            require(root != null && root.exists())
            val dirs = listOf(root) + listOf(PHOTOS_DIR, VIDEOS_DIR).mapNotNull { n -> root.findFile(n)?.takeIf { it.isDirectory } }
            for (dir in dirs) for (d in dir.listFiles()) {
                val n = d.name ?: continue
                if (d.isFile && isRad(n)) add(StoredFile(d.uri.toString(), n, false, d.length(), d.lastModified()))
            }
        }.isSuccess
        if (!safOk) {
            if (hasAllFiles()) {
                for (dir in listOf(rootDir(FileKind.PHOTO), rootDir(FileKind.VIDEO), rootDir(FileKind.DATA)).distinct())
                    dir.listFiles { f -> f.isFile && isRad(f.name) }.orEmpty().forEach { f -> add(StoredFile(f.path, f.name, false, f.length(), f.lastModified())) }
            } else for (video in listOf(false, true)) runCatching {
                val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
                context.contentResolver.query(downloads, cols, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf(mediaStoreLabel(if (video) FileKind.VIDEO else FileKind.PHOTO) + "/"), null)?.use { c ->
                    while (c.moveToNext()) {
                        val name = c.getString(1) ?: continue
                        if (!isRad(name)) continue
                        add(StoredFile(android.content.ContentUris.withAppendedId(downloads, c.getLong(0)).toString(), name, false, c.getLong(2), c.getLong(3) * 1000))
                    }
                }
            }
        }
        out.sortedByDescending { it.modifiedMs }
    }

    override suspend fun openInput(file: StoredFile): RandomAccessInput? = withContext(Dispatchers.IO) {
        runCatching {
            if (isFileId(file.id)) {
                val raf = java.io.RandomAccessFile(File(file.id), "r")
                object : RandomAccessInput {
                    override val size: Long = raf.length()
                    override fun readAt(position: Long, dst: ByteArray, offset: Int, length: Int): Int {
                        if (position >= size) return -1
                        raf.seek(position); return raf.read(dst, offset, length)
                    }
                    override fun close() { runCatching { raf.close() } }
                } as RandomAccessInput
            } else {
                // SAF / MediaStore document: positional reads on the descriptor's channel, so the sequence is never loaded whole.
                val pfd = context.contentResolver.openFileDescriptor(Uri.parse(file.id), "r") ?: return@runCatching null
                val channel = java.io.FileInputStream(pfd.fileDescriptor).channel
                object : RandomAccessInput {
                    override val size: Long = channel.size()
                    override fun readAt(position: Long, dst: ByteArray, offset: Int, length: Int): Int {
                        if (position >= size) return -1
                        return channel.read(java.nio.ByteBuffer.wrap(dst, offset, length), position)
                    }
                    override fun close() { runCatching { channel.close() }; runCatching { pfd.close() } }
                } as RandomAccessInput
            }
        }.getOrNull()
    }

    override suspend fun updateCapture(location: String?, file: StoredFile, newBaseName: String, meta: CaptureMeta): RenameResult =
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
        if (!src.isFile) return RenameResult.Failed("That file no longer exists")
        val dir = src.parentFile ?: return RenameResult.Failed("Folder not accessible")
        var finalBase = file.baseName
        if (base != file.baseName) {
            val target = File(dir, "$base.${file.extension}")
            val sameFile = target.exists() && target.canonicalFile == src.canonicalFile
            if (target.exists() && !sameFile) return RenameResult.Exists
            val comps = CaptureNames.companionExtensions.map { File(dir, "${file.baseName}.$it") to File(dir, "$base.$it") }
            if (comps.any { (from, to) -> from.exists() && to.exists() && to.canonicalFile != from.canonicalFile }) return RenameResult.Exists
            if (!src.renameTo(target)) return RenameResult.Failed("Couldn't rename the file (is it in use?)")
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
            val doc = DocumentFile.fromSingleUri(context, uri) ?: return RenameResult.Failed("That file no longer exists")
            if (!doc.renameTo("$base.${file.extension}")) return RenameResult.Failed("Couldn't rename the file (is it in use?)")
            comps.forEach { (c, ext) -> c?.renameTo("$base.$ext") }
            finalBase = base
        }
        val metaName = finalBase + CaptureNames.META_SUFFIX
        val existing = parent.findFile(metaName)
        if (meta.isEmpty) existing?.delete()
        else {
            val m = existing ?: parent.createFile("application/json", metaName.removeSuffix(".json")) ?: return RenameResult.Failed("Couldn't save the note")
            if (m.name != metaName) m.renameTo(metaName)
            context.contentResolver.openOutputStream(m.uri, "wt")?.use { it.write(CaptureMetaJson.encode(meta).encodeToByteArray()) } ?: return RenameResult.Failed("Couldn't save the note")
        }
        return RenameResult.Ok("$finalBase.${file.extension}")
    }

    private fun updateMediaStore(file: StoredFile, base: String, meta: CaptureMeta): RenameResult {
        val uri = Uri.parse(file.id)
        val resolver = context.contentResolver
        var finalBase = file.baseName
        if (base != file.baseName) {
            val newName = "$base.${file.extension}"
            val collection = downloads
            val exists = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf(newName, mediaStoreLabel(if (file.isVideo) FileKind.VIDEO else FileKind.PHOTO) + "/"), null)?.use { it.count > 0 } ?: false
            if (exists) return RenameResult.Exists
            val v = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }
            if (resolver.update(uri, v, null, null) <= 0) return RenameResult.Failed("Couldn't rename the file")
            // Raw sidecars sit in the same Downloads/OpenIR folder as the capture: follow along when present.
            val files = downloads
            for (ext in listOf("oir", "oirs")) runCatching {
                resolver.query(files, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("${file.baseName}.$ext", mediaStoreLabel(if (file.isVideo) FileKind.VIDEO else FileKind.PHOTO) + "/"), null)?.use { c ->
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

    override fun openFolder(location: String?, kind: FileKind): Boolean {
        val docUri: Uri
        if (location.isNullOrBlank()) {
            // The root shows Photos/, Videos/, CSV/, and Diagnostics/; diagnostics kinds open their own sub-folder.
            val sub = kind.diagnosticsPath
            val rel: String
            if (hasAllFiles()) {
                val dir = rootDir(FileKind.DATA).also { it.mkdirs() }
                File(dir, PHOTOS_DIR).mkdirs(); File(dir, VIDEOS_DIR).mkdirs(); File(dir, CSV_DIR).mkdirs()
                rel = if (sub != null && File(dir, sub).let { it.isDirectory || it.mkdirs() }) "$OPENIR_ROOT_DIR/$sub" else OPENIR_ROOT_DIR
            } else rel = if (sub != null) "$DOWNLOADS_OPENIR/$sub" else DOWNLOADS_OPENIR
            docUri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$rel")
        } else {
            val tree = Uri.parse(location)
            // Prefer the Diagnostics/ subfolder (created on demand); fall back to the chosen parent folder.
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

    /**
     * [context] must be the Activity: the Settings page then opens inside OpenIR's own task, so Back returns here.
     * With an application context we would need FLAG_ACTIVITY_NEW_TASK, which can attach the page to an existing
     * Settings task (for example one still showing Bluetooth) and make Back land there.
     */
    override fun request() {
        val flags = if (context is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK
        try {
            context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(flags))
        } catch (e: ActivityNotFoundException) {
            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(flags)) }
        }
    }
}
