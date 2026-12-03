package com.openirstudio.diag

/** Validation for the mandatory user-context fields on the Diagnostics sub-pages. */
object DiagnosticInput {
    const val MIN_ISSUE_LENGTH = 5
    const val MIN_CAMERA_LENGTH = 3

    fun isIssueDescriptionValid(text: String) = text.trim().length >= MIN_ISSUE_LENGTH
    fun isCameraMakeModelValid(text: String) = text.trim().length >= MIN_CAMERA_LENGTH
}
