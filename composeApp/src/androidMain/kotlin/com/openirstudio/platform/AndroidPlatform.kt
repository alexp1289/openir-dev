package com.openirstudio.platform

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.Window
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
actual fun platformColorScheme(dark: Boolean, dynamic: Boolean): ColorScheme {
    val ctx = LocalContext.current
    return when {
        dynamic -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
}

/** True immersive mode: bars stay hidden while viewing; a swipe from the edge shows them transiently. */
fun Window.hideSystemBars() {
    WindowCompat.setDecorFitsSystemWindows(this, false)
    WindowCompat.getInsetsController(this, decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }
}

@Composable
actual fun PlatformLiveEffects(brightnessBoost: Boolean, overlayOpen: Boolean) {
    val activity = LocalContext.current.findActivity()
    // Dialogs / pickers can bring the system bars back: re-hide when an overlay closes and on every resume.
    LaunchedEffect(activity, overlayOpen) { if (!overlayOpen) activity?.window?.hideSystemBars() }
    DisposableEffect(activity) {
        val owner = activity as? LifecycleOwner
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) activity?.window?.hideSystemBars() }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    DisposableEffect(activity, brightnessBoost) {
        val w = activity?.window
        w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (w != null) {
            val lp = w.attributes
            // Default respects the system / automatic brightness; boost is an explicit opt-in.
            lp.screenBrightness = if (brightnessBoost) 1f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            w.attributes = lp
        }
        onDispose {
            if (w != null) {
                val lp = w.attributes; lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE; w.attributes = lp
            }
        }
    }
}

actual fun argbToImageBitmap(width: Int, height: Int, argb: IntArray): ImageBitmap =
    Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()

actual fun encodePng(width: Int, height: Int, argb: IntArray): ByteArray {
    val bmp = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
    return ByteArrayOutputStream().also { check(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) { "PNG encode failed" } }.toByteArray()
}

/** AGSL (Android 13+) twin of the desktop SkSL pipeline: linear GPU upscale + FSR 1 style RCAS sharpening. */
@RequiresApi(33)
private class AgslSharpener : GpuSharpener {
    override val name = "FSR1-RCAS (AGSL)"

    override fun brush(image: ImageBitmap, origin: Offset, size: Size, strength: Float): Brush? {
        val src = BitmapShader(image.asAndroidBitmap(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        src.filterMode = BitmapShader.FILTER_MODE_LINEAR
        val shader = RuntimeShader(AGSL)
        shader.setInputShader("src", src)
        shader.setFloatUniform("origin", origin.x, origin.y)
        shader.setFloatUniform("scale", size.width / image.width)
        shader.setFloatUniform("strength", strength)
        return ShaderBrush(shader)
    }

    private companion object {
        const val AGSL = """
            uniform shader src;
            uniform float2 origin;
            uniform float scale;
            uniform float strength;
            float3 tap(float2 p) { return src.eval((p - origin) / scale).rgb; }
            half4 main(float2 p) {
                float3 e = tap(p);
                float3 b = tap(p + float2(0.0, -1.0));
                float3 d = tap(p + float2(-1.0, 0.0));
                float3 f = tap(p + float2(1.0, 0.0));
                float3 h = tap(p + float2(0.0, 1.0));
                float3 mn4 = min(min(b, d), min(f, h));
                float3 mx4 = max(max(b, d), max(f, h));
                float3 hitMin = mn4 / (4.0 * mx4 + 0.0001);
                float3 hitMax = (1.0 - mx4) / min(4.0 * mn4 - 4.0, -0.0001);
                float3 lobeRGB = max(-hitMin, hitMax);
                float lobe = max(-0.1875, min(max(lobeRGB.r, max(lobeRGB.g, lobeRGB.b)), 0.0)) * strength * 2.0;
                float3 c = (lobe * (b + d + f + h) + e) / (4.0 * lobe + 1.0);
                return half4(half3(clamp(c, 0.0, 1.0)), 1.0);
            }
        """
    }
}

actual fun createGpuSharpener(): GpuSharpener? =
    if (Build.VERSION.SDK_INT >= 33) runCatching { AgslSharpener() }.getOrNull() else null

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(enabled = enabled, onBack = onBack)
}
