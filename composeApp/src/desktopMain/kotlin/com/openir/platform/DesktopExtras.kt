package com.openir.platform

import com.openir.device.CameraDriverRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacpp.Loader
import org.bytedeco.javacv.FFmpegFrameGrabber
import java.awt.FileDialog
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

private val isWindows = System.getProperty("os.name").lowercase().contains("win")

/** Native open-file dialog for importing a settings .json. */
class DesktopTextFilePicker : TextFilePicker {
    override suspend fun pickText(title: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val d = FileDialog(null as java.awt.Frame?, title, FileDialog.LOAD)
            d.setFilenameFilter { _, name -> name.endsWith(".json", ignoreCase = true) }
            d.isVisible = true
            val name = d.file ?: return@runCatching null
            File(d.directory, name).readText()
        }.getOrNull()
    }
}

/** Desktop has no native camera surface: webcam frames go through [DesktopVisibleCamera.open] and Skia draws them on the GPU. */
@androidx.compose.runtime.Composable
actual fun VisibleCameraSurface(camera: VisibleCamera, modifier: androidx.compose.ui.Modifier, mirror: Boolean, streamWidth: Int, streamHeight: Int) {}

/** USB webcams through FFmpeg: v4l2 on Linux, DirectShow on Windows. */
class DesktopVisibleCamera : VisibleCamera {
    override suspend fun listCameras(): List<String> = withContext(Dispatchers.IO) {
        if (isWindows) listDirectShow()
        else File("/dev").listFiles { f -> f.name.startsWith("video") }?.map { it.path }?.sorted().orEmpty()
    }

    private fun listDirectShow(): List<String> = runCatching {
        val exe = Loader.load(org.bytedeco.ffmpeg.ffmpeg::class.java)
        val p = ProcessBuilder(exe, "-hide_banner", "-list_devices", "true", "-f", "dshow", "-i", "dummy").redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        Regex("\"([^\"]+)\" \\(video\\)").findAll(text).map { it.groupValues[1] }.toList()
    }.getOrDefault(emptyList())

    override suspend fun open(index: Int, onFrame: (Int, Int, IntArray) -> Unit): (() -> Unit)? = withContext(Dispatchers.IO) {
        val name = listCameras().getOrNull(index) ?: return@withContext null
        val grabber = runCatching {
            (if (isWindows) FFmpegFrameGrabber("video=$name").apply { format = "dshow" } else FFmpegFrameGrabber(name).apply { format = "v4l2" }).apply {
                imageWidth = 640; imageHeight = 480
                pixelFormat = avutil.AV_PIX_FMT_BGRA // FFmpeg converts natively; the bytes already are little-endian ARGB ints
                start()
            }
        }.getOrNull() ?: return@withContext null
        val running = AtomicBoolean(true)
        thread(isDaemon = true, name = "openir-webcam") {
            try {
                while (running.get()) {
                    val f = grabber.grabImage() ?: continue
                    val w = f.imageWidth; val h = f.imageHeight
                    val buf = (f.image?.getOrNull(0) as? java.nio.ByteBuffer)?.duplicate()?.order(java.nio.ByteOrder.LITTLE_ENDIAN)?.asIntBuffer() ?: continue
                    val stride = f.imageStride / 4 // pixels per row in the buffer (may include padding)
                    val px = IntArray(w * h)
                    for (row in 0 until h) { buf.position(row * stride); buf.get(px, row * w, w) }
                    onFrame(w, h, px)
                }
            } finally { runCatching { grabber.stop(); grabber.release() } }
        }
        return@withContext { running.set(false) }
    }
}

/**
 * Windows WinUSB binding helper. Status comes from PowerShell (no admin needed); binding / restoring runs elevated
 * through a temporary .ps1 (UAC prompt). `wdi-simple.exe` (libwdi) is used when it ships in the app resources.
 */
class WindowsDriverHelperImpl : WindowsDriverHelper {
    private val wdi: File? = run {
        val dirs = listOfNotNull(System.getProperty("compose.application.resources.dir"), System.getProperty("user.dir"))
        dirs.map { File(it, "wdi-simple.exe") }.firstOrNull { it.isFile }
    }
    override val bundledWdiAvailable get() = wdi != null

