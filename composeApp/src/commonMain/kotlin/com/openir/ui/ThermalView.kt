package com.openir.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.openir.core.Palette
import com.openir.diag.DiagnosticLogger
import com.openir.platform.GpuSuperRes
import com.openir.platform.createGpuSharpener
import com.openir.platform.createGpuSuperRes
import com.openir.settings.SUPER_RES_FACTOR
import com.openir.settings.SuperResMode
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer

/**
 * Full-bleed thermal canvas that fits the active camera's exact width:height (whatever the sensor, e.g. 4:3 or 5:4) inside
 * the view with black letterbox / pillarbox bars. Dimensions come from the frame's profile every frame, so swapping cameras
 * re-plans the viewport; overlays and taps map through [ScalePlan.dst] only.
 */
@Composable
fun ThermalView(state: OpenIrState, modifier: Modifier = Modifier, hud: HudController? = null, onPlan: (ScalePlan?) -> Unit = {}) {
    val settings = state.settings
    val measurer = rememberTextMeasurer(cacheSize = OVERLAY_TEXT_CACHE)
    val density = LocalDensity.current.density
    val sharpener = remember { runCatching { createGpuSharpener() }.getOrNull() }
    val gpuSuperRes = remember { runCatching { createGpuSuperRes() }.getOrNull() }
    val srLayer = rememberGraphicsLayer()
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val frame = state.frame
    val plan = if (frame != null && viewSize.width > 0) planScale(
        viewSize.width.toFloat(), viewSize.height.toFloat(), density, frame.profile.width, frame.profile.height,
        settings.scalingMode, sharpener != null,
    ) else null
    onPlan(plan)
    // Scale bar (and, in landscape, the shutter rail) sit at the right edge: spot labels / S1 stay clear of them.
    val landscape = viewSize.width > viewSize.height
    val multiWindow by state.services.multiWindow.collectAsState()
    val reservePx = pipReservePx(multiWindow, settings.showScaleBar, landscape, density)
    // Re-clamp an existing S1 (e.g. after rotation, or enabling the scale bar) so it never sits under the bar.
    LaunchedEffect(plan?.dst, reservePx, settings.userSpotX) {
        val pl = plan ?: return@LaunchedEffect; val f = frame ?: return@LaunchedEffect
        if (settings.userSpotX >= 0) {
            val (cx, cy) = clampSpotToVisible(settings.userSpotX, settings.userSpotY, pl.dst, viewSize.width.toFloat(), reservePx, f.profile.width, f.profile.height, 6f * density)
            if (cx != settings.userSpotX || cy != settings.userSpotY) state.setUserSpot(cx, cy)
        }
    }

    // Last drawn S1 temperature pill (plain holder, written during draw, read by the tap handler).
    val pillHolder = remember { arrayOfNulls<androidx.compose.ui.geometry.Rect>(1) }
    val spotPlacer = remember { com.openir.core.SpotLabelPlacer() }
    // Picture-in-Picture clearance follows the HUD (bar, shutter row, plots, Show Controls) and eases in and out with it.
    val pipClearanceDp by androidx.compose.animation.core.animateFloatAsState(hud?.pipClearanceDp ?: 0f, androidx.compose.animation.core.tween(200))
    val ld = androidx.compose.ui.platform.LocalLayoutDirection.current
    val insets = androidx.compose.foundation.layout.WindowInsets.safeDrawing
    val dens = LocalDensity.current
    val planNow by rememberUpdatedState(plan)
    val multiWindowNow by rememberUpdatedState(multiWindow)
    Canvas(
        modifier.fillMaxSize().onSizeChanged { viewSize = it }.pointerInput("lineHover") {
            // Desktop mouse hover only (touch never produces a hover): with a line active, the cursor follows the pointer's projection
            // onto the line while no button is down. Presses / drags stay with the gesture handler below; nothing is consumed.
            awaitPointerEventScope {
                while (true) {
                    val ev = awaitPointerEvent()
                    if (ev.type != PointerEventType.Move) continue
                    val c = ev.changes[0]
                    if (c.type != PointerType.Mouse || c.pressed || multiWindowNow) continue
                    val l = state.line ?: continue
                    val d = planNow?.dst ?: continue
                    if (!com.openir.core.LineProbe.visible(l, settings.showSpots, settings.spot2Enabled) || !d.contains(c.position)) continue
                    state.hoverLineCursor(com.openir.core.LineGeometry.project(
                        c.position.x, c.position.y, d.left + l.a.x * d.width, d.top + l.a.y * d.height, d.left + l.b.x * d.width, d.top + l.b.y * d.height))
                }
            }
        }.pointerInput(Unit) {
            // Keyed on Unit: keying on the per-frame state restarted this block every ~40 ms and cancelled taps mid-gesture.
            // Never consumes events; only a clean click or tap acts (and never the press that woke the HUD).
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                // Wake-up tap rule: a press that revealed an idle-hidden HUD never touches the spot marker.
                if (multiWindowNow) return@awaitEachGesture
                val wakeOnly = hud?.pressWokeHud == true
                val secondary = down.type == PointerType.Mouse && currentEvent.buttons.isSecondaryPressed
                val primary = down.type != PointerType.Mouse || currentEvent.buttons.isPrimaryPressed
                if (!secondary && !primary) return@awaitEachGesture
                if (!settings.spot2Enabled) {
                    val pl0 = planNow ?: return@awaitEachGesture
                    if (!settings.showSpots && !secondary) return@awaitEachGesture
                    measureGesture(down, secondary, pl0, state, density)
                    return@awaitEachGesture
                }
                var ok = true
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (ev.changes.size > 1 || c.isConsumed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) { ok = false; break }
                    if (!c.pressed) break
                }
                if (!ok || wakeOnly) return@awaitEachGesture
                val pl = planNow ?: return@awaitEachGesture
                val p = down.position
                if (!pl.dst.contains(p)) return@awaitEachGesture
                val nx = ((p.x - pl.dst.left) / pl.dst.width).coerceIn(0f, 1f)
                val ny = ((p.y - pl.dst.top) / pl.dst.height).coerceIn(0f, 1f)
                DiagnosticLogger.i("UI", "Thermal tap at (${p.x.toInt()}, ${p.y.toInt()}) -> normalized (${fmt2(nx)}, ${fmt2(ny)})")
                if (!settings.showSpots && !secondary) settings.showSpots = true
                val cur = state.customSpot
                val cur2 = state.customSpot2
                val two = settings.spot2Enabled
                fun at(o: Offset) = Offset(pl.dst.left + o.x * pl.dst.width, pl.dst.top + o.y * pl.dst.height)
                if (secondary) { state.dismissCustomSpot(); state.dismissSpot2(); DiagnosticLogger.i("Spot", "Custom spots dismissed (right-click)"); return@awaitEachGesture }
                if (cur != null && pillHolder[0]?.inflate(4f * density)?.contains(p) == true) {
                    state.surfacePicker = SurfaceTarget.SPOT
                    DiagnosticLogger.i("Spot", "S1 surface picker opened (tap on temperature pill)")
                    return@awaitEachGesture
                }
                if (cur != null && (at(cur) - p).getDistance() <= 28f * density) { state.dismissCustomSpot(); DiagnosticLogger.i("Spot", "Custom spot dismissed (tap on marker)"); return@awaitEachGesture }
                if (two && cur2 != null && (at(cur2) - p).getDistance() <= 28f * density) { state.dismissSpot2(); DiagnosticLogger.i("Spot", "S2 dismissed (tap on marker)"); return@awaitEachGesture }
                if (two) {
                    // First tap places S1, the second places S2; afterwards a tap moves whichever spot is closer.
                    val target = Offset(nx, ny)
                    when {
                        cur == null -> state.placeCustomSpot(target)
                        cur2 == null -> state.placeSpot2(target)
                        (at(cur2) - p).getDistance() < (at(cur) - p).getDistance() -> state.placeSpot2(target)
                        else -> state.placeCustomSpot(target)
                    }
                    DiagnosticLogger.i("Spot", "Spot placed/moved at normalized (${fmt2(nx)}, ${fmt2(ny)}) with S2 enabled")
                    return@awaitEachGesture
                }
                // Frame is already flip-corrected, so displayed position maps straight to normalised frame space.
                state.placeCustomSpot(Offset(nx, ny))
                DiagnosticLogger.i("Spot", "Custom spot S1 ${if (cur == null) "placed" else "moved"} at normalized (${fmt2(nx)}, ${fmt2(ny)})")
            }
        },
    ) {
        drawRect(Color.Black)
        val img = state.image
        val a = state.analysis
        if (img == null || plan == null || a == null) return@Canvas
        val srMode = state.superRes
        val srImage = state.superResImage
        // Super Resolution (Off / CPU / GPU) and Detail Enhancement (Off / CPU / GPU) are independent. CPU DDE is already baked into
        // displayImage (and the CPU 2x image); GPU DDE runs in the shader, before EASU when Super Resolution is GPU.
        val gpuDde = if (state.ddeMode == com.openir.settings.DdeMode.GPU) state.ddeStrength else 0f
        val native = state.displayImage ?: img
        val drewGpu = gpuSuperRes != null && when {
            srMode == SuperResMode.GPU -> runCatching { drawGpuSuperRes(gpuSuperRes, srLayer, native, plan, gpuDde) }.getOrDefault(false)
            gpuDde > 0f -> runCatching {
                val shown = if (srMode == SuperResMode.CPU && srImage != null) srImage else native
                drawRect(gpuSuperRes.detailBrush(shown, gpuDde, plan.dst.topLeft, plan.dst.size), plan.dst.topLeft, plan.dst.size); true
            }.getOrDefault(false)
            else -> false
        }
        if (!drewGpu) {
            if (srMode == SuperResMode.CPU && srImage != null) {
                // Display-only 2x image; bicubic resampling to the fitted rect. Measurements still use the native matrix.
                drawImage(srImage, dstOffset = IntOffset(plan.dst.left.toInt(), plan.dst.top.toInt()),
                    dstSize = IntSize(plan.dst.width.toInt(), plan.dst.height.toInt()), filterQuality = FilterQuality.High)
            } else drawThermal(native, plan, sharpener?.let { s -> { s.brush(native, plan.dst.topLeft, plan.dst.size, plan.sharpenStrength) } })
        }
        if (settings.pipEnabled) state.visible.image?.let { vis ->
            com.openir.core.PipLayout.plan(
                size.width, size.height, density,
                insets.getLeft(dens, ld).toFloat(), insets.getTop(dens).toFloat(), insets.getRight(dens, ld).toFloat(), insets.getBottom(dens).toFloat(),
                pipClearanceDp * density, reservePx, com.openir.core.PipLayout.boxAspect(size.width, size.height),
            )?.let { box -> drawVisible(vis, settings.pipMirror, box) }
        }
        val style = MarkerStyle(settings.unit, settings.decimals, settings.showCenterSpot, settings.showHotSpot && settings.showSpots, settings.showColdSpot && settings.showSpots, settings.showAverage, density,
            rightReserve = reservePx)
        drawMarkers(a, plan.dst, style, state::celsius, measurer)
        pillHolder[0] = null
        val two = settings.spot2Enabled
        if (settings.showSpots) {
            spotPlacer.reset()
            val sp = state.spots
            for (i in sp.points.indices) {
                val p = sp.points[i]
                drawCustomSpot(a, Offset(p.x, p.y), plan.dst, style, state::celsius, settings.environment.emissivity, measurer, tag = sp.labelAt(i), placer = spotPlacer)
            }
            state.roi?.let { drawRoi(a, it, plan.dst, style, state::celsius, measurer, state.roiCache, state.radiometryKeyStable(), state.radiometryLut(), state.measurementEpoch.value) }
        }
        if (com.openir.core.LineProbe.visible(state.line, settings.showSpots, two)) {
            val l = state.line; val prof = state.lineProfile()
            if (l != null && prof != null) drawLineProbe(l, prof, a.frame.profile.width, a.frame.profile.height, plan.dst, style, measurer, state.lineCursor)
        }
        if (settings.showSpots) state.customSpot?.let { drawCustomSpot(a, it, plan.dst, style, state::spotCelsius, state.spotEmissivity, measurer, tag = if (two) "S1" else null)?.let { pillHolder[0] = it } }
        if (settings.showSpots && two) state.customSpot2?.let { drawCustomSpot(a, it, plan.dst, style, state::celsius, settings.environment.emissivity, measurer, tag = "S2", color = Spot2Color,
            suffix = state.spotDeltaC?.let { d -> "ΔT " + com.openir.core.SpotDelta.format(settings.unit, d, settings.decimals) }) }
    }
}

