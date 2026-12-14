package com.novo.drive.presentation.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier

@Composable
actual fun LiveQrScanner(
    onResult: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier,
) {
    // Desktop has no camera path — immediately invoke onCancel so callers never get stranded.
    LaunchedEffect(Unit) {
        onCancel()
    }
}