    private data class Dev(val instanceId: String, val vid: Int, val pid: Int, val name: String, val service: String)

    private fun ps(script: String): String {
        val p = ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", script).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out
    }

    /** Supported cameras currently enumerated by Windows; VID/PIDs and names come from the camera driver registry. */
    private fun devices(): List<Dev> {
        val registry = CameraDriverRegistry.Default
        val filter = registry.usbIds.map { it.first }.distinct().joinToString(" -or ") { "\$_.PNPDeviceID -like 'USB\\VID_%04X&PID_*'".format(it) }
        return ps(
            "Get-CimInstance Win32_PnPEntity | Where-Object { $filter } | ForEach-Object { \$_.PNPDeviceID + '|' + \$_.Service }",
        ).lineSequence().map { it.trim() }.mapNotNull { line ->
            val parts = line.split('|')
            val id = parts[0]
            val m = Regex("VID_([0-9A-Fa-f]{4})&PID_([0-9A-Fa-f]{4})").find(id) ?: return@mapNotNull null
            val vid = m.groupValues[1].toInt(16); val pid = m.groupValues[2].toInt(16)
            val profile = registry.profileFor(vid, pid) ?: return@mapNotNull null
            Dev(id, vid, pid, profile.displayName, parts.getOrElse(1) { "" })
        }.toList()
    }

    override suspend fun status(): DriverStatus = withContext(Dispatchers.IO) {
        if (!isWindows) return@withContext DriverStatus(false, null, false, "Not running on Windows.")
        val d = devices()
        if (d.isEmpty()) return@withContext DriverStatus(false, null, false, "Looked for: " + CameraDriverRegistry.Default.profiles.joinToString { "USB %04X:%04X (%s)".format(it.vendorId, it.productId, it.displayName) })
        val svc = d.first().service.ifBlank { null }
        val ok = d.any { it.service.equals("WinUSB", true) || it.service.equals("libusbK", true) || it.service.equals("libusb0", true) }
        DriverStatus(true, svc, ok, d.joinToString("\n") { "${it.instanceId} → ${it.service.ifBlank { "no driver" }}" })
    }

    private fun runElevated(script: String): Boolean {
        val tmp = File.createTempFile("openir-driver", ".ps1").apply { writeText(script); deleteOnExit() }
        val outer = "Start-Process powershell -Verb RunAs -Wait -ArgumentList '-NoProfile','-ExecutionPolicy','Bypass','-File','${tmp.absolutePath}'"
        return runCatching {
            val p = ProcessBuilder("powershell", "-NoProfile", "-Command", outer).redirectErrorStream(true).start()
            p.inputStream.readBytes(); p.waitFor() == 0
        }.getOrDefault(false)
    }

    override suspend fun bindWinUsb(): String = withContext(Dispatchers.IO) {
        val exe = wdi ?: return@withContext "wdi-simple.exe is not bundled; use Zadig as described above."
        val devs = devices().ifEmpty { return@withContext "No supported camera detected." }
        val script = devs.joinToString("\n") { d ->
            "& '${exe.absolutePath}' --name '${d.name.replace("'", "")}' --vid 0x${"%04X".format(d.vid)} --pid 0x${"%04X".format(d.pid)} --type 0"
        }
        if (runElevated(script)) "WinUSB installation finished. Re-plug the camera, then press Check Again." else "Driver installation was canceled or failed."
    }

    override suspend fun restoreFactoryDriver(): String = withContext(Dispatchers.IO) {
        val devs = devices().ifEmpty { return@withContext "No supported camera detected." }
        val script = devs.joinToString("\n") { d ->
            "\$inf = (Get-PnpDeviceProperty -InstanceId '${d.instanceId}' -KeyName 'DEVPKEY_Device_DriverInfPath').Data\n" +
                "if (\$inf -like 'oem*') { pnputil /delete-driver \$inf /uninstall /force }\n" +
                "pnputil /remove-device '${d.instanceId}'"
        } + "\npnputil /scan-devices"
        if (runElevated(script)) "Factory driver restored. Re-plug the camera, then press Check Again." else "Restore was canceled or failed."
    }
}
