package com.openirstudio

import com.openirstudio.diag.DiagnosticLogger
import com.openirstudio.diag.LogStore
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class MemoryStore : LogStore {
    val files = linkedMapOf<String, StringBuilder>()
    override fun describeLocation() = "memory"
    override fun append(fileName: String, text: String): Boolean { files.getOrPut(fileName) { StringBuilder() }.append(text); return true }
    override fun listLogs() = files.keys.sorted()
    override fun delete(fileName: String) = files.remove(fileName) != null
    override fun share(fileName: String, subject: String): String? = null
}

class DiagnosticLoggerTest {
    private var n = 0
    private fun setup(): MemoryStore {
        DiagnosticLogger.resetForTest()
        n = 0
        DiagnosticLogger.fileNameProvider = { "OpenIR_Log_2026-01-01_00-00-%02d.txt".format0(n++) }
        return MemoryStore().also { DiagnosticLogger.init(it) }
    }
    private fun String.format0(v: Int) = replace("%02d", v.toString().padStart(2, '0'))

    @AfterTest fun tearDown() = DiagnosticLogger.resetForTest()

    @Test fun linesAreTimestampedAndPersisted() {
        val store = setup()
        DiagnosticLogger.i("USB", "attached")
        val text = store.files.values.single().toString()
        assertTrue(Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3} I/USB: attached\n$""").matches(text), text)
        assertEquals("OpenIR_Log_2026-01-01_00-00-00.txt", DiagnosticLogger.currentFileName)
    }

    @Test fun crashKeepsStackTrace() {
        val store = setup()
        DiagnosticLogger.crash("main", IllegalStateException("boom"))
        val text = store.files.values.single().toString()
        assertTrue("F/Crash" in text && "IllegalStateException: boom" in text)
    }

    @Test fun filesAreCappedRolledAndPruned() {
        val store = setup()
        val line = "x".repeat(1000)
        repeat(4000) { DiagnosticLogger.i("T", line) }          // ~4 MB of attempted logging
        DiagnosticLogger.crash("main", IllegalStateException("late crash"))
        assertTrue(store.files.size <= DiagnosticLogger.KEEP_FILES)
        assertTrue("late crash" in store.files.values.last().toString()) // crash after a log storm is never dropped
        assertTrue(store.files.values.all { it.toString().encodeToByteArray().size <= DiagnosticLogger.MAX_FILE_BYTES })
    }

    @Test fun clearDeletesEverythingAndStartsFresh() {
        val store = setup()
        DiagnosticLogger.i("T", "a")
        assertEquals(1, DiagnosticLogger.clear())
        assertTrue(store.files.isEmpty())
        assertNull(DiagnosticLogger.currentFileName)
        DiagnosticLogger.i("T", "b")
        assertEquals(1, store.files.size)
    }

    @Test fun linesBeforeInitAreKept() {
        DiagnosticLogger.resetForTest()
        DiagnosticLogger.i("App", "early")
        val store = MemoryStore()
        DiagnosticLogger.init(store)
        assertTrue("early" in store.files.values.single().toString())
    }
}
