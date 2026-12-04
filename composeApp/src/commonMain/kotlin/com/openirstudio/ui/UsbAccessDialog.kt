package com.openirstudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openirstudio.platform.UsbAccessHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Linux only: shown while the camera is attached but libusb reports `LIBUSB_ERROR_ACCESS`.
 * "Grant USB Access" installs a udev rule through `pkexec` (native graphical password prompt) and the camera
 * manager's normal 2 s reconnect loop then connects by itself. If pkexec is missing or fails, the exact rule and
 * shell command are shown with a "Copy Command" button.
 */
@Composable
fun UsbAccessDialog(helper: UsbAccessHelper, denied: StateFlow<Boolean>, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }

    fun grant() {
        busy = true; failure = null
        scope.launch {
            val err = helper.grant()
            if (err != null) { failure = err; busy = false; return@launch }
            // Rule installed: the camera manager retries every ~2 s and clears `denied` on success, which closes this dialog.
            repeat(12) { if (denied.value) delay(500) }
            if (denied.value) failure = "The rule was installed but the camera is still blocked. Unplug and re-plug the camera, or run the command below."
            busy = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        shape = RoundedCornerShape(4.dp),
        title = { Text("USB camera needs permission") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Linux needs a one-time USB permission setup before OpenIR can talk to your Thermal Master camera. " +
                    "Click Grant USB Access and enter your password when asked. Nothing else is changed, and you will not need to do this again.")
                if (busy) Text("Setting up USB access…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                failure?.let { msg ->
                    Text(msg, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                    Text("Or copy this into a terminal, then press Enter:", fontSize = 13.sp)
                    Text(helper.manualCommand, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(2.dp)).padding(8.dp))
                    OutlinedButton({ clipboard.setText(AnnotatedString(helper.manualCommand)); copied = true }, shape = RoundedCornerShape(2.dp)) {
                        Text(if (copied) "Copied" else "Copy Command")
                    }
                }
            }
        },
        confirmButton = { TextButton(::grant, enabled = !busy, shape = RoundedCornerShape(2.dp)) { Text("Grant USB Access") } },
        dismissButton = { TextButton(onDismiss, enabled = !busy, shape = RoundedCornerShape(2.dp)) { Text("Not now") } },
    )
}
