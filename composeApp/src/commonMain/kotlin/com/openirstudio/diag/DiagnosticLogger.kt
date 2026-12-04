package com.openirstudio.diag

import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.seconds

/** Minimal mutual exclusion for the logger (JVM `synchronized` on every current target). */
expect class LogLock() {
    fun <T> withLock(block: () -> T): T
}

/** Installs a global uncaught-exception handler that flushes the stack trace into the active log first. */
expect fun installCrashHandler()

/**
 * Where log files live. Implementations write plain `.txt` files into the app's `/OpenIR` folder (or the folder the
 * user picked). All methods may be called from any thread and must not throw.
 */
interface LogStore {
    /** Human-readable folder the logs are written to. */
    fun describeLocation(): String
    /** Appends UTF-8 [text] to [fileName], creating it when missing. Returns false if it could not be written. */
    fun append(fileName: String, text: String): Boolean
    /** Names of every `OpenIR_Log_*.txt` file, oldest first. */
    fun listLogs(): List<String>
    /** Deletes [fileName] wherever it is stored. Returns true if something was deleted. */
    fun delete(fileName: String): Boolean
    /** Android: opens the share / email sheet with the file attached. Desktop: reveals the folder. Returns a message to show, or null. */
    fun share(fileName: String, subject: String): String?
}

/**
 * Lightweight, privacy-safe diagnostic log: timestamped lines in `OpenIR_Log_YYYY-MM-DD_HH-mm-ss.txt`.
 *
 * - Each file is capped at [MAX_FILE_BYTES]; a full file rolls over to a new timestamped one and only the newest
 *   [KEEP_FILES] files are kept, so the log can never eat storage.
 * - Never pass photos, thermal pixel data or personal data to this class: only events, ids and error messages.
 */
object DiagnosticLogger {
    const val MAX_FILE_BYTES = 500 * 1024
    const val KEEP_FILES = 5
    private const val PREFIX = "OpenIR_Log_"
    private const val SUFFIX = ".txt"
    private const val MAX_PENDING = 200

    private val lock = LogLock()
    private var store: LogStore? = null
    private var current: String? = null
    private var bytes = 0
    private val pending = ArrayList<String>() // lines logged before a store was attached

    /** Source of file names; replaced in tests. */
    internal var fileNameProvider: () -> String = ::uniqueFileName
    private var lastIssued = Instant.DISTANT_PAST

    /** Timestamped name; a file rolled within the same second as the last one gets the next second, so no line is ever lost. */
    private fun uniqueFileName(): String {
        var at = Instant.fromEpochSeconds(Clock.System.now().epochSeconds) // whole seconds: that is all the name shows
        if (at <= lastIssued) at = lastIssued + 1.seconds
        lastIssued = at
        return PREFIX + stamp(at, '-', '_', '-') + SUFFIX
    }

    /**
     * Environment header lines (app version, OS, device, screen orientation...) written at the very top of every new
     * log file, before any event. Set by each platform before [init]; evaluated each time a file is created.
     */
    @Volatile var headerProvider: () -> List<String> = { emptyList() }

    /** Name of the file currently being written (null until the first line is logged). */
    val currentFileName: String? get() = lock.withLock { current }

    /** Attaches the storage backend. Safe to call again (e.g. Activity re-creation): the current file continues. */
    fun init(store: LogStore) = lock.withLock {
        this.store = store
        if (pending.isNotEmpty()) { val queued = pending.toList(); pending.clear(); queued.forEach(::write) }
    }

    internal fun resetForTest() = lock.withLock { store = null; current = null; bytes = 0; pending.clear(); lastIssued = Instant.DISTANT_PAST; fileNameProvider = ::uniqueFileName; headerProvider = { emptyList() } }

    fun i(tag: String, message: String) = log('I', tag, message, null)
    fun w(tag: String, message: String, t: Throwable? = null) = log('W', tag, message, t)
    fun e(tag: String, message: String, t: Throwable? = null) = log('E', tag, message, t)

    /** Writes the user's trimmed issue description as a delimited block (call right before sharing/saving the log). */
    fun logUserIssueDescription(description: String) {
        val block = "--- USER ISSUE DESCRIPTION ---\n${description.trim()}\n------------------------------"
        runCatching { lock.withLock { write(block) } }
    }

