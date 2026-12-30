package com.nuvio.app.features.home

import androidx.compose.runtime.Composable

@Composable
internal actual fun ProvideHomePrefetch(content: @Composable () -> Unit) = content()
