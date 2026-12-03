package com.openirstudio.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openirstudio.platform.CaptureMeta
import com.openirstudio.platform.CaptureNames
import com.openirstudio.platform.FileKind
import com.openirstudio.platform.RenameResult
import com.openirstudio.platform.StoredFile
import kotlinx.coroutines.launch
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** Browse saved photos / videos, filter by name, tag or note, and rename / tag them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilesScreen(state: StudioState, hud: HudController) {
    val s = state.settings
    var files by remember { mutableStateOf<List<StoredFile>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(state.filesVersion) {
        files = state.services.storage.listCaptures(s.photoFolder, s.videoFolder, s.separateFolders)
        loading = false
    }
    val allTags = remember(files) { files.flatMap { it.meta.tags }.distinct().sorted() }
    val shown = remember(files, query) { files.filter { CaptureNames.matches(it, query) } }
    fun openFolder() {
        if (!state.services.storage.openFolder(s.photoFolder, FileKind.PHOTO, s.separateFolders))
            state.toast = "No file manager found. Files are in " + state.services.storage.describe(s.photoFolder, FileKind.PHOTO, s.separateFolders)
    }
    SubPage(state, hud, "Files", { state.screen = Screen.LIVE }, action = { TextButton(::openFolder, shape = RoundedCornerShape(2.dp)) { Text("Open Folder") } }) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search name, tag or note") },
            trailingIcon = { if (query.isNotEmpty()) TextButton({ query = "" }, shape = RoundedCornerShape(2.dp)) { Text("✕") } })
        if (allTags.isNotEmpty()) {
            FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (t in allTags) FilterChip(query.trim().equals(t, true), { query = if (query.trim().equals(t, true)) "" else t }, { Text(t, fontSize = 12.sp) })
            }
        }
        Text(
            when {
                loading -> "Loading…"
                files.isEmpty() -> "No saved photos or videos yet."
                shown.isEmpty() -> "No captures match “${query.trim()}”."
                else -> "${shown.size} of ${files.size} captures"
            },
            Modifier.padding(vertical = 8.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        for (f in shown) FileCard(f) { state.renameTarget = f }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FileCard(f: StoredFile, onEdit: () -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(f.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (f.meta.note.isNotBlank()) Text(f.meta.note, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (f.meta.tags.isNotEmpty()) Text(f.meta.tags.joinToString("  ·  ") { "#$it" }, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text((if (f.isVideo) "Video" else "Photo") + " · " + sizeText(f.sizeBytes) + " · " + dateText(f.modifiedMs), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onEdit, shape = RoundedCornerShape(2.dp)) { Text("✎ Rename / Tag") }
        }
    }
}

private fun sizeText(b: Long) = when {
    b >= 1_000_000 -> "${(b / 100_000) / 10.0} MB"
    b >= 1_000 -> "${b / 1_000} KB"
    else -> "$b B"
}

private fun dateText(ms: Long): String {
    if (ms <= 0) return ""
    val t = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.currentSystemDefault())
    fun p(v: Int) = v.toString().padStart(2, '0')
    return "${t.year}-${p(t.monthNumber)}-${p(t.dayOfMonth)} ${p(t.hour)}:${p(t.minute)}"
}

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
