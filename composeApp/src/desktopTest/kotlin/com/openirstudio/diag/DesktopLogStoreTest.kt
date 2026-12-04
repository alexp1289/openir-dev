package com.openirstudio.diag

import com.openirstudio.platform.DIAGNOSTICS_LOGS_PATH
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopLogStoreTest {
    @Test fun logsRootHoldsOnlyTheThreeSubfolders() {
        val base = createTempDirectory("openir-logs").toFile()
        try {
            val store = DesktopLogStore { base.path }
            val root = File(base, DIAGNOSTICS_LOGS_PATH)
            store.prepareFolders()
            assertEquals(setOf("manual", "background", "crashes"), root.list()!!.toSet())

            store.appendReport(ReportCategory.CRASH, "openir-crash-2026-12-04_15-30-18.md", "x")
            File(root, "OpenIR_Log_2026-01-01_00-00-00.txt").writeText("old")
            assertEquals(1, store.listReports().size)
            assertEquals(2, store.clearReports(), "report + stray legacy .txt are removed")
            assertEquals(setOf("manual", "background", "crashes"), root.list()!!.toSet(), "folders are recreated")
            assertTrue(store.listReports().isEmpty())
        } finally { base.deleteRecursively() }
    }
}
