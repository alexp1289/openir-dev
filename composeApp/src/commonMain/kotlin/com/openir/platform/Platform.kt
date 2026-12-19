package com.openir.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.openir.device.UsbTransport
import com.openir.diag.UsbInspector

/** [CSV] = live temperature logs in `CSV/`. [VIDEO_DATA] = radiometric stream recorded beside a video (kept next to the .mp4). [DIAGNOSTICS_LOGS] / [DIAGNOSTICS_USB] = debug logs and USB IR camera reports, kept in `Diagnostics/Logs` and `Diagnostics/USB` inside the save folder. */
enum class FileKind { PHOTO, RAW, VIDEO, DATA, VIDEO_DATA, CSV, DIAGNOSTICS_LOGS, DIAGNOSTICS_USB }

/** Name of the subfolder (inside the configured save folder) that holds debug logs and USB IR camera reports. */
const val DIAGNOSTICS_DIR = "Diagnostics"
const val DIAGNOSTICS_LOGS_PATH = "$DIAGNOSTICS_DIR/Logs"
const val DIAGNOSTICS_USB_PATH = "$DIAGNOSTICS_DIR/USB"

/** Subfolder path (relative to the save folder) for diagnostics kinds, null for every other kind. */
val FileKind.diagnosticsPath: String?
    get() = when (this) {
        FileKind.DIAGNOSTICS_LOGS -> DIAGNOSTICS_LOGS_PATH
        FileKind.DIAGNOSTICS_USB -> DIAGNOSTICS_USB_PATH
        else -> null
    }

/** Name of the root folder OpenIR owns: `/OpenIR` (All Files Access) or `Downloads/OpenIR` (MediaStore fallback). */
const val OPENIR_ROOT_DIR = "OpenIR"
const val PHOTOS_DIR = "Photos"
const val VIDEOS_DIR = "Videos"
const val CSV_DIR = "CSV"

/**
 * Path of the folder for [kind], relative to the save root (`""` = the root itself). Photos always live in `Photos/`, videos in `Videos/`
 * and diagnostics in `Diagnostics/...`, identically for every root (`/OpenIR`, `Downloads/OpenIR`, a picked folder or SD card).
 */
fun openIrRelativeDir(kind: FileKind): String = when (kind) {
    FileKind.PHOTO, FileKind.RAW -> PHOTOS_DIR
    FileKind.VIDEO, FileKind.VIDEO_DATA -> VIDEOS_DIR
    FileKind.CSV -> CSV_DIR
    FileKind.DIAGNOSTICS_LOGS -> DIAGNOSTICS_LOGS_PATH
    FileKind.DIAGNOSTICS_USB -> DIAGNOSTICS_USB_PATH
    FileKind.DATA -> ""
}

sealed interface SaveResult {
    data class Saved(val description: String) : SaveResult
    data class Failed(val message: String) : SaveResult
}

/** Writes exports directly to user-visible storage (internal, SD card, USB OTG, network share). */
interface StorageService {
    /** Human label of the default folder, e.g. "/storage/emulated/0/OpenIR" or "Downloads/OpenIR". */
    fun defaultFolderLabel(kind: FileKind): String
    /** Human readable name for a stored location (path or SAF URI); null means the default folder. */
    fun describe(location: String?, kind: FileKind): String
    suspend fun write(location: String?, kind: FileKind, fileName: String, mime: String, bytes: ByteArray): SaveResult
    fun openFolder(location: String?, kind: FileKind): Boolean
    /** Opens a writable stream for streaming output such as video; the caller closes it. Null when unsupported. */
    suspend fun openOutput(location: String?, kind: FileKind, fileName: String, mime: String): StorageOutput? = null
    /** Saved photos (.png) and videos (.mp4) in the save folder(s), newest first, with their `.meta.json` info loaded. */
    suspend fun listCaptures(location: String?): List<StoredFile> = emptyList()
    /**
     * Renames [file] to [newBaseName] (extension preserved, companion .oir/.oirs/.meta.json files follow) and stores [meta].
     * Never overwrites: returns [RenameResult.Exists] when the target name is taken.
     */
    suspend fun updateCapture(location: String?, file: StoredFile, newBaseName: String, meta: CaptureMeta): RenameResult =
        RenameResult.Failed("Renaming is not supported here")
    /** Radiometric files (`.oir` snapshots and `.oirs` sequences) in the save folder(s), newest first. Never listed by [listCaptures] (they are companions of a photo / video). */
    suspend fun listRadiometric(location: String?): List<StoredFile> = emptyList()
    /** Opens [file] (a [StoredFile.id]) for random-access reading; the caller closes it. Null when it cannot be read or the platform has no read support. */
    suspend fun openInput(file: StoredFile): RandomAccessInput? = null
}

