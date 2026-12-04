package com.openirstudio.platform

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.OverscrollConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

@OptIn(ExperimentalFoundationApi::class)
@Composable
actual fun PlatformOverscroll(content: @Composable () -> Unit) {
    // A non-null configuration enables Android's native EdgeEffect (stretch on Android 12+, glow before) on every scroll container below.
    CompositionLocalProvider(LocalOverscrollConfiguration provides OverscrollConfiguration(), content = content)
}
