package com.novo.drive.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novo.drive.core.files.ShareLinkDownloadEvent
import com.novo.drive.core.files.ShareLinkExpiry
import com.novo.drive.core.files.ShareLinkPayload
import com.novo.drive.core.files.ShareLinkService
import com.novo.drive.core.files.ShareLinkUploadEvent
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.presentation.common.Formatters
import com.novo.drive.presentation.common.isBengaliUi
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.components.craft.CraftSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ShareLinkDialog(
    file: DriveFile,
    onDismiss: () -> Unit
) {
    val shareLinkService: ShareLinkService = koinInject()
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    val isBn = isBengaliUi()
    val scope = rememberCoroutineScope()

    var selectedExpiry by remember(file.id) { mutableStateOf(ShareLinkExpiry.THREE_DAYS) }
    var uploadEvent by remember(file.id) { mutableStateOf<ShareLinkUploadEvent?>(null) }
    var activeJob by remember(file.id) { mutableStateOf<Job?>(null) }
    var copied by remember(file.id) { mutableStateOf(false) }

    DisposableEffect(file.id) {
        onDispose {
            activeJob?.cancel()
            activeJob = null
        }
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_RESET_DELAY_MS)
            copied = false
        }
    }

    fun startUpload() {
        activeJob?.cancel()
        copied = false
        uploadEvent = ShareLinkUploadEvent.Preparing(0L, file.sizeBytes.coerceAtLeast(0L))
        activeJob = scope.launch {
            try {
                shareLinkService.createShareLink(file, selectedExpiry).collect { event ->
                    uploadEvent = event
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                uploadEvent = ShareLinkUploadEvent.Failed(
                    t.message?.takeIf { it.isNotBlank() }
                        ?: if (isBn) "শেয়ার লিংক তৈরি করা যায়নি।" else "Failed to create share link."
                )
            } finally {
                activeJob = null
            }
        }
    }

    val isBusy = uploadEvent is ShareLinkUploadEvent.Preparing ||
        uploadEvent is ShareLinkUploadEvent.Uploading

    AlertDialog(
        onDismissRequest = {
            if (!isBusy) onDismiss()
        },
        icon = {
            val icon = when (uploadEvent) {
                is ShareLinkUploadEvent.Completed -> Icons.Filled.CheckCircle
                is ShareLinkUploadEvent.Failed -> Icons.Filled.ErrorOutline
                else -> Icons.Filled.Link
            }
            val tint = when (uploadEvent) {
                is ShareLinkUploadEvent.Failed -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.primary
            }
            Icon(imageVector = icon, contentDescription = null, tint = tint)
        },
        title = {
            val titleText = when (uploadEvent) {
                is ShareLinkUploadEvent.Preparing,
                is ShareLinkUploadEvent.Uploading -> if (isBn) "শেয়ার লিংক তৈরি হচ্ছে" else "Creating share link"
                is ShareLinkUploadEvent.Completed -> if (isBn) "শেয়ার লিংক প্রস্তুত" else "Share link ready"
                is ShareLinkUploadEvent.Failed -> if (isBn) "লিংক তৈরি ব্যর্থ" else "Link creation failed"
                null -> if (isBn) "শেয়ার লিংক তৈরি করুন" else "Share link"
            }
            Text(text = titleText)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(CraftSpacing.Sm)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(CraftSpacing.Xxs)) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = Formatters.bytes(file.sizeBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                when (val event = uploadEvent) {
                    null -> {
                        Text(
                            text = if (isBn) "লিংকের মেয়াদ" else "Link expires in",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(CraftSpacing.Xs),
                            verticalArrangement = Arrangement.spacedBy(CraftSpacing.Xxs),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            ShareLinkExpiry.entries.forEach { expiry ->
                                FilterChip(
                                    selected = selectedExpiry == expiry,
                                    onClick = { selectedExpiry = expiry },
                                    label = { Text(expiry.localizedLabel(isBn)) }
                                )
                            }
                        }

                        if (file.isEncrypted) {
                            Surface(
                                shape = CraftShapes.CardCompact,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(CraftSpacing.Sm),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(CraftSpacing.Xs)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.LockOpen,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(CraftSizes.IconSm)
                                    )
                                    Text(
                                        text = if (isBn) {
                                            "লিংকের জন্য ফাইলটির একটি অস্থায়ী ডিক্রিপ্টেড কপি আপলোড করা হবে।"
                                        } else {
                                            "A temporary decrypted copy will be uploaded for the link."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                        }
                    }

                    is ShareLinkUploadEvent.Preparing -> {
                        TransferProgressSection(
                            label = if (isBn) "ফাইল প্রস্তুত করা হচ্ছে..." else "Preparing file...",
                            bytesTransferred = event.bytesTransferred,
                            bytesTotal = event.bytesTotal
                        )
                    }

                    is ShareLinkUploadEvent.Uploading -> {
                        TransferProgressSection(
                            label = if (isBn) "আপলোড হচ্ছে..." else "Uploading...",
                            bytesTransferred = event.bytesTransferred,
                            bytesTotal = event.bytesTotal
                        )
                    }

                    is ShareLinkUploadEvent.Completed -> {
                        Text(
                            text = if (isBn) {
                                "মেয়াদ: ${event.expiryLabel}"
                            } else {
                                "Expires in ${event.expiryLabel}"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Surface(
                            shape = CraftShapes.CardCompact,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            SelectionContainer {
                                Text(
                                    text = event.webLink,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(CraftSpacing.Sm)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(CraftSpacing.Xs)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(event.webLink))
                                    copied = true
                                },
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(CraftSpacing.Xxs))
                                Text(
                                    text = if (copied) {
                                        if (isBn) "কপি হয়েছে" else "Copied"
                                    } else {
                                        if (isBn) "লিংক কপি" else "Copy link"
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    runCatching { uriHandler.openUri(event.webLink) }
                                },
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.OpenInBrowser,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(CraftSpacing.Xxs))
                                Text(
                                    text = if (isBn) "ব্রাউজার" else "Open in browser",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    is ShareLinkUploadEvent.Failed -> {
                        Text(
                            text = event.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (uploadEvent) {
                null -> {
                    Button(
                        onClick = { startUpload() },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(if (isBn) "লিংক তৈরি করুন" else "Create link")
                    }
                }

                is ShareLinkUploadEvent.Preparing,
                is ShareLinkUploadEvent.Uploading -> Unit

                is ShareLinkUploadEvent.Completed -> {
                    Button(
                        onClick = onDismiss,
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(if (isBn) "সম্পন্ন" else "Done")
                    }
                }

                is ShareLinkUploadEvent.Failed -> {
                    Button(
                        onClick = { startUpload() },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(if (isBn) "আবার চেষ্টা করুন" else "Try again")
                    }
                }
            }
        },
        dismissButton = {
            when (uploadEvent) {
                null,
                is ShareLinkUploadEvent.Preparing,
                is ShareLinkUploadEvent.Uploading -> {
                    OutlinedButton(
                        onClick = {
                            activeJob?.cancel()
                            activeJob = null
                            onDismiss()
                        },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(if (isBn) "বাতিল" else "Cancel")
                    }
                }

                is ShareLinkUploadEvent.Failed -> {
                    OutlinedButton(
                        onClick = onDismiss,
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(if (isBn) "বন্ধ করুন" else "Close")
                    }
                }

                is ShareLinkUploadEvent.Completed -> Unit
            }
        }
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun IncomingShareDownloadDialog(
    payload: ShareLinkPayload,
    onDismiss: () -> Unit
) {
    val shareLinkService: ShareLinkService = koinInject()
    val isBn = isBengaliUi()

    var retryToken by remember(payload) { mutableIntStateOf(0) }
    var downloadEvent by remember(payload) {
        mutableStateOf<ShareLinkDownloadEvent>(
            ShareLinkDownloadEvent.Progress(0L, payload.sizeBytes.coerceAtLeast(0L))
        )
    }

    LaunchedEffect(payload, retryToken) {
        downloadEvent = ShareLinkDownloadEvent.Progress(0L, payload.sizeBytes.coerceAtLeast(0L))
        try {
            shareLinkService.downloadSharedFile(payload).collect { event ->
                downloadEvent = event
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            downloadEvent = ShareLinkDownloadEvent.Failed(
                t.message?.takeIf { it.isNotBlank() }
                    ?: if (isBn) "ফাইল ডাউনলোড করা যায়নি।" else "Failed to download shared file."
            )
        }
    }

    val isDownloading = downloadEvent is ShareLinkDownloadEvent.Progress

    AlertDialog(
        onDismissRequest = {
            if (!isDownloading) onDismiss()
        },
        icon = {
            val icon = when (downloadEvent) {
                is ShareLinkDownloadEvent.Completed -> Icons.Filled.CheckCircle
                is ShareLinkDownloadEvent.Failed -> Icons.Filled.ErrorOutline
                is ShareLinkDownloadEvent.Progress -> Icons.Filled.Download
            }
            val tint = when (downloadEvent) {
                is ShareLinkDownloadEvent.Failed -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.primary
            }
            Icon(imageVector = icon, contentDescription = null, tint = tint)
        },
        title = {
            val titleText = when (downloadEvent) {
                is ShareLinkDownloadEvent.Progress -> if (isBn) "শেয়ার করা ফাইল ডাউনলোড হচ্ছে" else "Downloading shared file"
                is ShareLinkDownloadEvent.Completed -> if (isBn) "ডাউনলোড সম্পন্ন" else "Download complete"
                is ShareLinkDownloadEvent.Failed -> if (isBn) "ডাউনলোড ব্যর্থ" else "Download failed"
            }
            Text(text = titleText)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(CraftSpacing.Sm)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(CraftSpacing.Xxs)) {
                    Text(
                        text = payload.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (payload.sizeBytes > 0L) {
                        Text(
                            text = Formatters.bytes(payload.sizeBytes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                when (val event = downloadEvent) {
                    is ShareLinkDownloadEvent.Progress -> {
                        val total = if (event.bytesTotal > 0L) event.bytesTotal else payload.sizeBytes.coerceAtLeast(0L)
                        TransferProgressSection(
                            label = if (isBn) "Downloads-এ সেভ হচ্ছে..." else "Saving to Downloads...",
                            bytesTransferred = event.bytesTransferred,
                            bytesTotal = total
                        )
                    }

                    is ShareLinkDownloadEvent.Completed -> {
                        Text(
                            text = if (isBn) "Downloads-এ সেভ হয়েছে" else "Saved to Downloads",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Surface(
                            shape = CraftShapes.CardCompact,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(CraftSpacing.Sm),
                                verticalArrangement = Arrangement.spacedBy(CraftSpacing.Xxs)
                            ) {
                                Text(
                                    text = event.fileName,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (event.savedPath.isNotBlank()) {
                                    Text(
                                        text = event.savedPath,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    is ShareLinkDownloadEvent.Failed -> {
                        Text(
                            text = event.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (downloadEvent) {
                is ShareLinkDownloadEvent.Progress -> Unit
                is ShareLinkDownloadEvent.Completed -> {
                    Button(
                        onClick = onDismiss,
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(if (isBn) "সম্পন্ন" else "Done")
                    }
                }

                is ShareLinkDownloadEvent.Failed -> {
                    Button(
                        onClick = { retryToken++ },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(if (isBn) "আবার চেষ্টা করুন" else "Try again")
                    }
                }
            }
        },
        dismissButton = {
            when (downloadEvent) {
                is ShareLinkDownloadEvent.Progress -> {
                    OutlinedButton(
                        onClick = onDismiss,
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(if (isBn) "বাতিল" else "Cancel")
                    }
                }

                is ShareLinkDownloadEvent.Failed -> {
                    OutlinedButton(
                        onClick = onDismiss,
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(if (isBn) "বন্ধ করুন" else "Close")
                    }
                }

                is ShareLinkDownloadEvent.Completed -> Unit
            }
        }
    )
}

@Composable
private fun TransferProgressSection(
    label: String,
    bytesTransferred: Long,
    bytesTotal: Long
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CraftSpacing.Xs)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (bytesTotal > 0L) {
            val fraction = (bytesTransferred.toFloat() / bytesTotal.toFloat()).coerceIn(0f, 1f)
            val percent = (fraction * 100f).toInt().coerceIn(0, 100)
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "${Formatters.bytes(bytesTransferred)} / ${Formatters.bytes(bytesTotal)} ($percent%)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (bytesTransferred > 0L) {
                Text(
                    text = Formatters.bytes(bytesTransferred),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun ShareLinkExpiry.localizedLabel(isBn: Boolean): String = if (!isBn) {
    label
} else {
    when (this) {
        ShareLinkExpiry.ONE_HOUR -> "১ ঘণ্টা"
        ShareLinkExpiry.TWELVE_HOURS -> "১২ ঘণ্টা"
        ShareLinkExpiry.ONE_DAY -> "২৪ ঘণ্টা"
        ShareLinkExpiry.THREE_DAYS -> "৩ দিন"
    }
}

private const val COPIED_RESET_DELAY_MS = 2_500L
