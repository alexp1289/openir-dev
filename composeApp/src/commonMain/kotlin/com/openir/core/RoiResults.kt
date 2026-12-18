package com.openir.core

/**
 * Generation counter for everything a measurement result depends on besides the frame itself: bump it whenever the meaning of a
 * pixel position or of a frame serial changes — a different camera, a rotate / mirror, entering or leaving playback (serials restart
 * or run backwards), a cleared frame. Results computed under an older generation are never shown. Frame serials alone cannot order
 * results across such events; within one generation they can.
 */
class MeasurementEpoch {
    var value = 0L; private set
    fun bump() { value++ }
}

/**
 * One computed ROI result plus exactly what it was computed from. A producer (today the draw pass, later possibly a background
 * worker) stamps it; the consumer shows it only while [isCurrent]. Frames are immutable once published (see
 * [com.openir.device.ThermalFrame]), so a worker may read [com.openir.device.ThermalFrame.raw] without copying it.
 *
 * @property shapeVersion changes whenever the shape's geometry is edited (drag, resize), so a stale result is not drawn on a moved shape.
 * @property width @property height the sensor grid the shape was measured on (rotate by 90 degrees swaps them).
 */
class RoiResult(
    val shapeId: Int,
    val epoch: Long,
    val serial: Long,
    val width: Int,
    val height: Int,
    val shapeVersion: Int,
    val stats: RoiStats,
) {
    /** True when this result still describes the shape as it is now on the sensor grid as it is now. */
    fun isCurrent(epoch: Long, width: Int, height: Int, shapeVersion: Int) =
        this.epoch == epoch && this.width == width && this.height == height && this.shapeVersion == shapeVersion

    /** Whether this result should replace [shown]: any result replaces one from an older epoch; within an epoch only a newer serial does. */
    fun supersedes(shown: RoiResult?) = shown == null || shown.shapeId != shapeId || epoch > shown.epoch || (epoch == shown.epoch && serial > shown.serial)
}

/** One [RoiStatsCache] per shape, so several ROIs never evict each other's memo (a single shared entry would thrash). */
class RoiStatsStore {
    private val caches = HashMap<Int, RoiStatsCache>()
    /** Number of shapes that currently own a cache. */
    val shapes: Int get() = caches.size
    fun forShape(id: Int): RoiStatsCache = caches.getOrPut(id) { RoiStatsCache() }
    fun remove(id: Int) { caches.remove(id) }
    fun clear() { caches.values.forEach { it.clear() }; caches.clear() }
    /** Total real matrix scans across all shapes (tests and diagnostics). */
    val scans: Int get() = caches.values.sumOf { it.scans }
    /** Results refused because something newer (or a different generation) was already shown; see [accept]. */
    var staleDropped = 0L; private set

    /**
     * The one place a produced [incoming] result meets the one currently [shown]: returns the one to show and counts the refusal
     * when [incoming] is stale. Today every scan runs inline in the draw pass, so nothing can arrive late and the count stays 0;
     * a background worker must go through here so diagnostics can see it.
     */
    fun accept(shown: RoiResult?, incoming: RoiResult, epoch: Long, width: Int, height: Int, shapeVersion: Int): RoiResult? {
        if (!incoming.isCurrent(epoch, width, height, shapeVersion) || !incoming.supersedes(shown)) { staleDropped++; return shown }
        return incoming
    }
}