/**
 * Two-pass FSR 1.0: EASU paints the native image at [SUPER_RES_FACTOR]x into an offscreen layer, whose RCAS render effect
 * sharpens that result; the layer is then fitted into [ScalePlan.dst]. Returns false if the layer could not be drawn.
 */
private fun DrawScope.drawGpuSuperRes(sr: GpuSuperRes, layer: GraphicsLayer, img: androidx.compose.ui.graphics.ImageBitmap, plan: ScalePlan, detail: Float): Boolean {
    val ow = img.width * SUPER_RES_FACTOR; val oh = img.height * SUPER_RES_FACTOR
    layer.renderEffect = sr.sharpenEffect(plan.sharpenStrength)
    layer.record(this, layoutDirection, IntSize(ow, oh)) { drawRect(sr.upscaleBrush(img, ow, oh, detail), size = Size(ow.toFloat(), oh.toFloat())) }
    val k = plan.dst.width / ow
    withTransform({ translate(plan.dst.left, plan.dst.top); scale(k, k, Offset.Zero) }) { drawLayer(layer) }
    return true
}

private fun DrawScope.drawThermal(img: androidx.compose.ui.graphics.ImageBitmap, plan: ScalePlan, gpuBrush: (() -> androidx.compose.ui.graphics.Brush?)?) {
    val dstOffset = IntOffset(plan.dst.left.toInt(), plan.dst.top.toInt())
    val dstSize = IntSize(plan.dst.width.toInt(), plan.dst.height.toInt())
    if (plan.tier == UpscaleTier.GPU && gpuBrush != null) {
        val brush = runCatching { gpuBrush() }.getOrNull()
        if (brush != null) {
            drawRect(brush, plan.dst.topLeft, plan.dst.size)
            return
        }
    }
    val quality = if (plan.tier == UpscaleTier.NEAREST) FilterQuality.None else FilterQuality.High
    drawImage(img, dstOffset = dstOffset, dstSize = dstSize, filterQuality = quality)
}

private fun fmt2(v: Float): String { val n = (v * 100f + 0.5f).toInt(); return "${n / 100}.${(n % 100).toString().padStart(2, '0')}" }