    /** Writes a fatal crash with the full stack trace (synchronously: the process is about to die). */
    fun crash(threadName: String, t: Throwable) {
        OpenIrLogger.crash(threadName, t) // timestamped openir-crash-*.md with the ring-buffer snapshot
        writeEntry('F', "Crash", "Uncaught exception on thread \"$threadName\"", t)
    }

    init {
        // OpenIrLogger.log() also lands in the rolling text file.
        OpenIrLogger.legacyFileSink = { e ->
            val meta = if (e.meta.isEmpty()) "" else e.meta.entries.joinToString(" ", " [", "]") { "${it.key}=${it.value}" }
            val letter = when (e.level) { LogLevel.WARN -> 'W'; LogLevel.ERROR -> 'E'; else -> 'I' }
            writeEntry(letter, e.tag, e.message + meta + (e.stackTrace?.let { "\n" + it.trimEnd() } ?: ""), null)
        }
    }

    /** Deletes every saved log file and returns how many were removed. A fresh file starts with the next line. */
    fun clear(): Int = lock.withLock {
        val s = store
        val removed = if (s == null) 0 else s.listLogs().count { s.delete(it) }
        current = null; bytes = 0
        if (s != null) runCatching { startNewFile(s) } // fresh file gets its header immediately
        removed
    }

    private fun log(level: Char, tag: String, message: String, t: Throwable?) {
        // Feed the structured logger (ring buffer, console, crash files, manual capture) as well as the rolling text file.
        OpenIrLogger.fromLegacy(when (level) { 'W' -> LogLevel.WARN; 'E' -> LogLevel.ERROR; else -> LogLevel.INFO }, tag, message, t)
        writeEntry(level, tag, message, t)
    }

    private fun writeEntry(level: Char, tag: String, message: String, t: Throwable?) {
        val line = buildString {
            append(stamp(Clock.System.now(), ':', ' ', '-', millis = true)); append(' '); append(level); append('/'); append(tag); append(": "); append(message)
            if (t != null) { append('\n'); append(t.stackTraceToString().trimEnd()) }
        }
        runCatching { lock.withLock { write(line) } }
    }

    private fun write(line: String) {
        val s = store ?: run { if (pending.size < MAX_PENDING) pending += line; return }
        val text = line + "\n"
        val size = text.encodeToByteArray().size
        if (current == null || bytes + size > MAX_FILE_BYTES) startNewFile(s)
        val name = current ?: return
        if (s.append(name, text)) bytes += size
    }

    /** Creates the next log file, writes the environment header as its first lines, then prunes old files. */
    private fun startNewFile(s: LogStore) {
        val name = fileNameProvider()
        current = name; bytes = 0
        val header = runCatching { headerProvider() }.getOrDefault(emptyList())
        // Always append (even an empty header) so the file exists before pruning counts it.
        val text = if (header.isEmpty()) "" else header.joinToString("\n", postfix = "\n")
        if (s.append(name, text)) bytes += text.encodeToByteArray().size
        prune(s)
    }

    private fun prune(s: LogStore) {
        val all = s.listLogs().sorted()
        if (all.size > KEEP_FILES) all.take(all.size - KEEP_FILES).filter { it != current }.forEach { s.delete(it) }
    }

    /** `YYYY-MM-DD<sep>HH-mm-ss` (file names) or with [millis] `YYYY-MM-DD HH:mm:ss.SSS` (log lines). */
    private fun stamp(at: Instant, timeSep: Char, dateTimeSep: Char, dateSep: Char, millis: Boolean = false): String {
        val t = at.toLocalDateTime(TimeZone.currentSystemDefault())
        fun p(v: Int, n: Int = 2) = v.toString().padStart(n, '0')
        val date = "${p(t.year, 4)}$dateSep${p(t.monthNumber)}$dateSep${p(t.dayOfMonth)}"
        val time = "${p(t.hour)}$timeSep${p(t.minute)}$timeSep${p(t.second)}"
        return date + dateTimeSep + time + if (millis) "." + p(t.nanosecond / 1_000_000, 3) else ""
    }
}
