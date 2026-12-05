package com.openir.core

/**
 * Which pipeline a saved photo / video frame goes through. Overlays (spots, ROI box, crosshair, min/max markers and the
 * colour-scale strip) are burned in only when [overlays]; otherwise the clean false-colour frame is written. Sidecars
 * (.oir / .radiometric.json / .oirs) are independent of this and always follow their own settings.
 */
data class MediaExportPlan(val overlays: Boolean, val scaleBar: Boolean) {
    companion object {
        fun of(includeOverlays: Boolean, showScaleBar: Boolean) = MediaExportPlan(includeOverlays, includeOverlays && showScaleBar)
    }
}
