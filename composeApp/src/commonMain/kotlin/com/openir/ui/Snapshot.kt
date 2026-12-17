package com.openir.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.openir.core.FrameAnalysis
import com.openir.device.CameraDeviceProfile
import com.openir.device.GainMode
import com.openir.platform.FileKind
import com.openir.platform.SaveResult
import com.openir.platform.encodePng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

private const val SNAP_SCALE = 4 // integer nearest-neighbour: every output pixel is a real sensor pixel

fun timestampName(): String {
    val t = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
    fun p(v: Int) = v.toString().padStart(2, '0')
    return "OpenIR_${t.year}-${p(t.monthNumber)}-${p(t.dayOfMonth)}_${p(t.hour)}-${p(t.minute)}-${p(t.second)}"
}

/** Renders the current view to a PNG (optionally with overlays + scale bar) and saves it. */
suspend fun capturePhoto(state: OpenIrState, measurer: TextMeasurer, density: Density): SaveResult {
    val a = state.analysis ?: return SaveResult.Failed(com.openir.platform.FriendlyMessages.NO_PICTURE_YET)
    if (state.orientationStale) return SaveResult.Failed(com.openir.platform.FriendlyMessages.ORIENTATION_BUSY)
    val img = state.mediaImage() ?: return SaveResult.Failed(com.openir.platform.FriendlyMessages.NO_PICTURE_YET)
    val s = state.settings
    val w = a.frame.profile.width * SNAP_SCALE; val h = a.frame.profile.height * SNAP_SCALE
    // The rendered image can be wider than w (scale-bar strip), so encode with the true row stride.
    val (pixels, outW) = renderSnapshotSized(state, a, img, w, h, measurer, density)
    val name = timestampName()
    val png = withContext(Dispatchers.Default) { encodePng(outW, h, pixels) }
    val res = state.services.storage.write(s.photoFolder, FileKind.PHOTO, "$name.png", "image/png", png)
    if (res is SaveResult.Saved && s.saveRawSidecar) {
        val rf = state.rawFrame ?: a.frame // always the genuine, unfiltered sensor matrix
        val oir = OirFile.encode(rf.profile, rf.gain, rf.raw)
        state.services.storage.write(s.photoFolder, FileKind.RAW, "$name.oir", "application/octet-stream", oir)
    }
    if (res is SaveResult.Saved && s.saveRadiometricJson) {
        // Full Celsius matrix + camera / emissivity metadata (the displayed frame, user calibration and environment applied).
        val json = withContext(Dispatchers.Default) { radiometricJson(state, a) }
        state.services.storage.write(s.photoFolder, FileKind.RAW, "$name${com.openir.core.RadiometricSidecar.SUFFIX}", "application/json", json.encodeToByteArray())
    }
    if (res is SaveResult.Saved) {
        state.filesVersion++
        if (s.promptRename) state.promptRenameFor("$name.png")
    }
    return res
}

/** Builds the `.radiometric.json` sidecar for the frame in [a]. */
internal fun radiometricJson(state: OpenIrState, a: FrameAnalysis): String {
    val f = a.frame; val p = f.profile; val s = state.settings
    val cal = s.calibration(p.id, f.gain); val env = s.environment
    val celsius = DoubleArray(f.raw.size) { state.celsius(f.raw[it]) }
    val info = com.openir.core.RadiometricSidecar.Info(
        p.id, p.displayName, p.manufacturer, p.vendorId, p.productId, f.gain.label, p.width, p.height, s.orientation,
        env.emissivity, env.reflectedC, env.distanceM, env.humidityPct, cal.slope, cal.offsetC,
        com.openir.AppInfo.VERSION, Clock.System.now().toString(),
    )
    return com.openir.core.RadiometricSidecar.encode(info, celsius)
}

internal fun renderSnapshot(
    state: OpenIrState, a: FrameAnalysis, img: ImageBitmap, w: Int, h: Int, measurer: TextMeasurer, density: Density,
    plan: com.openir.core.MediaExportPlan = state.settings.mediaExportPlan,
): IntArray = renderSnapshotSized(state, a, img, w, h, measurer, density, plan).first

