package com.openir.settings

/**
 * Where Detail Enhancement (DDE) runs. Mutually exclusive, like [SuperResMode]. DDE is display-only: measurements, isotherm
 * thresholds, CSV and saved media never see the enhanced image.
 */
enum class DdeMode(val label: String) {
    OFF("Off"), CPU("CPU"), GPU("GPU");

    fun subtitle(supportsGpu: Boolean): String = when (this) {
        OFF -> "No local contrast enhancement"
        CPU -> "Edge-aware local contrast (compatible with all devices)"
        GPU -> if (supportsGpu) "Edge-preserving bilateral shader with lower CPU load" else GPU_UNAVAILABLE
    }

    fun optionLabel(supportsGpu: Boolean): String = if (this == GPU && supportsGpu) "GPU (Recommended)" else label

    /** Only GPU is ever gated, by [com.openir.platform.PlatformCapabilities.supportsGpuShaders]. */
    fun isSelectable(supportsGpu: Boolean): Boolean = this != GPU || supportsGpu

    /** Mode actually rendered: a stored GPU choice degrades to CPU where shaders are unsupported. */
    fun effective(supportsGpu: Boolean): DdeMode = if (isSelectable(supportsGpu)) this else CPU
}

/** Strength a freshly enabled DDE starts at, percent. */
const val DDE_DEFAULT_PERCENT = 35

/** Status text: `Off`, or e.g. `GPU · 35%`. */
fun ddeSummary(mode: DdeMode, strengthPercent: Int): String = if (mode == DdeMode.OFF) mode.label else "${mode.label} · $strengthPercent%"
