package com.openirstudio

import com.openirstudio.platform.FileKind
import com.openirstudio.platform.openIrRelativeDir
import kotlin.test.Test
import kotlin.test.assertEquals

class OpenIrFoldersTest {
    @Test fun unifiedKeepsMediaInRoot() {
        for (k in listOf(FileKind.PHOTO, FileKind.RAW, FileKind.VIDEO, FileKind.DATA, FileKind.VIDEO_DATA)) assertEquals("", openIrRelativeDir(k, false))
    }

    @Test fun separateSplitsPhotosAndVideos() {
        assertEquals("Photos", openIrRelativeDir(FileKind.PHOTO, true))
        assertEquals("Photos", openIrRelativeDir(FileKind.RAW, true))
        assertEquals("Videos", openIrRelativeDir(FileKind.VIDEO, true))
        assertEquals("Videos", openIrRelativeDir(FileKind.VIDEO_DATA, true))
    }

    @Test fun diagnosticsAlwaysNested() {
        for (sep in listOf(false, true)) {
            assertEquals("diagnostics/logs", openIrRelativeDir(FileKind.DIAGNOSTICS_LOGS, sep))
            assertEquals("diagnostics/usb", openIrRelativeDir(FileKind.DIAGNOSTICS_USB, sep))
        }
    }
}
