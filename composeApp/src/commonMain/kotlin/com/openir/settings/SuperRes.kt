package com.openir.settings

/**
 * Display-only 2x super-resolution (256x192 -> 512x384 on the current sensors). Never touches measurements:
 * spots, ROI, isotherms, CSV and radiometric saves always read the native sensor matrix.
 */
enum class SuperResMode(val label: String) {
    OFF("Off"), CPU("CPU"), GPU("GPU");

    /** Settings subtitle for this option, given whether the platform can run the GPU (AGSL) pipeline. */
    fun subtitle(supportsGpu: Boolean): String = when (this) {
        OFF -> "Native 256×192 sensor resolution"
        CPU -> "Standard 512×384 upscaling (compatible with all devices)"
        GPU -> if (supportsGpu) "Sharpest 512×384 edge reconstruction with lower CPU load"
        else "Unavailable on this device (requires Android 13+ GPU shaders)"
    }

    /** Option title in the picker: the GPU option carries the "Recommended" cue when it is usable. */
    fun optionLabel(supportsGpu: Boolean): String = if (this == GPU && supportsGpu) "GPU (Recommended)" else label

    /** Whether this option can be chosen on a device with the given GPU capability. Only GPU is ever gated. */
    fun isSelectable(supportsGpu: Boolean): Boolean = this != GPU || supportsGpu
}

/** Mode actually rendered: a stored GPU choice (e.g. from an imported profile) degrades to CPU where GPU is unsupported. */
fun SuperResMode.effective(supportsGpu: Boolean): SuperResMode = if (isSelectable(supportsGpu)) this else SuperResMode.CPU

/** Pixel multiplier of the CPU / GPU super-resolution pipelines. */
const val SUPER_RES_FACTOR = 2
