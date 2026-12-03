package com.openirstudio.platform

import com.openirstudio.diag.LogStore
import io.github.vinceglb.filekit.core.FileKit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File

object DesktopServices {
    private val isLinux = System.getProperty("os.name").lowercase().contains("linux")
    private val isWindows = System.getProperty("os.name").lowercase().contains("win")

    fun create(logStore: LogStore? = null) = PlatformServices(
        usb = Usb4JavaTransport(),
        storage = DesktopStorage(),
        folderPicker = DesktopFolderPicker(),
        capabilities = PlatformCapabilities(hotkeys = true, canInstallUsbPermissions = isLinux),
        videoEncoder = { DesktopVideoEncoder() },
        visibleCamera = DesktopVisibleCamera(),
        textFilePicker = DesktopTextFilePicker(),
        windowsDriver = if (isWindows) WindowsDriverHelperImpl() else null,
        installUsbPermissions = if (isLinux) ({ installUdevRule() }) else null,
        logStore = logStore,
        usbInspector = DesktopUsbInspector(),
    )

    const val UDEV_RULES = """# Open IR Studio: allow non-root access to Thermal Master P3 / P1
SUBSYSTEM=="usb", ATTRS{idVendor}=="3474", ATTRS{idProduct}=="45a2", MODE="0666"
SUBSYSTEM=="usb", ATTRS{idVendor}=="3474", ATTRS{idProduct}=="45c2", MODE="0666"
"""

    private suspend fun installUdevRule(): String = withContext(Dispatchers.IO) {
        val tmp = File.createTempFile("99-openir-studio", ".rules").apply { writeText(UDEV_RULES); deleteOnExit() }
        val cmd = "cp '${tmp.absolutePath}' /etc/udev/rules.d/99-openir-studio.rules && udevadm control --reload-rules && udevadm trigger"
        val p = ProcessBuilder("pkexec", "sh", "-c", cmd).redirectErrorStream(true).start()
        if (p.waitFor() == 0) "USB permissions installed. Re-plug the camera." else "Could not install USB permissions (cancelled or pkexec missing)."
    }
}

class DesktopStorage : StorageService {
    private fun defaultDir(kind: FileKind): File {
        val home = File(System.getProperty("user.home"))
        return if (kind == FileKind.VIDEO || kind == FileKind.VIDEO_DATA) File(home, "Videos/OpenIR") else File(home, "Pictures/OpenIR")
    }
    private fun dir(location: String?, kind: FileKind): File {
        val base = if (location.isNullOrBlank()) defaultDir(kind) else File(location)
        return kind.diagnosticsPath?.let { File(base, it) } ?: base
    }

    override fun defaultFolderLabel(kind: FileKind, separate: Boolean) = defaultDir(kind).path
    override fun describe(location: String?, kind: FileKind, separate: Boolean) = dir(location, kind).path

    override suspend fun openOutput(location: String?, kind: FileKind, fileName: String, mime: String, separate: Boolean): StorageOutput? =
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

    override suspend fun write(location: String?, kind: FileKind, fileName: String, mime: String, bytes: ByteArray, separate: Boolean): SaveResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val d = dir(location, kind).also { it.mkdirs() }
                val f = File(d, fileName)
                f.writeBytes(bytes)
                SaveResult.Saved("Saved ${f.path}") as SaveResult
            }.getOrElse { SaveResult.Failed("Could not save: ${it.message}") }
        }

    override fun openFolder(location: String?, kind: FileKind, separate: Boolean): Boolean {
        fun open(d: File) = runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) Desktop.getDesktop().open(d)
            else ProcessBuilder("xdg-open", d.path).start()
            true
        }.getOrDefault(false)
        val d = dir(location, kind).also { it.mkdirs() }
        if (open(d)) return true
        // diagnostics/ could not be opened: fall back to the parent save folder.
        return kind.diagnosticsPath != null && open(dir(location, FileKind.PHOTO).also { it.mkdirs() })
    }
}

/** Native Explorer / portal folder picker (FileKit): browse any drive, SD reader or network share and create folders. */
class DesktopFolderPicker : FolderPicker {
    override suspend fun pickFolder(): String? = runCatching { FileKit.pickDirectory(title = "Choose save folder")?.path }.getOrNull()
}
