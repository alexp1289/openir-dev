package com.openir.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.platform.FileKind

/** Page text of the first-run flow. Plain words, no jargon; US spelling. */
object Onboarding {
    const val LAST_PAGE = 1
    const val PAGE_COUNT = LAST_PAGE + 1

    const val WELCOME_TITLE = "Welcome to OpenIR"
    const val WELCOME_INTRO = "OpenIR is a free, open-source app for thermal cameras. It works fully offline—no account, no cloud, and no tracking."
    const val DEMO_TITLE = "No Camera With You? Try Demo Mode"
    const val DEMO_BODY = "Demo Mode shows simulated heat so you can explore every button without a camera. When you plug in a supported thermal camera, OpenIR switches to it automatically."
    const val HELP_TITLE = "Need a Hand?"
    const val HELP_BODY = "The Help Guide explains every button and shortcut in plain language. You can open it any time from Settings → Controls & Help Guide."

    const val STORAGE_TITLE = "Where Your Files Are Saved"
    const val STORAGE_BODY = "Your photos (PNG), videos (MP4), temperature logs (CSV), and playback data are saved straight to standard folders you can open with any file manager—never locked inside the app."
    const val STORAGE_CURRENT_DEFAULT = "Current Folder (Default)"
    const val STORAGE_CURRENT_CUSTOM = "Current Folder"
    const val STORAGE_SLOW_TITLE = "Slower Storage"
    const val STORAGE_SLOW_BODY = "For best results, save your files to fast, solid-state storage (such as your phone's internal storage or a computer's SSD). SD cards, USB drives, hard drives, and network shares are slower—photos and CSV logs may take longer to save, and videos recorded to them can skip frames or fail."
    const val STORAGE_ALL_FILES_TITLE = "Optional: Save to /OpenIR on Internal Storage"
    const val STORAGE_ALL_FILES_BODY = "Allow All Files Access to use a top-level OpenIR folder for your files. If you skip this, OpenIR will use Downloads/OpenIR with the same folder layout. Your files never leave your device."
    const val STORAGE_ALLOW_ALL_FILES = "Allow All Files Access"
    const val STORAGE_CHOOSE_FOLDER = "Choose Save Folder…"
    const val STORAGE_KEEP_DEFAULT = "Keep the Default Folder for Now"
    const val STORAGE_LATER = "You can change this at any time in Settings → File Access and Storage."
}

/**
 * First-run flow and "replay" from the Help Guide: two clean full-screen pages (Welcome, Save folder) on an opaque background. It replaces the
 * floating tip and the storage pop-up, so nothing is drawn over the live thermal view or the scale bar. Buttons sit in a fixed bottom bar and
 * the text scrolls above it, so nothing is clipped at any size or display scale.
 */
@Composable
internal fun OnboardingScreen(state: OpenIrState, hud: HudController, onPickFolder: () -> Unit) {
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    val page = state.onboardingPage
    val last = page == Onboarding.LAST_PAGE
    Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(0.dp), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                Column(
                    Modifier.widthIn(max = 560.dp).fillMaxWidth().align(Alignment.CenterHorizontally).windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("Step ${page + 1} of ${Onboarding.PAGE_COUNT}", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    if (last) StoragePage(state, onPickFolder) else WelcomePage(state)
                }
            }
            HorizontalDivider()
            Row(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().align(Alignment.CenterHorizontally).windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (last) TextButton({ state.onboardingBack() }, shape = RoundedCornerShape(2.dp)) { Text("Back") }
                Box(Modifier.weight(1f))
                if (last) Button({ state.finishOnboarding() }, shape = RoundedCornerShape(4.dp)) { Text("Get Started") }
                else Button({ state.onboardingNext() }, shape = RoundedCornerShape(4.dp)) { Text("Next") }
            }
        }
    }
}

@Composable
private fun SectionText(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(body, fontSize = 14.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun WelcomePage(state: OpenIrState) {
    Text(Onboarding.WELCOME_TITLE, fontSize = 28.sp, fontWeight = FontWeight.Bold)
    Text(Onboarding.WELCOME_INTRO, fontSize = 15.sp, lineHeight = 22.sp)
    SectionText(Onboarding.DEMO_TITLE, Onboarding.DEMO_BODY)
    SectionText(Onboarding.HELP_TITLE, Onboarding.HELP_BODY)
    TextButton({ state.finishOnboarding(openHelp = true) }, shape = RoundedCornerShape(2.dp)) { Text("Open the Help Guide Now") }
}

@Composable
private fun StoragePage(state: OpenIrState, onPickFolder: () -> Unit) {
    val s = state.settings
    Text(Onboarding.STORAGE_TITLE, fontSize = 28.sp, fontWeight = FontWeight.Bold)
    Text(Onboarding.STORAGE_BODY, fontSize = 15.sp, lineHeight = 22.sp)
    val where = state.services.storage.describe(s.photoFolder, FileKind.DATA)
    SectionText(if (s.photoFolder == null) Onboarding.STORAGE_CURRENT_DEFAULT else Onboarding.STORAGE_CURRENT_CUSTOM, where)
    SectionText(Onboarding.STORAGE_SLOW_TITLE, Onboarding.STORAGE_SLOW_BODY)
    val allFiles = state.services.allFilesAccess
    if (allFiles != null && !state.allFilesGranted) {
        SectionText(Onboarding.STORAGE_ALL_FILES_TITLE, Onboarding.STORAGE_ALL_FILES_BODY)
        OutlinedButton({ s.allFilesPrompted = true; allFiles.request() }, shape = RoundedCornerShape(4.dp)) { Text(Onboarding.STORAGE_ALLOW_ALL_FILES) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Button(onPickFolder, Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp)) { Text(Onboarding.STORAGE_CHOOSE_FOLDER) }
        TextButton({ state.finishOnboarding() }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(2.dp)) { Text(Onboarding.STORAGE_KEEP_DEFAULT) }
    }
    Text(Onboarding.STORAGE_LATER, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
