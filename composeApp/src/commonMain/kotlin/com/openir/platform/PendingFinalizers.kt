package com.openir.platform

import com.openir.diag.LogLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Finishing a recording (flushing the encoder, writing the file's index, publishing it to your save folder) has to survive the
 * screen going away. A job started in the UI's own coroutine scope is canceled with it, which would leave a half-written file.
 * So finishing work runs here instead: in its own scope that nothing cancels, and under [NonCancellable].
 *
 * [awaitAll] gives a host that is about to exit (the desktop window closing) a bounded wait for that work. The wait is capped, so a
 * stuck drive can delay closing by at most the time passed in, never hang it.
 */
class PendingFinalizers {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = LogLock()
    private var jobs: List<Deferred<*>> = emptyList()
    private var hooks: List<() -> Unit> = emptyList()

    /** Number of finishing jobs that have not completed yet. */
    val pendingCount: Int get() = lock.withLock { jobs.count { it.isActive } }

    /** Runs [block] to the end even if the caller's scope is canceled. The result is available through the returned job. */
    fun <T> launch(block: suspend () -> T): Deferred<T> {
        val job = scope.async { withContext(NonCancellable) { block() } }
        lock.withLock { jobs = jobs.filter { it.isActive } + job }
        return job
    }

    /** Registers work to start when the app is closing (for example, stop and finish a running recording). */
    fun onShutdown(hook: () -> Unit) { lock.withLock { hooks = hooks + hook } }

    /** Runs the registered closing hooks once each. Call on the UI thread before the process exits. */
    fun runShutdownHooks() {
        val h = lock.withLock { hooks.also { hooks = emptyList() } }
        for (hook in h) runCatching { hook() }
    }

    /** Waits for every unfinished job, up to [timeoutMs]. True when all of them completed in time. */
    suspend fun awaitAll(timeoutMs: Long): Boolean {
        val running = lock.withLock { jobs.filter { it.isActive } }
        if (running.isEmpty()) return true
        return withTimeoutOrNull(timeoutMs) { running.joinAll(); true } ?: false
    }

    companion object {
        /** How long closing the desktop window may wait for recordings to finish before giving up. */
        const val SHUTDOWN_WAIT_MS = 5_000L
    }
}
