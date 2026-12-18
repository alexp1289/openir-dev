package com.openir.platform

import com.openir.diag.ReportStore
import io.github.vinceglb.filekit.core.FileKit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File

object DesktopServices {
    private val isLinux = System.getProperty("os.name").lowercase().contains("linux")
    private val isWindows = System.getProperty("os.name").lowercase().contains("win")

    fun create(reportStore: ReportStore? = null) = PlatformServices(
        usb = Usb4JavaTransport(),
        storage = DesktopStorage(),
        folderPicker = DesktopFolderPicker(),
        capabilities = PlatformCapabilities(hotkeys = true, canInstallUsbPermissions = isLinux, supportsGpuShaders = createGpuSuperRes() != null),
        videoEncoder = { DesktopVideoEncoder() },
        microphone = DesktopMicrophoneAccess(),
        visibleCamera = DesktopVisibleCamera(),
        textFilePicker = DesktopTextFilePicker(),
        windowsDriver = if (isWindows) WindowsDriverHelperImpl() else null,
        installUsbPermissions = if (isLinux) ({ LinuxUsbAccess.grant() ?: "USB permissions installed. Re-plug the camera if it is not detected." }) else null,
        usbAccessHelper = if (isLinux) LinuxUsbAccess else null,
        reportStore = reportStore,
        usbInspector = DesktopUsbInspector(),
        alertSound = { runCatching { java.awt.Toolkit.getDefaultToolkit().beep() } },
    )
}

class DesktopStorage : StorageService {
    private fun root(location: String?) = if (location.isNullOrBlank()) File(File(System.getProperty("user.home")), "Pictures/$OPENIR_ROOT_DIR") else File(location)
    /** `<root>/Photos`, `<root>/Videos` or `<root>/Diagnostics/...`, the same layout on every platform. */
    private fun dir(location: String?, kind: FileKind): File {
        val rel = openIrRelativeDir(kind)
        if (kind.diagnosticsPath != null) FolderCaseMigration.migrateRoot(root(location))
        return if (rel.isEmpty()) root(location) else File(root(location), rel)
    }

    override fun defaultFolderLabel(kind: FileKind) = dir(null, kind).path
    override fun describe(location: String?, kind: FileKind) = dir(location, kind).path

    override suspend fun openOutput(location: String?, kind: FileKind, fileName: String, mime: String): StorageOutput? =
        withContext(Dispatchers.IO) {
            runCatching {
                val d = dir(location, kind).also { it.mkdirs() }
                val f = File(d, fileName)
                object : StorageOutput {
                    override val description = f.path
                    override val filePath: String? = f.path
                    private val stream by lazy { f.outputStream() }
                    override fun write(bytes: ByteArray, offset: Int, length: Int) = stream.write(bytes, offset, length)
                    override fun finish() { runCatching { stream.close() } }
                    override fun abort() { f.delete() }
                } as StorageOutput
            }.getOrNull()
        }

