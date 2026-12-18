package com.openir

import com.openir.diag.DiagnosticReports
import com.openir.diag.LogLevel
import com.openir.diag.OpenIrLogger
import com.openir.diag.ReportCategory
import com.openir.diag.ReportStore
import com.openir.diag.SavedReport
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** WARN/ERROR reports are written by a background thread, and never while the logger's lock is held. */
class LoggerPersistTest {
    private class SlowStore(val gate: CountDownLatch? = null) : ReportStore {
        val writes = CopyOnWriteArrayList<Pair<String, String>>(); val threads = CopyOnWriteArrayList<String>()
        val firstWrite = CountDownLatch(1)
        override fun describeReportLocation() = "slow"
        override fun appendReport(category: ReportCategory, fileName: String, text: String): Boolean {
            threads += Thread.currentThread().name; gate?.await(10, TimeUnit.SECONDS)
            writes += fileName to text; firstWrite.countDown(); return true
        }
        override fun listReports(): List<SavedReport> { gate?.await(10, TimeUnit.SECONDS); return emptyList() }
        override fun readReport(report: SavedReport): String? = null
        override fun deleteReport(report: SavedReport) = false
        override fun prepareFolders() {}
        override fun clearReports() = 0
        override fun shareReport(report: SavedReport, subject: String): String? = null
    }

    @BeforeTest @AfterTest fun reset() { OpenIrLogger.resetForTest() }

    @Test fun aStalledDriveNeverHoldsUpTheLoggingThread() {
        val gate = CountDownLatch(1); val store = SlowStore(gate)
        OpenIrLogger.init(store, background = true)
        val t0 = System.nanoTime()
        OpenIrLogger.w("T", "first problem")           // starts the crash file: lists the folder, which is stalled
        repeat(20) { OpenIrLogger.w("T", "problem $it") } // and later ones queue behind it
        OpenIrLogger.i("T", "other threads keep logging")
        val ms = (System.nanoTime() - t0) / 1e6
        assertTrue(ms < 500, "21 warnings while the drive is stalled took $ms ms on the caller")
        assertTrue(OpenIrLogger.snapshot().any { it.message == "other threads keep logging" })
        gate.countDown()
        assertTrue(store.firstWrite.await(5, TimeUnit.SECONDS), "the report is written once the drive recovers")
    }

    @Test fun reportsAreWrittenOffTheCallerThreadInOrder() {
        val store = SlowStore(); OpenIrLogger.init(store, background = true)
        OpenIrLogger.w("T", "one"); OpenIrLogger.e("T", "two"); OpenIrLogger.w("T", "three")
        val deadline = System.currentTimeMillis() + 5_000
        while (store.writes.size < 3 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(3, store.writes.size)
        assertTrue(store.threads.none { it == Thread.currentThread().name })
        assertTrue(DiagnosticReports.isReport(store.writes[0].first), "the first write creates the crash file")
        assertTrue("two" in store.writes[1].second && "three" in store.writes[2].second, "later ones append in order, to the same file")
        assertEquals(store.writes[0].first, store.writes[1].first)
    }

    @Test fun withoutABackgroundWriterTheReportIsWrittenBeforeTheCallReturns() {
        val store = SlowStore(); OpenIrLogger.init(store)
        OpenIrLogger.w("T", "sync")
        assertEquals(1, store.writes.size)
        assertEquals(Thread.currentThread().name, store.threads.single())
    }

    @Test fun clearingTheBackgroundBufferStartsAFreshCrashFile() {
        val store = SlowStore(); OpenIrLogger.init(store)
        OpenIrLogger.w("T", "before"); OpenIrLogger.clearBackground(); OpenIrLogger.w("T", "after")
        assertEquals(2, store.writes.size)
        assertTrue(LogLevel.WARN > LogLevel.INFO)
    }
}