/** Returns the packed ARGB pixels and the actual output width (image width plus optional scale-bar strip). */
internal fun renderSnapshotSized(
    state: OpenIrState, a: FrameAnalysis, img: ImageBitmap, w: Int, h: Int, measurer: TextMeasurer, density: Density,
    plan: com.openir.core.MediaExportPlan = state.settings.mediaExportPlan,
): Pair<IntArray, Int> {
    val s = state.settings
    val overlays = plan.overlays; val withBar = plan.scaleBar
    val barW = if (withBar) (w * 0.16f).toInt() and 1.inv() else 0 // even width: required by H.264 for video frames
    val total = IntSize(w + barW, h)
    val out = ImageBitmap(total.width, total.height)
    val scope = CanvasDrawScope()
    val unitPx = w / 640f // overlays scale with output size
    scope.draw(density, LayoutDirection.Ltr, Canvas(out), Size(total.width.toFloat(), total.height.toFloat())) {
        drawRect(androidx.compose.ui.graphics.Color.Black)
        drawImage(img, dstOffset = IntOffset.Zero, dstSize = IntSize(w, h), filterQuality = FilterQuality.None)
        if (overlays) {
            val style = MarkerStyle(s.unit, s.decimals, s.showCenterSpot, s.showHotSpot && s.showSpots, s.showColdSpot && s.showSpots, s.showAverage, unitPx)
            drawMarkers(a, Rect(Offset.Zero, Size(w.toFloat(), h.toFloat())), style, state::celsius, measurer)
            val whole = Rect(Offset.Zero, Size(w.toFloat(), h.toFloat()))
            val two = s.spot2Enabled
            if (s.showSpots) state.customSpot?.let { drawCustomSpot(a, it, whole, style, state::spotCelsius, state.spotEmissivity, measurer, tag = if (two) "S1" else null) }
            if (s.showSpots && two) state.customSpot2?.let { drawCustomSpot(a, it, whole, style, state::celsius, s.environment.emissivity, measurer, tag = "S2", color = Spot2Color,
                suffix = state.spotDeltaC?.let { d -> "ΔT " + com.openir.core.SpotDelta.format(s.unit, d, s.decimals) }) }
            val spotPlacer = com.openir.core.SpotLabelPlacer()
            val sp = state.spots
            for (i in sp.points.indices) {
                val p = sp.points[i]
                drawCustomSpot(a, Offset(p.x, p.y), whole, style, state::celsius, s.environment.emissivity, measurer, tag = sp.labelAt(i), placer = spotPlacer)
            }
            state.roi?.let { drawRoi(a, it, whole, style, state::celsius, measurer) }
            // Line profile: burned in only with the other overlays (no cursor, no plot panel); the stats come from this frame's own matrix.
            if (com.openir.core.LineProbe.visible(state.line, s.showSpots, two, plan)) state.line?.let { l ->
                drawLineProbe(l, com.openir.core.LineProfile().also { it.fill(a.frame.raw, a.frame.profile.width, a.frame.profile.height, l, state::celsius) }, a.frame.profile.width, a.frame.profile.height, whole, style, measurer)
            }
            if (barW > 0) {
                val bar = Rect(Offset(w + barW * 0.62f, h * 0.06f), Size(barW * 0.18f, h * 0.88f))
                drawScaleBar(bar, s.palette, s.invertPalette, if (state.baselineActive) com.openir.core.BaselineDelta.signed(s.unit, state.baselineHalfC.toDouble(), s.decimals) else s.unit.format(state.celsius(state.spanHi), s.decimals),
                    if (state.baselineActive) com.openir.core.BaselineDelta.signed(s.unit, -state.baselineHalfC.toDouble(), s.decimals) else s.unit.format(state.celsius(state.spanLo), s.decimals), style, measurer)
            }
        }
    }
    val px = IntArray(total.width * total.height)
    out.readPixels(px, 0, 0, total.width, total.height)
    return px to total.width
}

/** `.oir` raw radiometric sidecar: "OIR1" | model id | width | height | gain | uint16-LE matrix. */
object OirFile {
    fun encode(profile: CameraDeviceProfile, gain: GainMode, raw: IntArray): ByteArray {
        val id = profile.id.encodeToByteArray()
        val header = ByteArray(4 + 1 + id.size + 2 + 2 + 1)
        "OIR1".encodeToByteArray().copyInto(header)
        header[4] = id.size.toByte(); id.copyInto(header, 5)
        var o = 5 + id.size
        header[o++] = profile.width.toByte(); header[o++] = (profile.width shr 8).toByte()
        header[o++] = profile.height.toByte(); header[o++] = (profile.height shr 8).toByte()
        header[o] = gain.ordinal.toByte()
        val body = ByteArray(raw.size * 2)
        for (i in raw.indices) { body[2 * i] = raw[i].toByte(); body[2 * i + 1] = (raw[i] shr 8).toByte() }
        return header + body
    }
}
