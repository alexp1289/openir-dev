package com.openir.platform

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.openir.diag.ReportStore
import kotlinx.coroutines.CompletableDeferred

/** Storage Access Framework tree picker: browse internal storage, SD cards and USB OTG drives; create folders. */
class SafFolderPicker(private val activity: ComponentActivity) : FolderPicker {
    private var pending: CompletableDeferred<Uri?>? = null
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            // Persist access across app restarts and device reboots.
            runCatching {
                activity.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
        pending?.complete(uri)
    }

    override suspend fun pickFolder(): String? {
        val d = CompletableDeferred<Uri?>()
        pending = d
        launcher.launch(null)
        return d.await()?.toString()
    }
}

object AndroidServices {
    /** Must be called from Activity.onCreate (registers the SAF picker before the Activity starts). */
    fun create(activity: ComponentActivity, reportStore: ReportStore? = null, multiWindow: kotlinx.coroutines.flow.StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(false), appInForeground: kotlinx.coroutines.flow.StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(true)) = PlatformServices(
        usb = AndroidUsbTransport(activity.applicationContext),
        storage = AndroidStorage(activity.applicationContext),
        folderPicker = SafFolderPicker(activity),
        capabilities = PlatformCapabilities(dynamicColor = true, brightnessBoost = true, systemBack = true, supportsGpuShaders = createGpuSuperRes() != null),
        allFilesAccess = AndroidAllFilesAccess(activity.applicationContext),
        videoEncoder = { AndroidVideoEncoder() },
        visibleCamera = AndroidVisibleCamera(activity),
        microphone = AndroidMicrophoneAccess(activity),
        textFilePicker = AndroidTextFilePicker(activity),
        reportStore = reportStore,
        usbInspector = AndroidUsbInspector(activity.applicationContext),
        multiWindow = multiWindow,
        appInForeground = appInForeground,
        alertSound = { runCatching { tone.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 200) } },
    )

    private val tone by lazy { android.media.ToneGenerator(android.media.AudioManager.STREAM_ALARM, 70) }
}
