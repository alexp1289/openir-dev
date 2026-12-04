package com.openirstudio.platform

import androidx.compose.runtime.Composable

@Composable
actual fun PlatformOverscroll(content: @Composable () -> Unit) {
    // Compose Desktop (Windows / Linux) has no touch-style overscroll effect: wheel, trackpad and scrollbar scrolling stop cleanly at
    // the top and bottom edges. Intentionally left as-is so no rubber-band can ever be introduced here.
    content()
}
