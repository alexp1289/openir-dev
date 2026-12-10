package com.openir.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Search box text, the control currently highlighted after a jump, and whether the box has keyboard focus.
 * Lives in [OpenIrState] (not in the Settings composable) because the root page is left and re-entered when a result opens a sub-page.
 */
@Stable
class SettingsSearchState {
    var query by mutableStateOf("")
    /** Anchor id of the row to scroll to / flash, or null. Cleared by the row itself once the flash ends (and by a safety timeout in `App`). */
    var anchor by mutableStateOf<String?>(null)
    /** Explanation shown under the redirected-to parent row (cleared with the query, or once the parent is on and the note is moot). */
    var note by mutableStateOf<Pair<String, String>?>(null)
    /** True while the search field has focus: the global bench hotkeys (Space, R, P, H, N, L, 3) must not eat typing. */
    var inputFocused by mutableStateOf(false)

    /** Opens the target page and asks its row to scroll into view. The query is kept so Back returns to the same results. */
    internal fun jump(state: OpenIrState, target: SettingsJump) {
        note = target.note?.let { target.anchorId to it }
        anchor = target.anchorId
        state.screen = target.screen
    }

    /** Forgets the query and any pending highlight (leaving Settings, or the clear button). */
    fun reset() { query = ""; anchor = null; note = null }

    /** Escape / Back: first clears an active query, otherwise lets the caller navigate. Returns true when it consumed the event. */
    fun consumeBack(): Boolean = if (query.isNotEmpty()) { query = ""; true } else false
}

internal val LocalSettingsSearch = compositionLocalOf<SettingsSearchState?> { null }

/**
 * Marks the composable as a jump target. Once [id] is the active anchor AND the row has actually been laid out on the (freshly opened)
 * page, it is scrolled into view and pulsed twice with the primary colour (~1.5 s); only then is the anchor released. The pulse is an
 * explicit animation from 0, so it is visible even when the row appears with the page. Outside Settings (no provider) it is a no-op.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.settingAnchor(id: String): Modifier {
    val search = LocalSettingsSearch.current ?: return this
    val requester = remember { BringIntoViewRequester() }
    val pulse = remember { Animatable(0f) }
    var laidOut by remember { mutableStateOf(false) }
    val active = search.anchor == id
    val color = MaterialTheme.colorScheme.primary
    LaunchedEffect(active, laidOut) {
        if (!active || !laidOut) return@LaunchedEffect
        withFrameNanos { } // one more frame so the scroll container knows its range
        requester.bringIntoView()
        delay(150)         // let the scroll settle before the pulse starts
        repeat(2) {
            pulse.animateTo(0.45f, tween(260))
            pulse.animateTo(0.08f, tween(360))
        }
        pulse.animateTo(0f, tween(400))
        if (search.anchor == id) search.anchor = null
    }
    return this.bringIntoViewRequester(requester)
        .onGloballyPositioned { laidOut = true }
        .drawBehind { if (pulse.value > 0f) drawRect(color.copy(alpha = pulse.value)) }
}

/**
 * Wraps non-row content (choice groups, pickers, nav cards) as a jump target for [entry].
 * Children are laid out top to bottom: a `Box` here would stack multi-part controls (hint + group labels + chips, title + slider +
 * subtitle) on top of each other.
 */
@Composable
internal fun SettingAnchor(entry: SettingEntry, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.settingAnchor(entry.id), content = content)
}

/** Compact single-line field (≈44 dp, one touch target) with a clear button; nothing else is added to the page while idle. */
@Composable
internal fun SettingsSearchBar(search: SettingsSearchState) {
    val focusManager = LocalFocusManager.current
    val outline = MaterialTheme.colorScheme.outline
    val onSurface = MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp).heightIn(min = 44.dp)
            .border(1.dp, outline.copy(alpha = if (search.inputFocused) 1f else 0.5f), RoundedCornerShape(4.dp))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⌕", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp))
        Box(Modifier.weight(1f)) {
            BasicTextField(
                value = search.query, onValueChange = { search.query = it.take(80) }, singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                modifier = Modifier.fillMaxWidth().onFocusChanged { search.inputFocused = it.isFocused }.semantics { contentDescription = "Search settings" },
            )
            if (search.query.isEmpty()) Text("Search settings", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        }
        if (search.query.isNotEmpty()) {
            Box(
                Modifier.size(44.dp).clickable { search.reset(); focusManager.clearFocus() }.semantics { contentDescription = "Clear search" },
                contentAlignment = Alignment.Center,
            ) { Text("✕", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** Result list (or the empty-state message) shown in place of the normal Settings cards while a query is active. */
@Composable
internal fun SettingsSearchResults(state: OpenIrState, search: SettingsSearchState, availability: SettingsAvailability, enabledParents: Set<String>) {
    val results by remember(availability) { derivedStateOf { SettingsSearch.search(search.query, availability) } }
    val focusManager = LocalFocusManager.current
    if (results.isEmpty()) {
        Text("No settings match “${search.query.trim()}”.", Modifier.fillMaxWidth().padding(vertical = 24.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Try a shorter word, or a synonym such as “palette”, “alarm” or “folder”.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    results.forEach { r -> key(r.entry.id) {
        Surface(
            Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable { focusManager.clearFocus(); search.jump(state, SettingsCatalog.jump(r.entry, enabledParents)) },
            shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.entry.title, style = MaterialTheme.typography.titleMedium)
                    Text(r.breadcrumb, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    if (r.entry.summary.isNotEmpty()) Text(r.entry.summary, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                }
                Text("›", fontSize = 24.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } }
}
