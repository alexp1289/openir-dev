package com.openir.platform

/**
 * Batches many small writes (the `.oirs` stream writes one record per frame) into fewer, larger ones. Bytes are held until
 * [bufferBytes] are waiting or [flushIntervalMs] has passed since the last write to the target, whichever comes first, and always
 * on [finish]. Nothing is held for longer than the interval while frames keep arriving, so a crash loses at most about that much.
 *
 * Single writer: call it from one thread (the recording worker). It adds no thread of its own and never drops bytes: a failing
 * target write throws from [write] or [finish] exactly as the unbuffered target would, just up to one buffer later.
 */
class BufferedStorageOutput(
    private val target: StorageOutput,
    private val bufferBytes: Int = DEFAULT_BUFFER_BYTES,
    private val flushIntervalMs: Long = DEFAULT_FLUSH_INTERVAL_MS,
    private val nowMs: () -> Long = { startMark.elapsedNow().inWholeMilliseconds },
) : StorageOutput {
    private var buf = ByteArray(0)
    private var used = 0
    private var lastFlushMs = nowMs()
    /** Number of writes made to the target (diagnostics and tests). */
    var targetWrites = 0; private set

    override val description: String get() = target.description
    override val filePath: String? get() = target.filePath

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (length >= bufferBytes) { flush(); target.write(bytes, offset, length); targetWrites++; lastFlushMs = nowMs(); return }
        if (buf.isEmpty()) buf = ByteArray(bufferBytes)
        if (used + length > bufferBytes) flush()
        bytes.copyInto(buf, used, offset, offset + length); used += length
        if (used >= bufferBytes || nowMs() - lastFlushMs >= flushIntervalMs) flush()
    }

    /** Writes whatever is waiting to the target now. */
    fun flush() {
        if (used > 0) { val n = used; used = 0; target.write(buf, 0, n); targetWrites++ }
        lastFlushMs = nowMs()
    }

    override fun finish() { flush(); target.finish() }
    override fun abort() { used = 0; target.abort() }

    companion object {
        const val DEFAULT_BUFFER_BYTES = 1 shl 20
        const val DEFAULT_FLUSH_INTERVAL_MS = 2_000L
        private val startMark = kotlin.time.TimeSource.Monotonic.markNow()
    }
}
