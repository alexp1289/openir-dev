package com.openir

import com.openir.platform.FileKind
import com.openir.platform.openIrRelativeDir
import kotlin.test.Test
import kotlin.test.assertEquals

class OpenIrFoldersTest {
    @Test fun photosAlwaysGoToPhotosFolder() {
        assertEquals("Photos", openIrRelativeDir(FileKind.PHOTO))
        assertEquals("Photos", openIrRelativeDir(FileKind.RAW))
    }

    @Test fun videosAlwaysGoToVideosFolder() {
        assertEquals("Videos", openIrRelativeDir(FileKind.VIDEO))
        assertEquals("Videos", openIrRelativeDir(FileKind.VIDEO_DATA))
        assertEquals("CSV", openIrRelativeDir(FileKind.CSV))
    }

    @Test fun diagnosticsAlwaysNested() {
        assertEquals("Diagnostics/Logs", openIrRelativeDir(FileKind.DIAGNOSTICS_LOGS))
        assertEquals("Diagnostics/USB", openIrRelativeDir(FileKind.DIAGNOSTICS_USB))
    }

    @Test fun settingsExportStaysInRoot() {
        assertEquals("", openIrRelativeDir(FileKind.DATA))
    }
}
