package com.openir.platform

import java.io.File

/**
 * One-time cleanup of the lowercase folder names older versions created (`diagnostics/logs/manual`, `diagnostics/usb`, …) so they become
 * `Diagnostics/Logs/Manual`, `Diagnostics/USB`, and so on. A case-only rename goes through a temporary name so it also works on
 * case-insensitive filesystems (Windows, macOS, FAT/exFAT cards). If both spellings exist on a case-sensitive filesystem, the old folder's
 * files are merged into the new one and the old folder is removed. Never throws.
 */
object FolderCaseMigration {
    /** Renames the folders under an OpenIR [root] (the folder that holds `Photos/`, `Videos/`, and so on). */
    fun migrateRoot(root: File) {
        runCatching {
            if (!root.isDirectory) return
            val diag = rename(root, "diagnostics", DIAGNOSTICS_DIR) ?: return
            rename(diag, "usb", DIAGNOSTICS_USB_PATH.substringAfterLast('/'))
            val logs = rename(diag, "logs", DIAGNOSTICS_LOGS_PATH.substringAfterLast('/')) ?: return
            for ((old, new) in LEGACY_REPORT_DIRS) rename(logs, old, new)
        }
    }

    /** The sibling [parent]/[new] after making sure no folder called [old] is left; null when neither spelling exists. */
    private fun rename(parent: File, old: String, new: String): File? {
        val names = parent.list()?.toSet() ?: return null
        val target = File(parent, new)
        if (old !in names || old == new) return target.takeIf { new in names }
        if (new in names) { merge(File(parent, old), target); return target }
        val tmp = File(parent, ".openir-rename-${System.nanoTime()}")
        if (!File(parent, old).renameTo(tmp)) return File(parent, old)
        return if (tmp.renameTo(target)) target else tmp.also { it.renameTo(File(parent, old)) }
    }

    private fun merge(from: File, into: File) {
        from.listFiles()?.forEach { child ->
            val dest = File(into, child.name)
            if (!dest.exists()) child.renameTo(dest)
            else if (child.isDirectory && dest.isDirectory) merge(child, dest)
        }
        from.delete() // only succeeds when empty; colliding files stay put instead of being overwritten
    }

    private val LEGACY_REPORT_DIRS = listOf("manual" to "Manual", "background" to "Background", "crashes" to "Crashes")
}
