package com.novo.drive.presentation.components

import com.novo.drive.core.files.ShareFailureReason
import com.novo.drive.core.files.ShareFilePreparer
import com.novo.drive.core.files.SharePrepareEvent
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.presentation.common.UiText
import com.novo.drive.presentation.files.IplusShareRequest
import com.novo.drive.resources.Res
import com.novo.drive.resources.files_share_needs_local
import com.novo.drive.resources.share_error_decrypt_failed
import com.novo.drive.resources.share_error_download_failed
import com.novo.drive.resources.share_error_key_unavailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

sealed interface SharePreparationState {
    data object Idle : SharePreparationState

    data class Preparing(
        val fileIndex: Int,
        val totalFiles: Int,
        val fileName: String,
        val bytesTransferred: Long,
        val bytesTotal: Long
    ) : SharePreparationState
}

/**
 * Coordinates preparing local or cloud-only files for sharing, exposing live download/decryption
 * progress and safe cancellation cleanup across any screen.
 */
class SharePreparationSession(
    private val preparer: ShareFilePreparer,
    private val scope: CoroutineScope,
    private val onMessage: (UiText) -> Unit
) {

    private val _state = MutableStateFlow<SharePreparationState>(SharePreparationState.Idle)
    val state: StateFlow<SharePreparationState> = _state.asStateFlow()

    private val _requests = Channel<IplusShareRequest>(Channel.BUFFERED)
    val requests: Flow<IplusShareRequest> = _requests.receiveAsFlow()

    private var activeJob: Job? = null
    private var activeToken: Any? = null

    fun share(files: List<DriveFile>) {
        if (files.isEmpty()) return
        activeJob?.cancel()
        val token = Any()
        activeToken = token
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                preparer.prepare(files).collect { event ->
                    when (event) {
                        is SharePrepareEvent.Progress -> {
                            _state.value = SharePreparationState.Preparing(
                                fileIndex = event.fileIndex,
                                totalFiles = event.totalFiles,
                                fileName = event.fileName,
                                bytesTransferred = event.fileBytesTransferred,
                                bytesTotal = event.fileBytesTotal
                            )
                        }

                        is SharePrepareEvent.Completed -> {
                            if (activeToken === token) _state.value = SharePreparationState.Idle
                            _requests.trySend(IplusShareRequest(event.paths, event.mimeType))
                            if (event.skippedCount > 0) {
                                onMessage(UiText.Resource(Res.string.files_share_needs_local))
                            }
                        }

                        is SharePrepareEvent.Failed -> {
                            if (activeToken === token) _state.value = SharePreparationState.Idle
                            onMessage(failureMessage(event.reason))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                if (activeToken === token) {
                    _state.value = SharePreparationState.Idle
                    activeJob = null
                    activeToken = null
                }
            }
        }
        activeJob = job
        job.start()
    }

    fun cancel() {
        val job = activeJob
        activeJob = null
        activeToken = null
        _state.value = SharePreparationState.Idle
        job?.cancel()
    }

    private fun failureMessage(reason: ShareFailureReason): UiText = when (reason) {
        ShareFailureReason.NO_FILES_AVAILABLE -> UiText.Resource(Res.string.files_share_needs_local)
        ShareFailureReason.KEY_UNAVAILABLE -> UiText.Resource(Res.string.share_error_key_unavailable)
        ShareFailureReason.DOWNLOAD_FAILED -> UiText.Resource(Res.string.share_error_download_failed)
        ShareFailureReason.DECRYPT_FAILED -> UiText.Resource(Res.string.share_error_decrypt_failed)
    }
}