/**
 * Read-only random-access view of a stored file (a plain file, or a SAF / MediaStore document on Android), used to index and play back
 * `.oirs` sequences without loading them into memory. Implementations must be safe to call from one background thread at a time.
 */
interface RandomAccessInput {
    val size: Long
    /** Reads up to [length] bytes at [position] into [dst]; returns the number read, or -1 at / after the end of the file. */
    fun readAt(position: Long, dst: ByteArray, offset: Int, length: Int): Int
    fun close()
}

/** A streamed export target (e.g. a video file being muxed). [finish] publishes it, [abort] deletes it. */
interface StorageOutput {
    val description: String
    /** Filesystem path when the target is a plain file (desktop encoders write it directly); null otherwise. */
    val filePath: String?
    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size)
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
    /** True where the OS provides a system Back button/gesture (Android), so screens omit their own Back/Done buttons. */
    val systemBack: Boolean = false,
    /** True where the GPU shader pipeline (DDE + FSR 1 EASU / RCAS) compiles on the active GPU context: Android 13+ (AGSL) and desktop Skiko with a hardware renderer. */
    val supportsGpuShaders: Boolean = false,
)

class PlatformServices(
    val usb: UsbTransport,
    val storage: StorageService,
    val folderPicker: FolderPicker,
    val capabilities: PlatformCapabilities,
    val installUsbPermissions: (suspend () -> String)? = null,
    /** Linux only: backs the in-app "Grant USB Access" dialog. */
    val usbAccessHelper: UsbAccessHelper? = null,
    val allFilesAccess: AllFilesAccess? = null,
    /** Hardware-accelerated H.264/MP4 encoder factory (MediaCodec on Android, FFmpeg on desktop). */
    val videoEncoder: (() -> VideoEncoder)? = null,
    /** USB webcam (desktop) / device camera (Android) used by the Picture-in-Picture view. */
    val visibleCamera: VisibleCamera? = null,
    /** Lets the user pick a settings .json to import (null when unsupported). */
    val textFilePicker: TextFilePicker? = null,
    /** Windows-only WinUSB driver binding helper. */
    val windowsDriver: WindowsDriverHelper? = null,
    val reportStore: com.openir.diag.ReportStore? = null,
    /** USB device inspection for Settings → Diagnostics → USB IR Camera Info. */
    val usbInspector: UsbInspector? = null,
    /** Short audible alert for temperature alarms (null when the platform has none). */
    val alertSound: (() -> Unit)? = null,
    /** True while the host window is in split-screen / multi-window mode (Android only; always false on desktop). */
    val multiWindow: kotlinx.coroutines.flow.StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(false),
    /** False while the app is in the background (Android onStop). Open CSV logs and recordings are finalised when it turns false. Always true on desktop. */
    val appInForeground: kotlinx.coroutines.flow.StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(true),
    /** Microphone narration for video recordings (Android only; null where the platform has no narration support). */
    val microphone: MicrophoneAccess? = null,
    /** Finishes recordings even when the screen goes away, and lets the desktop window wait briefly for them when closing. */
    val finalizers: PendingFinalizers = PendingFinalizers(),
)

/** Runtime microphone permission used for narrated video recordings. */
interface MicrophoneAccess {
    /** True when the audio permission is already granted (never prompts). */
    fun isGranted(): Boolean
    /** Shows the OS permission prompt when needed. Returns true when the microphone may be used. */
    suspend fun request(): Boolean
}

/** Linux one-time USB permission setup (udev rule), shown when the camera is attached but the OS denies access. */
interface UsbAccessHelper {
    /** Exact udev rule text that grants access. */
    val rule: String
    /** Copy-paste terminal command that installs [rule] and applies it immediately. */
    val manualCommand: String
    /** Runs the setup through the native graphical password prompt (pkexec). Returns null on success, or a short reason on failure. */
    suspend fun grant(): String?
}

interface VisibleCamera {
    /** Display names of the available visible-light cameras; empty when none. */
    suspend fun listCameras(): List<String>
    /** Starts streaming camera [index] (may ask for OS permission first). Returns a stopper, or null if unavailable / denied. */
    suspend fun open(index: Int, onFrame: (width: Int, height: Int, argb: IntArray) -> Unit): (() -> Unit)?

