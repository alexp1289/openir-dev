package com.openir.platform

import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect

/**
 * Two-pass AMD FSR 1.0 on the GPU (AGSL, Android 13+): EASU 12-tap edge-adaptive spatial upsampling of the native
 * sensor image to the 2x output size, then RCAS contrast-adaptive sharpening of that result. Display only.
 */
@RequiresApi(33)
private class AgslSuperRes : GpuSuperRes {
    override val name = "FSR1 EASU+RCAS (AGSL)"
    // Constructing a RuntimeShader compiles the AGSL, so a device that rejects it fails here and reports "unsupported".
    private val easu = RuntimeShader(GpuShaderSources.EASU)
    private val rcas = RuntimeShader(GpuShaderSources.RCAS)
    private val dde = RuntimeShader(GpuShaderSources.DDE)
    private val present = RuntimeShader(GpuShaderSources.PRESENT)

    private fun bitmapShader(image: ImageBitmap, filter: Int) =
        BitmapShader(image.asAndroidBitmap(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { it.filterMode = filter }

    override fun upscaleBrush(image: ImageBitmap, outW: Int, outH: Int, detail: Float): Brush {
        val src = bitmapShader(image, BitmapShader.FILTER_MODE_NEAREST) // EASU fetches exact texels itself
        if (detail > 0f) {
            // DDE wraps the source, so every EASU tap is already enhanced: DDE runs before the 2x upscale.
            dde.setInputShader("src", src)
            dde.setFloatUniform("gain", 3f * detail)
            easu.setInputShader("src", dde)
        } else easu.setInputShader("src", src)
        easu.setFloatUniform("scale", outW.toFloat() / image.width)
        return ShaderBrush(easu)
    }

    override fun detailBrush(image: ImageBitmap, detail: Float, origin: Offset, size: Size): Brush {
        dde.setInputShader("src", bitmapShader(image, BitmapShader.FILTER_MODE_LINEAR))
        dde.setFloatUniform("gain", 3f * detail)
        present.setInputShader("src", dde)
        present.setFloatUniform("origin", origin.x, origin.y)
        present.setFloatUniform("scale", size.width / image.width)
        return ShaderBrush(present)
    }

    override fun sharpenEffect(strength: Float): RenderEffect {
        rcas.setFloatUniform("strength", strength)
        return android.graphics.RenderEffect.createRuntimeShaderEffect(rcas, "src").asComposeRenderEffect()
    }
}

actual fun createGpuSuperRes(): GpuSuperRes? =
    if (Build.VERSION.SDK_INT >= 33) runCatching { AgslSuperRes() }.getOrNull() else null