    override suspend fun write(location: String?, kind: FileKind, fileName: String, mime: String, bytes: ByteArray): SaveResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val d = dir(location, kind).also { it.mkdirs() }
                val f = File(d, fileName)
                f.writeBytes(bytes)
                SaveResult.Saved("Saved ${f.path}") as SaveResult
            }.getOrElse { SaveResult.Failed(FriendlyMessages.saveFailed(it.message)) }
        }

    /** Photos/, Videos/ and (captures from older versions) the root itself. */
    private fun captureDirs(location: String?): List<File> =
        listOf(dir(location, FileKind.PHOTO), dir(location, FileKind.VIDEO), root(location)).distinctBy { it.absoluteFile.normalize().path }

    private fun readMeta(f: File): CaptureMeta =
        CaptureMetaJson.decode(runCatching { File(f.parentFile, f.nameWithoutExtension + CaptureNames.META_SUFFIX).takeIf { it.isFile }?.readText() }.getOrNull())

    override suspend fun listCaptures(location: String?): List<StoredFile> = withContext(Dispatchers.IO) {
        captureDirs(location).flatMap { d ->
            d.listFiles { f -> f.isFile && f.extension.lowercase() in CaptureNames.captureExtensions }.orEmpty().toList()
        }.map { f -> StoredFile(f.path, f.name, f.extension.equals("mp4", true), f.length(), f.lastModified(), readMeta(f)) }
            .sortedByDescending { it.modifiedMs }
    }

    override suspend fun listRadiometric(location: String?): List<StoredFile> = withContext(Dispatchers.IO) {
        captureDirs(location).flatMap { d ->
            d.listFiles { f -> f.isFile && f.extension.lowercase() in CaptureNames.radiometricExtensions }.orEmpty().toList()
        }.map { f -> StoredFile(f.path, f.name, false, f.length(), f.lastModified()) }.sortedByDescending { it.modifiedMs }
    }

    override suspend fun openInput(file: StoredFile): RandomAccessInput? = withContext(Dispatchers.IO) {
        runCatching {
            val raf = java.io.RandomAccessFile(File(file.id), "r")
            object : RandomAccessInput {
                override val size: Long = raf.length()
                override fun readAt(position: Long, dst: ByteArray, offset: Int, length: Int): Int {
                    if (position >= size) return -1
                    raf.seek(position); return raf.read(dst, offset, length)
                }
                override fun close() { runCatching { raf.close() } }
            } as RandomAccessInput
        }.getOrNull()
    }

    override suspend fun updateCapture(location: String?, file: StoredFile, newBaseName: String, meta: CaptureMeta): RenameResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val src = File(file.id)
                if (!src.isFile) return@runCatching RenameResult.Failed("That file no longer exists")
                val base = CaptureNames.sanitize(newBaseName, file.extension)
                if (base.isEmpty()) return@runCatching RenameResult.Failed("Enter a file name")
                val dir = src.parentFile
                val target = File(dir, "$base.${file.extension}")
                var finalBase = file.baseName
                if (base != file.baseName) {
                    // Case-only renames on case-insensitive filesystems point at the same file: allow those.
                    val sameFile = target.exists() && target.canonicalFile == src.canonicalFile
                    if (target.exists() && !sameFile) return@runCatching RenameResult.Exists
                    // Companion files must not collide either (refuse before touching anything).
                    val comps = CaptureNames.companionExtensions.map { File(dir, "${file.baseName}.$it") to File(dir, "$base.$it") }
                    if (comps.any { (from, to) -> from.exists() && to.exists() && to.canonicalFile != from.canonicalFile }) return@runCatching RenameResult.Exists
                    if (!src.renameTo(target)) return@runCatching RenameResult.Failed("Couldn't rename the file (is it in use?)")
                    comps.forEach { (from, to) -> if (from.exists()) from.renameTo(to) }
                    finalBase = base
                }
                val metaFile = File(dir, finalBase + CaptureNames.META_SUFFIX)
                if (meta.isEmpty) metaFile.delete() else metaFile.writeText(CaptureMetaJson.encode(meta))
                RenameResult.Ok("$finalBase.${file.extension}") as RenameResult
            }.getOrElse { RenameResult.Failed(it.message ?: "Rename failed") }
        }

    override fun openFolder(location: String?, kind: FileKind): Boolean {
        fun open(d: File) = runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) Desktop.getDesktop().open(d)
            else ProcessBuilder("xdg-open", d.path).start()
            true
        }.getOrDefault(false)
        if (kind == FileKind.DATA) listOf(FileKind.PHOTO, FileKind.VIDEO, FileKind.CSV).forEach { dir(location, it).mkdirs() } // opening the root shows the whole layout
        val d = dir(location, kind).also { it.mkdirs() }
        if (open(d)) return true
        // Diagnostics/ could not be opened: fall back to the parent save folder.
        return kind.diagnosticsPath != null && open(dir(location, FileKind.PHOTO).also { it.mkdirs() })
    }
}

/** Native Explorer / portal folder picker (FileKit): browse any drive, SD reader or network share and create folders. */
class DesktopFolderPicker : FolderPicker {
    override suspend fun pickFolder(): String? = runCatching { FileKit.pickDirectory(title = "Choose save folder")?.path }.getOrNull()
}
