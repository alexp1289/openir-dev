package com.openir.settings

/**
 * Display-only 2x super-resolution of whatever the active sensor delivers (output = frame size x [SUPER_RES_FACTOR]). Never touches measurements:
 * spots, ROI, isotherms, CSV and radiometric saves always read the native sensor matrix.
 */
enum class SuperResMode(val label: String) {
    OFF("Off"), CPU("CPU"), GPU("GPU");

    /** Settings subtitle for this option, given whether the platform can run the GPU (AGSL) pipeline. */
    fun subtitle(supportsGpu: Boolean): String = when (this) {
        OFF -> "Native sensor resolution"
        CPU -> "Standard 2× upscaling (compatible with all devices)"
        GPU -> if (supportsGpu) "Sharpest 2× edge reconstruction with lower CPU load"
        else GPU_UNAVAILABLE
    }

    /** Option title in the picker: the GPU option carries the "Recommended" cue when it is usable. */
    fun optionLabel(supportsGpu: Boolean): String = if (this == GPU && supportsGpu) "GPU (Recommended)" else label

    /** Whether this option can be chosen on a device with the given GPU capability. Only GPU is ever gated. */
    fun isSelectable(supportsGpu: Boolean): Boolean = this != GPU || supportsGpu
}

/** Mode actually rendered: a stored GPU choice (e.g. from an imported profile) degrades to CPU where GPU is unsupported. */
fun SuperResMode.effective(supportsGpu: Boolean): SuperResMode = if (isSelectable(supportsGpu)) this else SuperResMode.CPU

/** Shown for a GPU option when [com.openir.platform.PlatformCapabilities.supportsGpuShaders] is false. */
const val GPU_UNAVAILABLE = "Unavailable on this device"

/** Pixel multiplier of the CPU / GPU super-resolution pipelines. */
const val SUPER_RES_FACTOR = 2

/** Output size of super resolution for a [width] x [height] frame: always [SUPER_RES_FACTOR]x, whatever the sensor. */
fun superResOutputSize(width: Int, height: Int): Pair<Int, Int> = width * SUPER_RES_FACTOR to height * SUPER_RES_FACTOR

/**
 * Live one-line status: just the label when Off or when no frame has arrived yet, otherwise e.g. `GPU · 256×192 → 512×384`
 * computed from the active frame.
 */
fun superResSummary(mode: SuperResMode, frameWidth: Int?, frameHeight: Int?): String {
    if (mode == SuperResMode.OFF || frameWidth == null || frameHeight == null) return mode.label
    val (ow, oh) = superResOutputSize(frameWidth, frameHeight)
    return "${mode.label} · ${frameWidth}×$frameHeight → ${ow}×$oh"
}