    /**
     * True when the camera can render straight into a GPU surface drawn by [VisibleCameraSurface] (no per-frame pixel copies or CPU color conversion).
     * Platforms that return false keep using [open].
     */
    val supportsSurface: Boolean get() = false

    /**
     * GPU path. Reports the stream's [onSize] (sensor-shaped width and height) as soon as it is known, then starts streaming into the surface
     * shown by [VisibleCameraSurface]. Returns a stopper, or null if unavailable / denied. Only called when [supportsSurface] is true.
     */
    suspend fun openSurface(index: Int, onSize: (width: Int, height: Int) -> Unit): (() -> Unit)? = null
}

/** The on-screen surface for [VisibleCamera.openSurface]. [streamWidth] × [streamHeight] is the size reported through `onSize`. Draws nothing where unsupported. */
@Composable
expect fun VisibleCameraSurface(camera: VisibleCamera, modifier: Modifier, mirror: Boolean, streamWidth: Int, streamHeight: Int)

interface TextFilePicker { suspend fun pickText(title: String): String? }

data class DriverStatus(val deviceFound: Boolean, val driver: String?, val usable: Boolean, val detail: String)

interface WindowsDriverHelper {
    /** True when wdi-simple.exe ships with this build (1-click bind); otherwise the dialog falls back to Zadig guidance. */
    val bundledWdiAvailable: Boolean
    suspend fun status(): DriverStatus
    /** Binds Microsoft's WinUSB driver to the camera (elevated). */
    suspend fun bindWinUsb(): String
    /** Removes the WinUSB binding so Windows reinstalls the factory driver (elevated). */
    suspend fun restoreFactoryDriver(): String
}

/** Streaming H.264 MP4 writer. Frames carry real capture timestamps: no interpolation or duplicated frames. */
interface VideoEncoder {
    /** [width]/[height] must be even. Throws if the encoder cannot be started. */
    fun start(width: Int, height: Int, fps: Int, output: StorageOutput)
    fun addFrame(argb: IntArray, ptsUs: Long)
    /**
     * Optionally adds a microphone (AAC) track muxed in sync with the video. Call after [start] and before the first frame.
     * Returns false (video stays silent) when the platform or the microphone is unavailable.
     */
    fun enableAudio(): Boolean = false
    /**
     * Presentation time (µs since recording start) of "now" on the encoder's own monotonic reference clock, read at the moment a
     * frame is captured. Encoders that mux audio use it so video and audio share one clock. Negative = not supported: the caller's
     * own timestamp is used.
     */
    fun captureTimeUs(): Long = -1
    /** Flushes the encoder and finalises the file. */
    fun finish()
    fun abort()
}

/** Material 3 colour scheme: dynamic (Material You) on Android 12+, static M3 elsewhere. */
@Composable expect fun platformColorScheme(dark: Boolean, dynamic: Boolean): ColorScheme

/** Platform side effects while live: keep-screen-on / optional brightness boost. */
@Composable expect fun PlatformLiveEffects(brightnessBoost: Boolean, overlayOpen: Boolean)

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

/**
 * Two-pass AMD FSR 1.0 pipeline for the GPU super-resolution mode. Pass 1 ([upscaleBrush], EASU) reconstructs edges while
 * upscaling the native image; pass 2 ([sharpenEffect], RCAS) is applied to that result as a layer render effect.
 */
interface GpuSuperRes {
    val name: String
    /**
     * EASU: a brush that, painted over an output rect of [outW] x [outH] pixels at the origin, samples [image] edge-adaptively.
     * [detail] (0..1, 0 = off) runs the edge-preserving Detail Enhancement (DDE) on every source tap first, i.e. before upscaling.
     */
    fun upscaleBrush(image: ImageBitmap, outW: Int, outH: Int, detail: Float = 0f): Brush
    /** DDE only (Super Resolution off): [image] enhanced with strength [detail] (0..1) and mapped onto the rect at [origin]/[size]. */
    fun detailBrush(image: ImageBitmap, detail: Float, origin: Offset, size: Size): Brush
    /** RCAS: contrast-adaptive sharpening of the EASU output, [strength] in 0..0.5. */
    fun sharpenEffect(strength: Float): androidx.compose.ui.graphics.RenderEffect
}
/** Null when the platform cannot compile the shaders (Android < 33, software-only desktop contexts). Backs [PlatformCapabilities.supportsGpuShaders]. */
expect fun createGpuSuperRes(): GpuSuperRes?

/** System Back gesture / button (Android). No-op on desktop, where Escape is handled by the key handler. */
@Composable expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)
