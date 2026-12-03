package com.openirstudio.platform

import androidx.compose.runtime.Composable
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.openirstudio.device.UsbTransport

enum class FileKind { PHOTO, RAW, VIDEO, DATA }

sealed interface SaveResult {
    data class Saved(val description: String) : SaveResult
    data class Failed(val message: String) : SaveResult
}

/** Writes exports directly to user-visible storage (internal, SD card, USB OTG, network share). */
interface StorageService {
    /** Human label of the default folder, e.g. "/storage/emulated/0/OpenIR" or "Pictures/OpenIR". */
    fun defaultFolderLabel(kind: FileKind, separate: Boolean = false): String
    /** Human readable name for a stored location (path or SAF URI); null means the default folder. */
    fun describe(location: String?, kind: FileKind, separate: Boolean = false): String
    /** [separate] = the user keeps photos and videos in separate sub-folders of the default root folder. */
    suspend fun write(location: String?, kind: FileKind, fileName: String, mime: String, bytes: ByteArray, separate: Boolean = false): SaveResult
    fun openFolder(location: String?, kind: FileKind, separate: Boolean = false): Boolean
    /** Opens a writable stream for streaming output such as video; the caller closes it. Null when unsupported. */
    suspend fun openOutput(location: String?, kind: FileKind, fileName: String, mime: String, separate: Boolean = false): StorageOutput? = null
}

/** A streamed export target (e.g. a video file being muxed). [finish] publishes it, [abort] deletes it. */
interface StorageOutput {
    val description: String
    /** Platform file handle usable by encoders (java.io.File path on desktop, null on Android). */
    val filePath: String?
    val stream: java.io.OutputStream
    fun finish()
    fun abort()
}

/** Android "All Files Access" (MANAGE_EXTERNAL_STORAGE): lets the app own a root-level /OpenIR folder. */
interface AllFilesAccess {
    fun isGranted(): Boolean
    /** Opens the system settings page where the user grants the permission. */
    fun request()
}

/** System folder picker (FileKit on desktop, Storage Access Framework on Android). Returns a persistable location. */
interface FolderPicker { suspend fun pickFolder(): String? }

class PlatformCapabilities(
    val dynamicColor: Boolean = false,
    val brightnessBoost: Boolean = false,
    val hotkeys: Boolean = false,
    val canInstallUsbPermissions: Boolean = false,
)

class PlatformServices(
    val usb: UsbTransport,
    val storage: StorageService,
    val folderPicker: FolderPicker,
    val capabilities: PlatformCapabilities,
    val installUsbPermissions: (suspend () -> String)? = null,
    val allFilesAccess: AllFilesAccess? = null,
)

/** Material 3 colour scheme: dynamic (Material You) on Android 12+, static M3 elsewhere. */
@Composable expect fun platformColorScheme(dark: Boolean, dynamic: Boolean): ColorScheme

/** Platform side effects while live: keep-screen-on / optional brightness boost. */
@Composable expect fun PlatformLiveEffects(brightnessBoost: Boolean)

/** Builds an ImageBitmap from packed ARGB pixels. */
expect fun argbToImageBitmap(width: Int, height: Int, argb: IntArray): ImageBitmap

/** Encodes packed ARGB pixels as PNG. */
expect fun encodePng(width: Int, height: Int, argb: IntArray): ByteArray

/** GPU sharpening stage (FSR1 RCAS / SGSR-class). Null when the platform GPU path is unavailable. */
interface GpuSharpener {
    val name: String
    /** Returns a brush that samples [image] mapped onto the rect at [origin]/[size], or null if unsupported. */
    fun brush(image: ImageBitmap, origin: Offset, size: Size, strength: Float): Brush?
}
expect fun createGpuSharpener(): GpuSharpener?

/** System Back gesture / button (Android). No-op on desktop, where Escape is handled by the key handler. */
@Composable expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)
