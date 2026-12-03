package com.openirstudio

import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.openirstudio.platform.DesktopServices
import com.openirstudio.ui.App

fun main() = application {
    val services = remember { DesktopServices.create() }
    Window(
        onCloseRequest = ::exitApplication,
        title = "Open IR Studio",
        state = rememberWindowState(size = DpSize(1100.dp, 780.dp)),
    ) { App(services) }
}
