package com.wbackup.webdav.ui

import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 通过 CompositionLocal 把手写依赖容器的 [AppViewModelFactory] 注入到各屏幕，
 * 避免每个 Composable 都手动传递 factory。
 */
val LocalViewModelFactory = staticCompositionLocalOf<AppViewModelFactory> {
    error("LocalViewModelFactory 未被提供，请检查 MainActivity 的 CompositionLocalProvider")
}
