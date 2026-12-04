package com.openirstudio.core

/**
 * Lightweight, human-readable radiometric sidecar saved beside a PNG snapshot (`<name>.radiometric.json`).
 * It keeps full temperature data so a capture can be re-analysed later without the app or the original camera.
 */
object RadiometricSidecar {
    const val SUFFIX = ".radiometric.json"

    class Info(
        val cameraId: String, val cameraModel: String, val manufacturer: String, val vendorId: Int, val productId: Int,
        val gain: String, val width: Int, val height: Int,
        val orientation: Orientation,
        val emissivity: Double, val reflectedC: Double, val distanceM: Double, val humidityPct: Double,
        val calibrationSlope: Double, val calibrationOffsetC: Double,
        val appVersion: String, val timestamp: String,
    )

    /** [celsius] is row-major `width * height`, in the displayed orientation, with user calibration and environment compensation applied. */
    fun encode(info: Info, celsius: DoubleArray): String {
        require(celsius.size == info.width * info.height) { "celsius must have width*height values" }
        var min = Double.MAX_VALUE; var max = -Double.MAX_VALUE
        for (v in celsius) { if (v < min) min = v; if (v > max) max = v }
        return buildString(celsius.size * 7 + 1024) {
            appendLine("{")
            appendLine("  \"format\": \"openir-radiometric\",")
            appendLine("  \"version\": 1,")
            appendLine("  \"app\": \"OpenIR ${esc(info.appVersion)}\",")
            appendLine("  \"captured\": \"${esc(info.timestamp)}\",")
            appendLine("  \"camera\": {\"id\": \"${esc(info.cameraId)}\", \"model\": \"${esc(info.cameraModel)}\", \"manufacturer\": \"${esc(info.manufacturer)}\", \"vid\": \"${hex4(info.vendorId)}\", \"pid\": \"${hex4(info.productId)}\", \"gain\": \"${esc(info.gain)}\"},")
            appendLine("  \"width\": ${info.width},")
            appendLine("  \"height\": ${info.height},")
            appendLine("  \"orientation\": {\"rotationDegrees\": ${info.orientation.rotation.degrees}, \"mirrorHorizontal\": ${info.orientation.mirrorH}, \"mirrorVertical\": ${info.orientation.mirrorV}},")
            appendLine("  \"emissivity\": ${formatFixed(info.emissivity, 2)},")
            appendLine("  \"environment\": {\"reflectedC\": ${formatFixed(info.reflectedC, 1)}, \"distanceM\": ${formatFixed(info.distanceM, 1)}, \"humidityPct\": ${formatFixed(info.humidityPct, 0)}},")
            appendLine("  \"calibration\": {\"slope\": ${info.calibrationSlope}, \"offsetC\": ${info.calibrationOffsetC}},")
            appendLine("  \"unit\": \"C\",")
            appendLine("  \"minC\": ${formatFixed(min, 2)},")
            appendLine("  \"maxC\": ${formatFixed(max, 2)},")
            append("  \"celsius\": [")
            for (i in celsius.indices) { if (i > 0) append(','); append(formatFixed(celsius[i], 2)) }
            appendLine("]")
            appendLine("}")
        }
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
    private fun hex4(v: Int) = "0x" + (v and 0xFFFF).toString(16).uppercase().padStart(4, '0')
}
