package com.openirstudio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openirstudio.platform.CaptureMeta
import com.openirstudio.platform.CaptureNames
import com.openirstudio.platform.RenameResult
import com.openirstudio.platform.StoredFile
import kotlinx.coroutines.launch

/** Compact rename / quick-tag / note dialog. Never overwrites: a taken name shows a validation message. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RenameTagDialog(state: StudioState, hud: HudController, file: StoredFile) {
    val s = state.settings
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    var name by remember(file.id) { mutableStateOf(file.baseName) }
    var note by remember(file.id) { mutableStateOf(file.meta.note) }
    var tags by remember(file.id) { mutableStateOf(file.meta.tags) }
    var error by remember(file.id) { mutableStateOf<String?>(null) }
    var busy by remember(file.id) { mutableStateOf(false) }
    val ext = file.extension
    val cleaned = CaptureNames.sanitize(name, ext)
    val changedChars = name.isNotEmpty() && cleaned != name.trim()
    val chips = (CaptureNames.quickTags + tags).distinct()
    fun dismiss() { if (!busy) state.renameTarget = null }
    fun save() {
        if (busy) return
        if (cleaned.isEmpty()) { error = "Enter a file name"; return }
        busy = true
        scope.launch {
            val r = state.services.storage.updateCapture(s.photoFolder, s.videoFolder, s.separateFolders, file, cleaned, CaptureMeta(tags, note.trim()))
            busy = false
            when (r) {
                is RenameResult.Ok -> { state.renameTarget = null; state.filesVersion++; state.toast = "Saved ${r.newName}" }
                RenameResult.Exists -> error = "A file named “$cleaned.$ext” already exists in this folder. Choose another name."
                is RenameResult.Failed -> error = r.message
            }
        }
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        shape = RoundedCornerShape(4.dp),
        title = { Text("Rename / Tag") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it; error = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("File name") },
                    suffix = { Text(".$ext") }, isError = error != null,
                    supportingText = {
                        val msg = error ?: if (changedChars) "Saved as “$cleaned.$ext” (invalid characters replaced)" else null
                        if (msg != null) Text(msg)
                    })
                Text("Quick tags", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (t in chips) FilterChip(t in tags, {
                        tags = if (t in tags) tags - t else tags + t
                        name = CaptureNames.toggleTag(name.trim(), t); error = null
                    }, { Text(t, fontSize = 12.sp) })
                }
                OutlinedTextField(note, { note = it.replace('\n', ' ') }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Note / description (optional)") })
            }
        },
        confirmButton = { TextButton(::save, enabled = !busy, shape = RoundedCornerShape(2.dp)) { Text("Save") } },
        dismissButton = { TextButton(::dismiss, shape = RoundedCornerShape(2.dp)) { Text("Cancel") } },
    )
}
