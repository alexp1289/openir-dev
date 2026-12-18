package com.openir.platform

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FolderCaseMigrationTest {
    @Test fun lowercaseFoldersAreRenamedAndKeepTheirFiles() {
        val root = createTempDirectory("openir-case").toFile()
        try {
            File(root, "diagnostics/logs/manual").mkdirs()
            File(root, "diagnostics/usb").mkdirs()
            File(root, "diagnostics/logs/manual/a.md").writeText("a")
            FolderCaseMigration.migrateRoot(root)
            assertEquals(setOf("Diagnostics"), root.list()!!.toSet())
            assertEquals(setOf("Logs", "USB"), File(root, "Diagnostics").list()!!.toSet())
            assertEquals("a", File(root, "Diagnostics/Logs/Manual/a.md").readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun existingNewNamesAreLeftAloneAndSecondRunIsHarmless() {
        val root = createTempDirectory("openir-case").toFile()
        try {
            File(root, "Diagnostics/Logs/Crashes").mkdirs()
            FolderCaseMigration.migrateRoot(root)
            FolderCaseMigration.migrateRoot(root)
            assertTrue(File(root, "Diagnostics/Logs/Crashes").isDirectory)
            assertEquals(setOf("Diagnostics"), root.list()!!.toSet())
        } finally { root.deleteRecursively() }
    }
}
