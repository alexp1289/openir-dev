package com.openirstudio.platform

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Exports go straight to user-visible storage: MediaStore (Pictures/OpenIR) by default, or any Storage Access
 * Framework tree the user picked (internal storage, SD card, USB OTG) with a persisted grant.
 */
class AndroidStorage(private val context: Context) : StorageService {
    override fun defaultFolderLabel(kind: FileKind) = when (kind) {
        FileKind.PHOTO -> "Pictures/OpenIR"
        FileKind.VIDEO -> "Movies/OpenIR"
        else -> "Documents/OpenIR"
    }

    override fun describe(location: String?, kind: FileKind): String {
        if (location.isNullOrBlank()) return defaultFolderLabel(kind)
        val uri = Uri.parse(location)
        val name = runCatching { DocumentFile.fromTreeUri(context, uri)?.name }.getOrNull()
        return name ?: Uri.decode(uri.lastPathSegment ?: location)
    }

    override suspend fun write(location: String?, kind: FileKind, fileName: String, mime: String, bytes: ByteArray): SaveResult =
        withContext(Dispatchers.IO) {
            if (!location.isNullOrBlank()) {
                val r = runCatching { writeSaf(Uri.parse(location), fileName, mime, bytes) }
                if (r.isSuccess) return@withContext SaveResult.Saved("Saved ${r.getOrThrow()}")
                // Graceful fallback (e.g. SD card ejected or permission revoked).
                val fb = runCatching { writeDefault(kind, fileName, mime, bytes) }
                return@withContext if (fb.isSuccess) SaveResult.Saved("Chosen folder unavailable (SD card removed?). Saved to ${fb.getOrThrow()}")
                else SaveResult.Failed("Could not save: ${r.exceptionOrNull()?.message}")
            }
            runCatching { SaveResult.Saved("Saved ${writeDefault(kind, fileName, mime, bytes)}") as SaveResult }
                .getOrElse { SaveResult.Failed("Could not save: ${it.message}") }
        }

    private fun writeSaf(tree: Uri, fileName: String, mime: String, bytes: ByteArray): String {
        val dir = DocumentFile.fromTreeUri(context, tree)
        require(dir != null && dir.exists() && dir.canWrite()) { "Save folder not accessible" }
        val file = dir.createFile(mime, fileName) ?: error("Cannot create file")
        context.contentResolver.openOutputStream(file.uri)?.use { it.write(bytes) } ?: error("Cannot open output")
        return "${dir.name ?: "folder"}/${file.name ?: fileName}"
    }

    private fun writeDefault(kind: FileKind, fileName: String, mime: String, bytes: ByteArray): String {
        val rel = defaultFolderLabel(kind)
        if (Build.VERSION.SDK_INT >= 29) {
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
        } else {
            val root = when (kind) {
                FileKind.PHOTO -> Environment.DIRECTORY_PICTURES
                FileKind.VIDEO -> Environment.DIRECTORY_MOVIES
                else -> Environment.DIRECTORY_DOCUMENTS
            }
            val dir = File(Environment.getExternalStoragePublicDirectory(root), "OpenIR").also { it.mkdirs() }
            File(dir, fileName).writeBytes(bytes)
        }
        return "$rel/$fileName"
    }

    override fun openFolder(location: String?, kind: FileKind): Boolean = runCatching {
        val target = if (location.isNullOrBlank()) {
            val encoded = Uri.encode(defaultFolderLabel(kind))
            Uri.parse("content://com.android.externalstorage.documents/document/primary%3A$encoded")
        } else {
            val tree = Uri.parse(location)
            DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        }
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(target, DocumentsContract.Document.MIME_TYPE_DIR)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
        true
    }.getOrDefault(false)
}
