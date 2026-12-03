package com.openirstudio.device

/** Minimal atomic int; actuals are java.util.concurrent.atomic.AtomicInteger on both JVM targets. */
expect class AtomicIntRef(initial: Int) {
    fun get(): Int
    fun set(value: Int)
    fun getAndSet(value: Int): Int
}

/**
 * Lock-free single-producer / single-consumer triple buffer. The USB I/O coroutine publishes frames,
 * the UI thread polls the newest one; neither ever blocks the other, and the UI only ever sees
 * genuine frames (no interpolation, no repeats: [poll] returns null until a new frame arrives).
 */
class TripleBuffer<T : Any> {
    private val slots = arrayOfNulls<Any>(3)
    private var back = 0          // producer-owned
    private var front = 2         // consumer-owned
    private val middle = AtomicIntRef(1)

    fun publish(value: T) {
        slots[back] = value
        back = middle.getAndSet(back or DIRTY) and INDEX_MASK
    }

    @Suppress("UNCHECKED_CAST")
    fun poll(): T? {
        if (middle.get() and DIRTY == 0) return null
        front = middle.getAndSet(front) and INDEX_MASK
        return slots[front] as T?
    }

    private companion object { const val DIRTY = 4; const val INDEX_MASK = 3 }
}
