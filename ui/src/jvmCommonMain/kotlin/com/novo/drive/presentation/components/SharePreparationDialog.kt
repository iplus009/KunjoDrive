package com.novo.drive.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novo.drive.presentation.common.Formatters
import com.novo.drive.presentation.platform.LocalFileSharer
import com.novo.drive.resources.Res
import com.novo.drive.resources.common_cancel
import com.novo.drive.resources.preview_progress_bytes
import com.novo.drive.resources.preview_share_chooser_title
import com.novo.drive.resources.share_preparing_file_count
import com.novo.drive.resources.share_preparing_title
import org.jetbrains.compose.resources.stringResource

@Composable
fun CollectShareHost(
    session: SharePreparationSession,
    onShared: ((paths: List<String>, mimeType: String) -> Unit)? = null
) {
    val state by session.state.collectAsStateWithLifecycle()
    val fileSharer = LocalFileSharer.current
    val chooserTitle = stringResource(Res.string.preview_share_chooser_title)

    LaunchedEffect(session, fileSharer, chooserTitle) {
        session.requests.collect { request ->
            if (onShared != null) {
                onShared(request.paths, request.mimeType)
            } else {
                fileSharer.share(request.paths, request.mimeType, chooserTitle)
            }
        }
    }

    val preparing = state as? SharePreparationState.Preparing
    if (preparing != null) {
        SharePreparationDialog(
            state = preparing,
            onCancel = session::cancel
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SharePreparationDialog(
    state: SharePreparationState.Preparing,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(text = stringResource(Res.string.share_preparing_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = state.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (state.totalFiles > 1) {
                    Text(
                        text = stringResource(
                            Res.string.share_preparing_file_count,
                            state.fileIndex + 1,
                            state.totalFiles
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.bytesTotal > 0L) {
                    val fraction = (state.bytesTransferred.toFloat() / state.bytesTotal).coerceIn(0f, 1f)
                    LinearWavyProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = stringResource(
                            Res.string.preview_progress_bytes,
                            Formatters.bytes(state.bytesTransferred),
                            Formatters.bytes(state.bytesTotal)
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onCancel, shapes = ButtonDefaults.shapes()) {
                Text(text = stringResource(Res.string.common_cancel))
            }
        }
    )
}
