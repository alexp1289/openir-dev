package com.openir.platform

/**
 * User-facing wording for storage problems: every message says what happened and what to try, in plain language.
 * Shared so desktop, Android and the UI all give the same advice.
 */
object FriendlyMessages {
    /** A save (photo, data file, log) failed; [detail] is the platform's own reason, if any. */
    fun saveFailed(detail: String?) =
        "Couldn't save the file" + (detail?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") +
            ". Check that your save folder still exists and has free space, and that any SD card or USB drive is still connected. You can pick another folder in Settings → File Access and Storage."

    const val SAVE_FOLDER_UNAVAILABLE =
        "Couldn't create the file in your save folder. Check that the folder still exists, that OpenIR still has access to it, and that any SD card or USB drive is connected. You can choose another folder in Settings → File Access and Storage."

    const val NO_PICTURE_YET = "Waiting for the first picture from the camera. Try again in a moment."
    const val ORIENTATION_BUSY = "The picture is still turning. Try again in a second."
    const val NO_VIDEO_SUPPORT = "This device can't record video. You can still take photos and log temperatures to CSV."
    const val MIC_DENIED = "Recording without sound—the microphone isn't available, or permission was denied. You can allow it in your device's app settings."
    const val MIC_UNAVAILABLE = "Recording without sound—the microphone isn't available."

    fun encoderFailed(detail: String?) =
        "Couldn't start video recording" + (detail?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") + ". Try again. If it keeps failing, take photos instead or restart OpenIR."

    fun cannotOpen(name: String) = "Couldn't open $name. It may have been moved or deleted, or its storage may be disconnected. Check your save folder and try again."
    fun cannotRead(name: String, detail: String?) = "Couldn't read $name" + (detail?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "") + ". The file may be damaged or incomplete."
    fun playbackStopped(detail: String?) =
        "Playback stopped because the file couldn't be read" + (detail?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") +
            ". If it is on an SD card or USB drive, copy it to internal storage and open it again."

    /** Shown instead of the plain "Saved" toast when some CSV rows could not be written ([lost] rows). */
    fun csvSavedWithLosses(path: String, samples: Int, lost: Long) =
        "Saved $path ($samples samples), but $lost ${if (lost == 1L) "row" else "rows"} couldn't be written because the drive stopped accepting files. Check that your save folder's drive is connected and has free space."

    private fun why(detail: String?) = detail?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""

    /** The video stopped early (drive full, card removed) but everything recorded up to that point was kept. */
    fun recordingStoppedEarly(path: String, frames: Int, detail: String?) =
        "Saved $path ($frames frames), but recording stopped early because the drive stopped accepting files${why(detail)}. Your video up to that point was kept. Check that your save folder's drive is connected and has free space."

    /** The video was written but closing it failed, so some players may not open it. */
    fun recordingMaybeDamaged(path: String, frames: Int, detail: String?) =
        "Saved $path ($frames frames), but OpenIR couldn't finish the file cleanly${why(detail)}, so it might not play in every app. Check that your save folder's drive is connected and has free space."

    /** The video is fine; only the extra playback data file stopped early. */
    fun recordingDataStopped(dataPath: String) =
        "Saved your video, but the playback data file $dataPath stopped early because the drive stopped accepting files. The video is complete. Check that your save folder's drive is connected and has free space."

    const val RECORDING_STOPPED_IN_BACKGROUND = "Recording stopped because OpenIR went to the background."

    const val RECORDING_FAILED_HINT = " The video wasn't saved. If your save folder is on an SD card or USB drive, choose an internal folder and try again."
    const val DROPPED_FRAMES_HINT = " The storage couldn't keep up, so some frames were skipped. Saving to internal storage avoids this."

    /** Warning shown under the save folder setting: applies to photos, video and CSV, not only playback. */
    const val SLOW_STORAGE_WARNING =
        "For best results, save your files to fast, solid-state storage (such as your phone's internal storage or a computer's SSD). SD cards, USB drives, hard drives, and network shares are slower—photos and CSV logs may take longer to save, and videos recorded to them can skip frames or fail."
}
