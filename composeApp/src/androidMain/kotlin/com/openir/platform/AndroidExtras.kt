package com.openir.platform

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.media.ImageReader
import android.view.Surface
import android.view.TextureView
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** Storage Access Framework file picker used to import a settings .json. */
class AndroidTextFilePicker(private val activity: ComponentActivity) : TextFilePicker {
    private var pending: CompletableDeferred<Uri?>? = null
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { pending?.complete(it) }

    override suspend fun pickText(title: String): String? {
        val d = CompletableDeferred<Uri?>()
        pending = d
        launcher.launch(arrayOf("application/json", "text/plain", "*/*"))
        val uri = d.await() ?: return null
        return withContext(Dispatchers.IO) { runCatching { activity.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } }.getOrNull() }
    }
}

/** Runtime RECORD_AUDIO permission for narrated video. Must be constructed in Activity.onCreate (registers the launcher). */
class AndroidMicrophoneAccess(private val activity: ComponentActivity) : MicrophoneAccess {
    private var pending: CompletableDeferred<Boolean>? = null
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { pending?.complete(it) }

    override fun isGranted() = activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override suspend fun request(): Boolean {
        if (isGranted()) return true
        val d = CompletableDeferred<Boolean>()
        pending = d
        launcher.launch(Manifest.permission.RECORD_AUDIO)
        return d.await()
    }
}

/** Device camera (Camera2) for the Picture-in-Picture view. Asks for the CAMERA permission only when first enabled. */
@SuppressLint("MissingPermission")
class AndroidVisibleCamera(private val activity: ComponentActivity) : VisibleCamera {
    private val manager = activity.getSystemService(android.content.Context.CAMERA_SERVICE) as CameraManager
    private var permission: CompletableDeferred<Boolean>? = null
    private val permissionLauncher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { permission?.complete(it) }

    /** Rear-facing cameras only: the Picture-in-Picture view is for pointing at the same scene as the thermal camera, so front cameras are never offered. */
    private fun ids(): List<String> = runCatching {
        manager.cameraIdList.filter { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
    }.getOrDefault(emptyList())

    override suspend fun listCameras(): List<String> = ids().mapIndexed { i, _ -> "Rear camera ${i + 1}" }

    private suspend fun ensurePermission(): Boolean {
        if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) return true
        val d = CompletableDeferred<Boolean>()
        permission = d
        permissionLauncher.launch(Manifest.permission.CAMERA)
        return d.await()
    }

    /**
     * Picks the stream size from what the selected lens reports it can output (YUV_420_888), so each lens is shown at its own native shape.
     * Takes the smallest size with a long edge of at least 640 px (the window is small and every pixel is converted on the CPU, so more only costs frame rate), preferring the lens's
     * full-sensor aspect ratio. Falls back to 640×480 when the camera reports nothing usable.
     */
    private fun previewSize(id: String, surface: Boolean = false): Pair<Int, Int> = runCatching {
        val ch = manager.getCameraCharacteristics(id)
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = (if (surface) map?.getOutputSizes(SurfaceTexture::class.java) else map?.getOutputSizes(ImageFormat.YUV_420_888)).orEmpty().toList()
        if (sizes.isEmpty()) return@runCatching 640 to 480
        val active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val sensorAspect = if (active != null && active.height() > 0) active.width().toDouble() / active.height() else 4.0 / 3
        // Smallest size whose long edge is at least 640 px: the window is small, and every extra pixel only costs frame rate.
        val usable = sizes.filter { it.width >= 160 && it.height >= 120 }.ifEmpty { sizes.toList() }
        val native = usable.filter { kotlin.math.abs(it.width.toDouble() / it.height - sensorAspect) < 0.03 }.ifEmpty { usable }
        val big = native.filter { maxOf(it.width, it.height) >= (if (surface) 1280 else 640) } // the GPU path costs no CPU per pixel, so it can be sharper
        val best = if (big.isNotEmpty()) big.minBy { it.width * it.height } else native.maxBy { it.width * it.height }
        best.width to best.height
    }.getOrDefault(640 to 480)

    // ---- GPU path: the camera renders straight into a TextureView; no pixel ever visits the CPU -------------------------------------------

    override val supportsSurface = true
    private var texView: TextureView? = null
    private var bufW = 0
    private var bufH = 0

