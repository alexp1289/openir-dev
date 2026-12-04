package com.openirstudio.platform

import androidx.compose.runtime.Composable

/**
 * Applies the platform's native overscroll behaviour to every scrollable inside [content] (Settings, sub-pages, dialogs).
 * Android: the system elastic stretch (Android 12+) or glow effect, which also responds on short pages whose content fits the viewport.
 * Desktop (Windows / Linux): no overscroll at all, so wheel, trackpad and scrollbar scrolling stop cleanly at the edges.
 * Never wrap the live thermal canvas: dragging there must move spot markers, not stretch the image.
 */
@Composable
expect fun PlatformOverscroll(content: @Composable () -> Unit)
