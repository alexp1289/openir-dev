package com.openirstudio

import com.openirstudio.device.CameraStatus
import com.openirstudio.diag.DiagnosticInput
import com.openirstudio.diag.DiagnosticLogger
import com.openirstudio.diag.LogStore
import com.openirstudio.diag.buildUsbReport
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class CaptureStore : LogStore {
    val files = linkedMapOf<String, StringBuilder>()
    override fun describeLocation() = "memory"
    override fun append(fileName: String, text: String): Boolean { files.getOrPut(fileName) { StringBuilder() }.append(text); return true }
    override fun listLogs() = files.keys.sorted()
    override fun delete(fileName: String) = files.remove(fileName) != null
    override fun share(fileName: String, subject: String): String? = null
}

class DiagnosticUserInputTest {
    @AfterTest fun tearDown() = DiagnosticLogger.resetForTest()

    @Test fun issueDescriptionValidation() {
        assertFalse(DiagnosticInput.isIssueDescriptionValid(""))
        assertFalse(DiagnosticInput.isIssueDescriptionValid("    "))
        assertFalse(DiagnosticInput.isIssueDescriptionValid("  abcd  "))
        assertTrue(DiagnosticInput.isIssueDescriptionValid("  abcde "))
    }

    @Test fun cameraMakeModelValidation() {
        assertFalse(DiagnosticInput.isCameraMakeModelValid(""))
        assertFalse(DiagnosticInput.isCameraMakeModelValid("   "))
        assertFalse(DiagnosticInput.isCameraMakeModelValid(" P1 "))
        assertTrue(DiagnosticInput.isCameraMakeModelValid(" P1x "))
    }

    @Test fun issueDescriptionBlockIsLogged() {
        DiagnosticLogger.resetForTest()
        val store = CaptureStore().also { DiagnosticLogger.init(it) }
        DiagnosticLogger.logUserIssueDescription("  stream freezes on High Gain \n")
        val text = store.files.values.single().toString()
        assertTrue(
            "--- USER ISSUE DESCRIPTION ---\nstream freezes on High Gain\n------------------------------\n" in text, text,
        )
    }

    @Test fun usbReportContainsUserReportedCameraAboveDeviceDump() {
        val r = buildUsbReport(listOf("env"), "host", false, emptyList(), CameraStatus.Idle, null, "  Thermal Master P1 ")
        assertTrue("--- USER REPORTED CAMERA ---\nReported Make & Model: Thermal Master P1\n" in r, r)
        assertTrue(r.indexOf("env") < r.indexOf("--- USER REPORTED CAMERA ---"))
        assertTrue(r.indexOf("--- USER REPORTED CAMERA ---") < r.indexOf("=== USB IR Camera Info ==="))
    }

    @Test fun usbReportWithoutMakeModelHasNoSection() {
        val r = buildUsbReport(listOf("env"), "host", false, emptyList(), CameraStatus.Idle, null)
        assertEquals(-1, r.indexOf("USER REPORTED CAMERA"))
    }
}