    /** The one preview view, created on first use (main thread) and reused across starts. */
    fun previewView(): TextureView = texView ?: TextureView(activity).also { tv ->
        tv.isOpaque = true
        tv.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> applyTransform(v as TextureView) }
        texView = tv
    }

    /**
     * Turns the camera buffer upright for the current display rotation (the framework already rotates it to the device's natural orientation, so only
     * landscape needs a correction) and keeps it filling the view without stretching. Re-run on every layout and rotation.
     */
    fun applyTransform(tv: TextureView, w: Int = bufW, h: Int = bufH) {
        val vw = tv.width.toFloat(); val vh = tv.height.toFloat()
        if (vw <= 0f || vh <= 0f || w <= 0 || h <= 0) return
        @Suppress("DEPRECATION")
        val rotation = runCatching { activity.windowManager.defaultDisplay.rotation }.getOrDefault(Surface.ROTATION_0)
        val m = Matrix()
        val cx = vw / 2f; val cy = vh / 2f
        when (rotation) {
            Surface.ROTATION_90, Surface.ROTATION_270 -> {
                val view = RectF(0f, 0f, vw, vh)
                val buffer = RectF(0f, 0f, h.toFloat(), w.toFloat())
                buffer.offset(cx - buffer.centerX(), cy - buffer.centerY())
                m.setRectToRect(view, buffer, Matrix.ScaleToFit.FILL)
                val scale = maxOf(vh / h, vw / w)
                m.postScale(scale, scale, cx, cy)
                m.postRotate(90f * (rotation - 2), cx, cy)
            }
            Surface.ROTATION_180 -> m.postRotate(180f, cx, cy)
        }
        tv.setTransform(m)
    }

    private suspend fun awaitTexture(tv: TextureView): SurfaceTexture = suspendCancellableCoroutine { cont ->
        tv.surfaceTexture?.takeIf { tv.isAvailable }?.let { cont.resume(it); return@suspendCancellableCoroutine }
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) { if (cont.isActive) cont.resume(st) }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        cont.invokeOnCancellation { tv.surfaceTextureListener = null }
    }

    override suspend fun openSurface(index: Int, onSize: (Int, Int) -> Unit): (() -> Unit)? {
        if (!ensurePermission()) return null
        val rear = ids()
        val id = rear.getOrNull(index) ?: rear.firstOrNull() ?: return null
        val (w, h) = previewSize(id, surface = true)
        bufW = w; bufH = h
        onSize(w, h) // lets the window compose (and its view attach) before the camera needs its surface
        val tv = withContext(Dispatchers.Main) { previewView() }
        val texture = withTimeoutOrNull(3000) { awaitTexture(tv) } ?: return null
        texture.setDefaultBufferSize(w, h)
        val surface = Surface(texture)
        val thread = HandlerThread("openir-camera").also { it.start() }
        val handler = Handler(thread.looper)
        val device = suspendCoroutine<CameraDevice?> { cont ->
            var done = false
            runCatching {
                manager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) { if (!done) { done = true; cont.resume(camera) } }
                    override fun onDisconnected(camera: CameraDevice) { camera.close(); if (!done) { done = true; cont.resume(null) } }
                    override fun onError(camera: CameraDevice, error: Int) { camera.close(); if (!done) { done = true; cont.resume(null) } }
                }, handler)
            }.onFailure { if (!done) { done = true; cont.resume(null) } }
        }
        fun releaseAll(session: CameraCaptureSession?) { runCatching { session?.close() }; runCatching { device?.close() }; runCatching { surface.release() }; thread.quitSafely() }
        if (device == null) { releaseAll(null); return null }
        val session = suspendCoroutine<CameraCaptureSession?> { cont ->
            runCatching {
                @Suppress("DEPRECATION")
                device.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        runCatching { s.setRepeatingRequest(device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(surface) }.build(), null, handler) }
                        cont.resume(s)
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) { cont.resume(null) }
                }, handler)
            }.onFailure { cont.resume(null) }
        }
        if (session == null) { releaseAll(null); return null }
        withContext(Dispatchers.Main) { applyTransform(tv) }
        return { releaseAll(session) }
    }

    override suspend fun open(index: Int, onFrame: (Int, Int, IntArray) -> Unit): (() -> Unit)? {
        if (!ensurePermission()) return null
        val rear = ids()
        // A saved index from before front cameras were removed may be out of range: fall back to the first rear camera.
        val id = rear.getOrNull(index) ?: rear.firstOrNull() ?: return null
        val thread = HandlerThread("openir-camera").also { it.start() }
        val handler = Handler(thread.looper)
        val device = suspendCoroutine<CameraDevice?> { cont ->
            var done = false
            runCatching {
                manager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) { if (!done) { done = true; cont.resume(camera) } }
                    override fun onDisconnected(camera: CameraDevice) { camera.close(); if (!done) { done = true; cont.resume(null) } }
                    override fun onError(camera: CameraDevice, error: Int) { camera.close(); if (!done) { done = true; cont.resume(null) } }
                }, handler)
            }.onFailure { if (!done) { done = true; cont.resume(null) } }
        }
        if (device == null) { thread.quitSafely(); return null }

        val (w, h) = previewSize(id)
        val sensorOrientation = runCatching { manager.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION) }.getOrNull() ?: 90
        var px = IntArray(0); var ya = ByteArray(0); var ua = ByteArray(0); var va = ByteArray(0) // reused every frame (handler thread only)
        val reader = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 2)
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                // Re-read the display rotation for every frame so the preview follows the phone through portrait, landscape and reverse rotations.
                @Suppress("DEPRECATION")
                val displayDegrees = when (runCatching { activity.windowManager.defaultDisplay.rotation }.getOrDefault(0)) {
                    android.view.Surface.ROTATION_90 -> 90
                    android.view.Surface.ROTATION_180 -> 180
                    android.view.Surface.ROTATION_270 -> 270
                    else -> 0
                }
                // Rear-facing sensors: clockwise rotation that makes the image upright for the current display.
                val turn = ((sensorOrientation - displayDegrees) % 360 + 360) % 360
                // Half-resolution output: one source pixel per 2×2 block (with its own chroma sample). That is a quarter of the work and still
                // plenty for a window a quarter of the screen wide.
                val ow = w / 2; val oh = h / 2
                if (px.size != ow * oh) px = IntArray(ow * oh)
                val y = img.planes[0]; val u = img.planes[1]; val v = img.planes[2]
                // Copy each plane out of its direct buffer in one bulk call into reused arrays; byte-by-byte reads and per-frame allocation are slow.
                if (ya.size < y.buffer.remaining()) ya = ByteArray(y.buffer.remaining())
                if (ua.size < u.buffer.remaining()) ua = ByteArray(u.buffer.remaining())
                if (va.size < v.buffer.remaining()) va = ByteArray(v.buffer.remaining())
                y.buffer.get(ya, 0, y.buffer.remaining()); u.buffer.get(ua, 0, u.buffer.remaining()); v.buffer.get(va, 0, v.buffer.remaining())
                val ys = y.rowStride; val yp = y.pixelStride
                val us = u.rowStride; val up = u.pixelStride
                val vs = v.rowStride; val vp = v.pixelStride
                for (row in 0 until oh) {
                    val yRow = row * 2 * ys
                    val uRow = row * us
                    val vRow = row * vs
                    for (col in 0 until ow) {
                        val yy = 298 * ((ya[yRow + col * 2 * yp].toInt() and 0xFF) - 16) + 128
                        val cu = (ua[uRow + col * up].toInt() and 0xFF) - 128
                        val cv = (va[vRow + col * vp].toInt() and 0xFF) - 128
                        var rr = (yy + 409 * cv) shr 8; if (rr < 0) rr = 0 else if (rr > 255) rr = 255
                        var gg = (yy - 100 * cu - 208 * cv) shr 8; if (gg < 0) gg = 0 else if (gg > 255) gg = 255
                        var bb = (yy + 516 * cu) shr 8; if (bb < 0) bb = 0 else if (bb > 255) bb = 255
                        val dst = when (turn) {
                            90 -> col * oh + (oh - 1 - row)
                            180 -> (oh - 1 - row) * ow + (ow - 1 - col)
                            270 -> (ow - 1 - col) * oh + row
                            else -> row * ow + col
                        }
                        px[dst] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                    }
                }
                // Quarter turns swap width and height, so the aspect ratio (and the PiP box built from it) tracks orientation.
                // (Android copies the pixels into a Bitmap inside onFrame, so the buffer is safely reused for the next frame.)
                if (turn == 90 || turn == 270) onFrame(oh, ow, px) else onFrame(ow, oh, px)
            } finally { img.close() }
        }, handler)

        val session = suspendCoroutine<CameraCaptureSession?> { cont ->
            runCatching {
                @Suppress("DEPRECATION")
                device.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        runCatching {
                            val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(reader.surface) }.build()
                            s.setRepeatingRequest(req, null, handler)
                        }
                        cont.resume(s)
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) { cont.resume(null) }
                }, handler)
            }.onFailure { cont.resume(null) }
        }
        fun close() { runCatching { session?.close() }; runCatching { device.close() }; runCatching { reader.close() }; thread.quitSafely() }
        if (session == null) { close(); return null }
        return { close() }
    }
}

/** Hosts the camera's GPU preview ([TextureView]) inside Compose. The preview is mirrored and kept upright by [AndroidVisibleCamera.applyTransform]. */
@androidx.compose.runtime.Composable
actual fun VisibleCameraSurface(camera: VisibleCamera, modifier: Modifier, mirror: Boolean, streamWidth: Int, streamHeight: Int) {
    val cam = camera as? AndroidVisibleCamera ?: return
    AndroidView(
        factory = { cam.previewView() },
        modifier = modifier,
        update = { v -> v.scaleX = if (mirror) -1f else 1f; cam.applyTransform(v, streamWidth, streamHeight) },
    )
}
