package com.openir.platform

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.CubicResampler
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

@Composable
actual fun platformColorScheme(dark: Boolean, dynamic: Boolean): ColorScheme = if (dark) darkColorScheme() else lightColorScheme()

@Composable
actual fun PlatformLiveEffects(brightnessBoost: Boolean, overlayOpen: Boolean) { /* desktop: nothing to do */ }

actual fun argbToImageBitmap(width: Int, height: Int, argb: IntArray): ImageBitmap {
    val bytes = ByteArray(width * height * 4)
    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().put(argb, 0, width * height) // BGRA in memory
    val bmp = Bitmap()
    check(bmp.installPixels(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), bytes, width * 4)) { "installPixels failed" }
    return bmp.asComposeImageBitmap()
}

actual fun encodePng(width: Int, height: Int, argb: IntArray): ByteArray {
    val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    img.setRGB(0, 0, width, height, argb, 0, width)
    return ByteArrayOutputStream().also { check(ImageIO.write(img, "png", it)) { "No PNG writer" } }.toByteArray()
}

/**
 * Skia RuntimeEffect pipeline: Catmull-Rom (bicubic) GPU upscale followed by an FSR 1 style RCAS
 * (robust contrast-adaptive sharpening) pass with a hard lobe limit so real thermal edges never ring.
 */
private class SkiaSharpener : GpuSharpener {
    override val name = "FSR1-RCAS (Skia)"
    private val effect = RuntimeEffect.makeForShader(SKSL)

    override fun brush(image: ImageBitmap, origin: Offset, size: Size, strength: Float): Brush? {
        val src = org.jetbrains.skia.Image.makeFromBitmap(image.asSkiaBitmap())
            .makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, CubicResampler(0f, 0.5f) /* Catmull-Rom */)
        val b = RuntimeShaderBuilder(effect)
        b.child("src", src)
        b.uniform("origin", origin.x, origin.y)
        b.uniform("scale", size.width / image.width)
        b.uniform("strength", strength)
        return ShaderBrush(b.makeShader())
    }

    private companion object {
        const val SKSL = """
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

actual fun createGpuSharpener(): GpuSharpener? = runCatching { SkiaSharpener() }.getOrNull()

/**
 * Skiko twin of the AGSL pipeline: DDE (bilateral) -> FSR 1 EASU into an offscreen layer -> RCAS as the layer's render effect.
 * Only reported as supported when all shaders compile and the renderer is not a software rasteriser.
 */
private class SkiaSuperRes : GpuSuperRes {
    override val name = "FSR1 EASU+RCAS + DDE (Skia)"
    private fun effect(src: String) = RuntimeEffect.makeForShader(src)
    private val easu = effect(GpuShaderSources.EASU)
    private val rcas = effect(GpuShaderSources.RCAS)
    private val dde = effect(GpuShaderSources.DDE)
    private val present = effect(GpuShaderSources.PRESENT)

    private fun imageShader(image: ImageBitmap, nearest: Boolean) =
        org.jetbrains.skia.Image.makeFromBitmap(image.asSkiaBitmap())
            .makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, FilterMipmap(if (nearest) FilterMode.NEAREST else FilterMode.LINEAR, MipmapMode.NONE))

    private fun enhanced(base: org.jetbrains.skia.Shader, detail: Float): org.jetbrains.skia.Shader =
        RuntimeShaderBuilder(dde).also { it.child("src", base); it.uniform("gain", 3f * detail) }.makeShader()

    override fun upscaleBrush(image: ImageBitmap, outW: Int, outH: Int, detail: Float): Brush {
        val base = imageShader(image, nearest = true) // EASU fetches exact texels itself
        val src = if (detail > 0f) enhanced(base, detail) else base // DDE wraps the source: it runs before the 2x upscale
        val b = RuntimeShaderBuilder(easu)
        b.child("src", src)
        b.uniform("scale", outW.toFloat() / image.width)
        return ShaderBrush(b.makeShader())
    }

    override fun detailBrush(image: ImageBitmap, detail: Float, origin: Offset, size: Size): Brush {
        val b = RuntimeShaderBuilder(present)
        b.child("src", enhanced(imageShader(image, nearest = false), detail))
        b.uniform("origin", origin.x, origin.y)
        b.uniform("scale", size.width / image.width)
        return ShaderBrush(b.makeShader())
    }

    override fun sharpenEffect(strength: Float): RenderEffect {
        val b = RuntimeShaderBuilder(rcas)
        b.uniform("strength", strength)
        return ImageFilter.makeRuntimeShader(b, "src", null).asComposeRenderEffect()
    }
}

actual fun createGpuSuperRes(): GpuSuperRes? {
    val api = System.getProperty("skiko.renderApi")?.uppercase().orEmpty()
    if (api.startsWith("SOFTWARE")) return null // software-only context: shaders would run on the CPU, so report unsupported
    return runCatching { SkiaSuperRes() }.getOrNull()
}

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) { /* desktop: Escape key is handled in App */ }
