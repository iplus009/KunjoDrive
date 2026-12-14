package com.novo.drive.presentation.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import com.novo.drive.core.bridge.AudioPlaybackState
import com.novo.drive.core.bridge.AudioTrackItem
import com.novo.drive.core.bridge.KunjoBridge
import com.novo.drive.core.common.bi
import com.novo.drive.core.files.ShareFilePreparer
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.repository.FileRepository
import com.novo.drive.presentation.common.CollectSnackbarMessages
import com.novo.drive.presentation.common.Formatters
import com.novo.drive.presentation.common.UiText
import com.novo.drive.presentation.components.CollectShareHost
import com.novo.drive.presentation.components.EmptyState
import com.novo.drive.presentation.components.SharePreparationSession
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.components.glass.LiquidGlassSearchBar
import com.novo.drive.presentation.platform.LocalFileSharer
import com.novo.drive.presentation.theme.AcousticStudioPalette
import com.novo.drive.presentation.theme.DedicatedAcousticStudioTheme
import com.novo.drive.presentation.theme.IplusTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import java.io.File
import java.net.URI
import java.util.Locale
import kotlin.math.abs

enum class MusicStudioTab { SONGS, CALL_RECORDS, VOICE_NOTES, PLAYLISTS }

private val CALL_RECORD_REGEX = Regex("(?i).*(call|recording|_20\\d{6}_|sound_recorder|record|audiorecord).*")
private val VOICE_NOTE_REGEX = Regex("(?i).*(ptt|opus|voice|note|audiomessage|telegram|whatsapp).*")
private val STRIP_AUDIO_EXT_REGEX = Regex("\\.(mp3|m4a|flac|wav|ogg|aac|opus|wma)$", RegexOption.IGNORE_CASE)

class IplusMusicPlayerViewModel(
    private val fileRepository: FileRepository,
    shareFilePreparer: ShareFilePreparer
) : ViewModel() {
    val tracks: StateFlow<List<DriveFile>> = fileRepository.observeAudioFiles()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _messages = MutableSharedFlow<UiText>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    val shareSession = SharePreparationSession(
        preparer = shareFilePreparer,
        scope = viewModelScope,
        onMessage = { _messages.tryEmit(it) }
    )

    suspend fun getTrackById(fileId: String): DriveFile? = fileRepository.getFile(fileId)

    fun toggleFavorite(fileId: String, favorite: Boolean) {
        viewModelScope.launch {
            fileRepository.setFilesFavorite(listOf(fileId), favorite)
        }
    }

    fun shareTrack(file: DriveFile) {
        shareSession.share(listOf(file))
    }
}

/**
 * Kunjo Audio Studio: Mastering-desk audio player & library powered by [KunjoBridge.media].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IplusMusicPlayerScreen(
    onBack: () -> Unit,
    initialFileId: String? = null,
    viewModel: IplusMusicPlayerViewModel = koinViewModel(),
    kunjoBridge: KunjoBridge = koinInject()
) {
    DedicatedAcousticStudioTheme {
        val palette = IplusTheme.palette
        val allTracks by viewModel.tracks.collectAsStateWithLifecycle()
        val currentAudio by kunjoBridge.media.currentAudio.collectAsStateWithLifecycle()
        val activeQueue by kunjoBridge.media.queue.collectAsStateWithLifecycle()
        val isShuffle by kunjoBridge.media.isShuffleEnabled.collectAsStateWithLifecycle()
        val repeatMode by kunjoBridge.media.repeatMode.collectAsStateWithLifecycle()
        val audioSessionId by kunjoBridge.media.audioSessionId.collectAsStateWithLifecycle()
        val eqPreset by kunjoBridge.media.equalizerPreset.collectAsStateWithLifecycle()
        val playbackSpeed by kunjoBridge.media.playbackSpeed.collectAsStateWithLifecycle()
        val boostMultiplier by kunjoBridge.media.audioBoostMultiplier.collectAsStateWithLifecycle()
        val sleepTimerRemainingMs by kunjoBridge.media.sleepTimerRemainingMs.collectAsStateWithLifecycle()

        val snackbarHostState = remember { SnackbarHostState() }
        CollectSnackbarMessages(viewModel.messages, snackbarHostState)
        CollectShareHost(viewModel.shareSession)
        val fileSharer = LocalFileSharer.current

        var activeTab by remember { mutableStateOf(MusicStudioTab.SONGS) }
        var searchQuery by remember { mutableStateOf("") }
        var showNowPlaying by remember { mutableStateOf(initialFileId != null || currentAudio != null) }
        var showQueueSheet by remember { mutableStateOf(false) }
        var showEqualizerSheet by remember { mutableStateOf(false) }
        var showSleepTimerDialog by remember { mutableStateOf(false) }
        var showLyricsView by remember { mutableStateOf(false) }

        val currentTrack = remember(allTracks, currentAudio?.fileId) {
            allTracks.firstOrNull { it.id == currentAudio?.fileId }
        }
        val isFavorite = currentTrack?.isFavorite == true

        var handledInitialFileId by remember(initialFileId) { mutableStateOf(false) }
        LaunchedEffect(initialFileId, allTracks) {
            if (!handledInitialFileId && initialFileId != null) {
                val target = allTracks.firstOrNull { it.id == initialFileId }
                    ?: viewModel.getTrackById(initialFileId)
                if (target != null) {
                    handledInitialFileId = true
                    if (currentAudio?.fileId != target.id) {
                        val queueSource = if (allTracks.any { it.id == target.id }) {
                            allTracks
                        } else {
                            listOf(target)
                        }
                        val queueItems = queueSource.map {
                            AudioTrackItem(
                                fileId = it.id,
                                title = it.name,
                                sizeBytes = it.sizeBytes,
                                mimeType = it.mimeType
                            )
                        }
                        val targetIndex = queueSource.indexOfFirst { it.id == target.id }.coerceAtLeast(0)
                        kunjoBridge.media.playQueue(queueItems, targetIndex)
                    }
                    showNowPlaying = true
                }
            }
        }

        val filteredTracks = remember(allTracks, activeTab, searchQuery) {
            val byTab = when (activeTab) {
                MusicStudioTab.SONGS -> allTracks.filterNot {
                    it.name.matches(CALL_RECORD_REGEX) || it.name.matches(VOICE_NOTE_REGEX)
                }
                MusicStudioTab.CALL_RECORDS -> allTracks.filter { it.name.matches(CALL_RECORD_REGEX) }
                MusicStudioTab.VOICE_NOTES -> allTracks.filter { it.name.matches(VOICE_NOTE_REGEX) }
                MusicStudioTab.PLAYLISTS -> allTracks.filter { it.isFavorite }
            }
            if (searchQuery.isBlank()) byTab
            else byTab.filter { it.name.contains(searchQuery, ignoreCase = true) }
        }

        val resolvedQueue = remember(activeQueue, allTracks) {
            if (activeQueue.isNotEmpty()) activeQueue
            else allTracks.map {
                AudioTrackItem(
                    fileId = it.id,
                    title = it.name,
                    sizeBytes = it.sizeBytes,
                    mimeType = it.mimeType
                )
            }
        }

        val canShareCurrent = remember(currentAudio, currentTrack) {
            currentTrack != null || resolveShareableLocalPath(currentAudio) != null
        }

        Scaffold(
            containerColor = palette.backgroundColor,
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.backgroundColor)
                    .padding(bottom = innerPadding.calculateBottomPadding())
            ) {
                if (showNowPlaying && currentAudio != null) {
                    NowPlayingMasteringStage(
                        state = currentAudio!!,
                        track = currentTrack,
                        isShuffle = isShuffle,
                        repeatMode = repeatMode,
                        playbackSpeed = playbackSpeed,
                        sleepTimerRemainingMs = sleepTimerRemainingMs,
                        isFavorite = isFavorite,
                        canFavorite = currentTrack != null,
                        canShare = canShareCurrent,
                        showLyricsView = showLyricsView,
                        onToggleFavorite = {
                            currentTrack?.id?.let { id ->
                                viewModel.toggleFavorite(id, !isFavorite)
                            }
                        },
                        onShare = {
                            val track = currentTrack
                            if (track != null) {
                                viewModel.shareTrack(track)
                            } else {
                                resolveShareableLocalPath(currentAudio)?.let { localPath ->
                                    fileSharer.share(
                                        paths = listOf(localPath),
                                        mimeType = "audio/*",
                                        chooserTitle = bi("Share audio", "অডিও শেয়ার করুন")
                                    )
                                }
                            }
                        },
                        onToggleLyrics = { showLyricsView = !showLyricsView },
                        onTogglePlay = {
                            if (currentAudio?.isPlaying == true) kunjoBridge.media.pauseAudio()
                            else kunjoBridge.media.resumeAudio()
                        },
                        onSeek = { kunjoBridge.media.seekAudio(it) },
                        onSkipNext = { kunjoBridge.media.skipNext() },
                        onSkipPrevious = { kunjoBridge.media.skipPrevious() },
                        onToggleShuffle = { kunjoBridge.media.toggleShuffle() },
                        onCycleRepeat = { kunjoBridge.media.cycleRepeatMode() },
                        onCycleSpeed = {
                            val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                            val idx = speeds.indexOfFirst { abs(it - playbackSpeed) < 0.01f }
                            val next = speeds.getOrElse(idx + 1) { speeds.first() }
                            kunjoBridge.media.setPlaybackSpeed(next)
                        },
                        onOpenQueue = { showQueueSheet = true },
                        onOpenEqualizer = { showEqualizerSheet = true },
                        onOpenSleepTimer = { showSleepTimerDialog = true },
                        onMinimize = { showNowPlaying = false }
                    )
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(palette.surfaceColor)
                                .border(CraftSizes.Hairline, palette.surfaceBorder)
                                .statusBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    StudioIconButton(
                                        onClick = onBack,
                                        contentDescription = bi("Back", "পেছনে যান")
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        StudioIconButton(
                                            onClick = { showSleepTimerDialog = true },
                                            contentDescription = bi("Sleep timer", "স্লিপ টাইমার"),
                                            highlighted = sleepTimerRemainingMs > 0L
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Bedtime,
                                                contentDescription = null,
                                                tint = if (sleepTimerRemainingMs > 0L) {
                                                    palette.accentPrimary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                        StudioIconButton(
                                            onClick = { showEqualizerSheet = true },
                                            contentDescription = bi("Equalizer and boost", "ইকুয়ালাইজার ও বুস্ট"),
                                            highlighted = eqPreset > 0 || boostMultiplier > 1.01f
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Equalizer,
                                                contentDescription = null,
                                                tint = if (eqPreset > 0 || boostMultiplier > 1.01f) {
                                                    palette.accentPrimary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                                        Text(
                                            text = bi("Audio studio", "অডিও স্টুডিও"),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.accentPrimary
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = currentAudio?.title?.ifBlank { null }?.replace(STRIP_AUDIO_EXT_REGEX, "")
                                                ?: (filteredTracks.firstOrNull()?.name?.replace(STRIP_AUDIO_EXT_REGEX, "")
                                                    ?: bi("Audio library", "অডিও লাইব্রেরি")),
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = bi("${filteredTracks.size} audio tracks", "${filteredTracks.size} টি অডিও ট্র্যাক"),
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    Box(
                                        modifier = Modifier
                                            .size(52.dp)
                                            .clip(CircleShape)
                                            .background(palette.accentPrimary)
                                            .clickable(
                                                role = Role.Button,
                                                enabled = filteredTracks.isNotEmpty()
                                            ) {
                                                val queueItems = filteredTracks.map {
                                                    AudioTrackItem(
                                                        fileId = it.id,
                                                        title = it.name,
                                                        sizeBytes = it.sizeBytes,
                                                        mimeType = it.mimeType
                                                    )
                                                }
                                                kunjoBridge.media.playQueue(queueItems, 0)
                                                showNowPlaying = true
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = bi("Play all", "সব চালান"),
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(28.dp)
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StudioFilterChip(
                                label = bi("Songs", "সব গান"),
                                isSelected = activeTab == MusicStudioTab.SONGS,
                                onClick = { activeTab = MusicStudioTab.SONGS }
                            )
                            StudioFilterChip(
                                label = bi("Recordings", "কল রেকর্ড"),
                                isSelected = activeTab == MusicStudioTab.CALL_RECORDS,
                                onClick = { activeTab = MusicStudioTab.CALL_RECORDS }
                            )
                            StudioFilterChip(
                                label = bi("Voice notes", "ভয়েস নোট"),
                                isSelected = activeTab == MusicStudioTab.VOICE_NOTES,
                                onClick = { activeTab = MusicStudioTab.VOICE_NOTES }
                            )
                            StudioFilterChip(
                                label = bi("Favorites", "পছন্দের প্লেলিস্ট"),
                                isSelected = activeTab == MusicStudioTab.PLAYLISTS,
                                onClick = { activeTab = MusicStudioTab.PLAYLISTS }
                            )
                        }

                        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            LiquidGlassSearchBar(
                                query = searchQuery,
                                onQueryChange = { searchQuery = it },
                                placeholder = bi("Search tracks", "অডিও ট্র্যাক খুঁজুন")
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = when (activeTab) {
                                    MusicStudioTab.PLAYLISTS -> bi("Favorite tracks", "পছন্দের ট্র্যাকসমূহ")
                                    MusicStudioTab.CALL_RECORDS -> bi("Call recordings", "কল রেকর্ডসমূহ")
                                    MusicStudioTab.VOICE_NOTES -> bi("Voice notes", "ভয়েস নোটসমূহ")
                                    MusicStudioTab.SONGS -> bi("Tracks", "ট্র্যাকসমূহ")
                                },
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = bi("${filteredTracks.size} tracks", "${filteredTracks.size} টি ট্র্যাক"),
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (filteredTracks.isEmpty()) {
                            EmptyState(
                                icon = if (activeTab == MusicStudioTab.PLAYLISTS) Icons.Filled.FavoriteBorder else Icons.Filled.Audiotrack,
                                title = if (activeTab == MusicStudioTab.PLAYLISTS) {
                                    bi("No favorite tracks", "কোনো পছন্দের গান নেই")
                                } else {
                                    bi("No audio files", "কোনো অডিও ফাইল নেই")
                                },
                                description = if (activeTab == MusicStudioTab.PLAYLISTS) {
                                    bi("Tap the heart icon in Now Playing to add tracks here", "প্লেয়ারে লাভ (♥) আইকনে ট্যাপ করলে গান এখানে যুক্ত হবে")
                                } else {
                                    bi("No audio tracks found in this category", "এই বিভাগে কোনো অডিও পাওয়া যায়নি")
                                }
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 8.dp,
                                    bottom = if (currentAudio != null) 96.dp else 24.dp
                                ),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                itemsIndexed(filteredTracks, key = { _, t -> t.id }) { index, track ->
                                    val isCurrent = currentAudio?.fileId == track.id
                                    TrackRowItem(
                                        track = track,
                                        isCurrent = isCurrent,
                                        isPlaying = isCurrent && (currentAudio?.isPlaying == true),
                                        onClick = {
                                            val queueItems = filteredTracks.map {
                                                AudioTrackItem(
                                                    fileId = it.id,
                                                    title = it.name,
                                                    sizeBytes = it.sizeBytes,
                                                    mimeType = it.mimeType
                                                )
                                            }
                                            kunjoBridge.media.playQueue(queueItems, index)
                                            showNowPlaying = true
                                        }
                                    )
                                }
                            }
                        }
                    }

                    if (currentAudio != null) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(bottom = 12.dp)
                        ) {
                            DockedMiniPlayerCard(
                                state = currentAudio!!,
                                onExpand = { showNowPlaying = true },
                                onTogglePlay = {
                                    if (currentAudio?.isPlaying == true) kunjoBridge.media.pauseAudio()
                                    else kunjoBridge.media.resumeAudio()
                                },
                                onNext = { kunjoBridge.media.skipNext() }
                            )
                        }
                    }
                }

                if (showQueueSheet) {
                    ModalBottomSheet(
                        onDismissRequest = { showQueueSheet = false },
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                        containerColor = palette.surfaceColor
                    ) {
                        QueueSheetContent(
                            queueItems = resolvedQueue,
                            currentFileId = currentAudio?.fileId,
                            isPlaying = currentAudio?.isPlaying == true,
                            onSelectIndex = { idx ->
                                kunjoBridge.media.playQueue(resolvedQueue, idx)
                                showQueueSheet = false
                            }
                        )
                    }
                }

                if (showEqualizerSheet) {
                    ModalBottomSheet(
                        onDismissRequest = { showEqualizerSheet = false },
                        containerColor = palette.surfaceColor
                    ) {
                        EqualizerSheetContent(
                            audioSessionId = audioSessionId,
                            selectedPresetIndex = eqPreset,
                            onPresetSelect = { kunjoBridge.media.applyEqualizerPreset(it) },
                            boostMultiplier = boostMultiplier,
                            onBoostChange = { kunjoBridge.media.setAudioBoost(it) },
                            onClose = { showEqualizerSheet = false }
                        )
                    }
                }

                if (showSleepTimerDialog) {
                    SleepTimerDialog(
                        activeRemainingMs = sleepTimerRemainingMs,
                        onSelect = { minutes ->
                            kunjoBridge.media.setSleepTimer(minutes)
                            showSleepTimerDialog = false
                        },
                        onDismiss = { showSleepTimerDialog = false }
                    )
                }
            }
        }
    }
}

@Composable
private fun NowPlayingMasteringStage(
    state: AudioPlaybackState,
    track: DriveFile?,
    isShuffle: Boolean,
    repeatMode: Int,
    playbackSpeed: Float,
    sleepTimerRemainingMs: Long,
    isFavorite: Boolean,
    canFavorite: Boolean,
    canShare: Boolean,
    showLyricsView: Boolean,
    onToggleFavorite: () -> Unit,
    onShare: () -> Unit,
    onToggleLyrics: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onCycleSpeed: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenEqualizer: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onMinimize: () -> Unit
) {
    val palette = IplusTheme.palette
    val primaryTextColor = MaterialTheme.colorScheme.onBackground
    val secondaryTextColor = MaterialTheme.colorScheme.onSurfaceVariant

    var isScrubbing by remember(state.fileId) { mutableStateOf(false) }
    var scrubPos by remember(state.fileId) { mutableFloatStateOf(0f) }
    var pendingSeekMs by remember(state.fileId) { mutableStateOf<Long?>(null) }

    LaunchedEffect(state.currentPositionMs, pendingSeekMs) {
        val target = pendingSeekMs ?: return@LaunchedEffect
        if (abs(state.currentPositionMs - target) <= SEEK_SETTLE_TOLERANCE_MS) {
            pendingSeekMs = null
        } else {
            delay(SEEK_SETTLE_TIMEOUT_MS)
            pendingSeekMs = null
        }
    }

    val hasValidDuration = state.durationMs > 0L
    val duration = state.durationMs.coerceAtLeast(1L)
    val displayPos = when {
        isScrubbing -> scrubPos.toLong()
        pendingSeekMs != null -> pendingSeekMs!!
        else -> state.currentPositionMs
    }.coerceIn(0L, duration)
    val progressFraction = if (hasValidDuration) {
        (displayPos.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val codecExt = remember(state.title, track?.name) {
        (track?.name ?: state.title).substringAfterLast('.', "AUDIO").uppercase(Locale.ROOT)
    }
    val isLocalSource = track?.hasLocalCopy == true || state.streamUri?.startsWith("file:") == true

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val wideMasteringDesk = maxWidth >= 720.dp && maxWidth > maxHeight
        val artworkSize: Dp = if (wideMasteringDesk) {
            minOf(maxHeight - 140.dp, maxWidth * 0.36f).coerceIn(180.dp, 320.dp)
        } else {
            minOf(maxWidth - 48.dp, maxHeight * 0.36f).coerceIn(160.dp, 288.dp)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Console Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 960.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                StudioIconButton(
                    onClick = onMinimize,
                    contentDescription = bi("Minimize player", "প্লেয়ার ছোট করুন")
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = null,
                        tint = primaryTextColor,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Text(
                    text = bi("Now playing", "এখন বাজছে"),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryTextColor
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (canShare) {
                        StudioIconButton(
                            onClick = onShare,
                            contentDescription = bi("Share track", "ট্র্যাক শেয়ার করুন")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Share,
                                contentDescription = null,
                                tint = primaryTextColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    StudioIconButton(
                        onClick = onOpenEqualizer,
                        contentDescription = bi("Equalizer and boost", "ইকুয়ালাইজার ও বুস্ট")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Equalizer,
                            contentDescription = null,
                            tint = primaryTextColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            if (wideMasteringDesk) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 960.dp),
                    horizontalArrangement = Arrangement.spacedBy(32.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        ArtworkOrInfoStage(
                            state = state,
                            codecExt = codecExt,
                            isLocalSource = isLocalSource,
                            showLyricsView = showLyricsView,
                            isFavorite = isFavorite,
                            canFavorite = canFavorite,
                            artworkSize = artworkSize,
                            onToggleFavorite = onToggleFavorite
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1.1f),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        TrackMetadataBlock(
                            state = state,
                            codecExt = codecExt,
                            isLocalSource = isLocalSource,
                            primaryTextColor = primaryTextColor,
                            secondaryTextColor = secondaryTextColor
                        )
                        MasteringControlsBlock(
                            state = state,
                            hasValidDuration = hasValidDuration,
                            duration = duration,
                            displayPos = displayPos,
                            progressFraction = progressFraction,
                            isShuffle = isShuffle,
                            repeatMode = repeatMode,
                            playbackSpeed = playbackSpeed,
                            sleepTimerRemainingMs = sleepTimerRemainingMs,
                            showLyricsView = showLyricsView,
                            primaryTextColor = primaryTextColor,
                            secondaryTextColor = secondaryTextColor,
                            onScrubStart = { frac ->
                                isScrubbing = true
                                scrubPos = frac * duration.toFloat()
                            },
                            onScrubFinish = {
                                val target = scrubPos.toLong()
                                pendingSeekMs = target
                                isScrubbing = false
                                onSeek(target)
                            },
                            onTogglePlay = onTogglePlay,
                            onSkipNext = onSkipNext,
                            onSkipPrevious = onSkipPrevious,
                            onToggleShuffle = onToggleShuffle,
                            onCycleRepeat = onCycleRepeat,
                            onCycleSpeed = onCycleSpeed,
                            onOpenQueue = onOpenQueue,
                            onOpenEqualizer = onOpenEqualizer,
                            onToggleLyrics = onToggleLyrics,
                            onOpenSleepTimer = onOpenSleepTimer
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 520.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    ArtworkOrInfoStage(
                        state = state,
                        codecExt = codecExt,
                        isLocalSource = isLocalSource,
                        showLyricsView = showLyricsView,
                        isFavorite = isFavorite,
                        canFavorite = canFavorite,
                        artworkSize = artworkSize,
                        onToggleFavorite = onToggleFavorite
                    )

                    TrackMetadataBlock(
                        state = state,
                        codecExt = codecExt,
                        isLocalSource = isLocalSource,
                        primaryTextColor = primaryTextColor,
                        secondaryTextColor = secondaryTextColor
                    )

                    MasteringControlsBlock(
                        state = state,
                        hasValidDuration = hasValidDuration,
                        duration = duration,
                        displayPos = displayPos,
                        progressFraction = progressFraction,
                        isShuffle = isShuffle,
                        repeatMode = repeatMode,
                        playbackSpeed = playbackSpeed,
                        sleepTimerRemainingMs = sleepTimerRemainingMs,
                        showLyricsView = showLyricsView,
                        primaryTextColor = primaryTextColor,
                        secondaryTextColor = secondaryTextColor,
                        onScrubStart = { frac ->
                            isScrubbing = true
                            scrubPos = frac * duration.toFloat()
                        },
                        onScrubFinish = {
                            val target = scrubPos.toLong()
                            pendingSeekMs = target
                            isScrubbing = false
                            onSeek(target)
                        },
                        onTogglePlay = onTogglePlay,
                        onSkipNext = onSkipNext,
                        onSkipPrevious = onSkipPrevious,
                        onToggleShuffle = onToggleShuffle,
                        onCycleRepeat = onCycleRepeat,
                        onCycleSpeed = onCycleSpeed,
                        onOpenQueue = onOpenQueue,
                        onOpenEqualizer = onOpenEqualizer,
                        onToggleLyrics = onToggleLyrics,
                        onOpenSleepTimer = onOpenSleepTimer
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtworkOrInfoStage(
    state: AudioPlaybackState,
    codecExt: String,
    isLocalSource: Boolean,
    showLyricsView: Boolean,
    isFavorite: Boolean,
    canFavorite: Boolean,
    artworkSize: Dp,
    onToggleFavorite: () -> Unit
) {
    val palette = IplusTheme.palette
    val secondaryTextColor = MaterialTheme.colorScheme.onSurfaceVariant
    val stageShape = RoundedCornerShape(20.dp)

    if (showLyricsView) {
        Box(
            modifier = Modifier
                .size(artworkSize)
                .clip(stageShape)
                .background(palette.surfaceColor)
                .border(CraftSizes.Hairline, palette.surfaceBorder, stageShape)
                .padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = bi("Track details", "ট্র্যাকের তথ্য"),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.accentPrimary
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = state.title.replace(STRIP_AUDIO_EXT_REGEX, ""),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!state.artist.isNullOrBlank() || !state.album.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = listOfNotNull(
                            state.artist?.takeIf { it.isNotBlank() },
                            state.album?.takeIf { it.isNotBlank() }
                        ).joinToString(" • "),
                        fontSize = 13.sp,
                        color = secondaryTextColor,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = buildTrackMetaLine(state.sizeBytes, codecExt, isLocalSource),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = palette.accentSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = bi(
                        "No embedded lyrics found for this audio file",
                        "এই অডিও ফাইলে কোনো এমবেডেড লিরিক্স পাওয়া যায়নি"
                    ),
                    fontSize = 12.sp,
                    color = secondaryTextColor,
                    textAlign = TextAlign.Center
                )
            }
        }
    } else {
        var artState by remember(state.fileId, state.artworkBytes) {
            mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
        }
        val showEmbeddedArtwork = state.artworkBytes != null && artState !is AsyncImagePainter.State.Error

        Box(
            modifier = Modifier
                .size(artworkSize)
                .clip(stageShape)
                .background(palette.surfaceColor)
                .border(CraftSizes.Hairline, palette.surfaceBorder, stageShape),
            contentAlignment = Alignment.Center
        ) {
            if (showEmbeddedArtwork) {
                AsyncImage(
                    model = state.artworkBytes,
                    contentDescription = state.title,
                    contentScale = ContentScale.Crop,
                    onState = { artState = it },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.Album,
                    contentDescription = null,
                    tint = palette.accentPrimary.copy(alpha = 0.85f),
                    modifier = Modifier.size(artworkSize * 0.36f)
                )
            }

            if (canFavorite) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.backgroundColor.copy(alpha = 0.78f))
                        .border(CraftSizes.Hairline, palette.surfaceBorder, RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button, onClick = onToggleFavorite),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        contentDescription = bi("Favorite", "পছন্দ"),
                        tint = if (isFavorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.backgroundColor.copy(alpha = 0.78f))
                    .border(CraftSizes.Hairline, palette.surfaceBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = codecExt,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = palette.accentPrimary
                )
            }
        }
    }
}

@Composable
private fun TrackMetadataBlock(
    state: AudioPlaybackState,
    codecExt: String,
    isLocalSource: Boolean,
    primaryTextColor: Color,
    secondaryTextColor: Color
) {
    val palette = IplusTheme.palette
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = state.title.replace(STRIP_AUDIO_EXT_REGEX, ""),
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = primaryTextColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        val artistAlbum = listOfNotNull(
            state.artist?.takeIf { it.isNotBlank() },
            state.album?.takeIf { it.isNotBlank() }
        ).joinToString(" • ")
        if (artistAlbum.isNotEmpty()) {
            Text(
                text = artistAlbum,
                fontSize = 14.sp,
                color = primaryTextColor.copy(alpha = 0.82f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = buildTrackMetaLine(state.sizeBytes, codecExt, isLocalSource),
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            color = secondaryTextColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!state.errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f))
                    .border(CraftSizes.Hairline, MaterialTheme.colorScheme.error.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = state.errorMessage!!,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun MasteringControlsBlock(
    state: AudioPlaybackState,
    hasValidDuration: Boolean,
    duration: Long,
    displayPos: Long,
    progressFraction: Float,
    isShuffle: Boolean,
    repeatMode: Int,
    playbackSpeed: Float,
    sleepTimerRemainingMs: Long,
    showLyricsView: Boolean,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    onScrubStart: (Float) -> Unit,
    onScrubFinish: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onCycleSpeed: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenEqualizer: () -> Unit,
    onToggleLyrics: () -> Unit,
    onOpenSleepTimer: () -> Unit
) {
    val palette = IplusTheme.palette

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = progressFraction,
            enabled = hasValidDuration,
            onValueChange = onScrubStart,
            onValueChangeFinished = onScrubFinish,
            colors = SliderDefaults.colors(
                thumbColor = primaryTextColor,
                activeTrackColor = palette.accentPrimary,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f),
                disabledActiveTrackColor = Color.White.copy(alpha = 0.14f),
                disabledInactiveTrackColor = Color.White.copy(alpha = 0.08f)
            ),
            thumb = {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(if (hasValidDuration) primaryTextColor else secondaryTextColor)
                        .border(2.dp, palette.accentPrimary, CircleShape)
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatAudioTime(displayPos),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = primaryTextColor
            )
            Text(
                text = if (hasValidDuration) "-${formatAudioTime((duration - displayPos).coerceAtLeast(0L))}" else "--:--",
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = secondaryTextColor
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onToggleShuffle,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Shuffle,
                contentDescription = bi("Shuffle", "শাফল"),
                tint = if (isShuffle) palette.accentPrimary else secondaryTextColor,
                modifier = Modifier.size(22.dp)
            )
        }

        StudioIconButton(
            onClick = onSkipPrevious,
            contentDescription = bi("Previous track", "আগের গান"),
            size = 48.dp
        ) {
            Icon(
                imageVector = Icons.Filled.SkipPrevious,
                contentDescription = null,
                tint = primaryTextColor,
                modifier = Modifier.size(26.dp)
            )
        }

        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(palette.accentPrimary)
                .clickable(role = Role.Button, onClick = onTogglePlay),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (state.isPlaying) bi("Pause", "বিরতি") else bi("Play", "চালান"),
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(34.dp)
            )
        }

        StudioIconButton(
            onClick = onSkipNext,
            contentDescription = bi("Next track", "পরের গান"),
            size = 48.dp
        ) {
            Icon(
                imageVector = Icons.Filled.SkipNext,
                contentDescription = null,
                tint = primaryTextColor,
                modifier = Modifier.size(26.dp)
            )
        }

        IconButton(
            onClick = onCycleRepeat,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = if (repeatMode == 2) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                contentDescription = bi("Repeat mode", "রিপিট মোড"),
                tint = if (repeatMode > 0) palette.accentPrimary else secondaryTextColor,
                modifier = Modifier.size(22.dp)
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surfaceColor)
            .border(CraftSizes.Hairline, palette.surfaceBorder, RoundedCornerShape(16.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CapsulePillItem(
                icon = Icons.Filled.QueueMusic,
                label = bi("Queue", "কিউ"),
                onClick = onOpenQueue
            )
            CapsulePillItem(
                icon = Icons.Filled.Speed,
                label = formatSpeedLabel(playbackSpeed),
                mono = true,
                onClick = onCycleSpeed
            )
            CapsulePillItem(
                icon = Icons.Filled.GraphicEq,
                label = "DSP",
                onClick = onOpenEqualizer
            )
            CapsulePillItem(
                icon = Icons.Filled.Subtitles,
                label = bi("Info", "তথ্য"),
                isActive = showLyricsView,
                onClick = onToggleLyrics
            )
            CapsulePillItem(
                icon = Icons.Filled.Bedtime,
                label = if (sleepTimerRemainingMs > 0L) formatAudioTime(sleepTimerRemainingMs) else bi("Timer", "টাইমার"),
                isActive = sleepTimerRemainingMs > 0L,
                mono = sleepTimerRemainingMs > 0L,
                onClick = onOpenSleepTimer
            )
        }
    }
}

@Composable
private fun StudioIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    highlighted: Boolean = false,
    size: Dp = 48.dp,
    content: @Composable () -> Unit
) {
    val palette = IplusTheme.palette
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(
                if (highlighted) palette.accentPrimary.copy(alpha = 0.14f)
                else palette.surfaceColor
            )
            .border(
                CraftSizes.Hairline,
                if (highlighted) palette.accentPrimary.copy(alpha = 0.45f) else palette.surfaceBorder,
                CircleShape
            )
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun CapsulePillItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    isActive: Boolean = false,
    mono: Boolean = false,
    onClick: () -> Unit
) {
    val palette = IplusTheme.palette
    val defaultColor = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (isActive) palette.accentPrimary else defaultColor,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            fontSize = 12.sp,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
            color = if (isActive) palette.accentPrimary else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun DockedMiniPlayerCard(
    state: AudioPlaybackState,
    onExpand: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit
) {
    val palette = IplusTheme.palette
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(CraftShapes.Card)
            .background(palette.surfaceColor)
            .border(CraftSizes.Hairline, palette.surfaceBorder, CraftShapes.Card)
            .clickable(role = Role.Button, onClick = onExpand)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.cardBackground)
                    .border(CraftSizes.Hairline, palette.surfaceBorder, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.MusicNote,
                    contentDescription = null,
                    tint = palette.accentPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.title.replace(STRIP_AUDIO_EXT_REGEX, ""),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = state.artist?.takeIf { it.isNotBlank() }
                        ?: if (state.isPlaying) bi("Now playing", "এখন বাজছে") else bi("Paused", "স্থগিত"),
                    fontSize = 12.sp,
                    color = palette.accentPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onTogglePlay,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (state.isPlaying) bi("Pause", "বিরতি") else bi("Play", "চালান"),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(24.dp)
                )
            }
            IconButton(
                onClick = onNext,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.SkipNext,
                    contentDescription = bi("Next", "পরের গান"),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
private fun TrackRowItem(
    track: DriveFile,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    TrackItemRow(
        title = track.name,
        subtitle = "${Formatters.bytes(track.sizeBytes)} • ${track.name.substringAfterLast('.', "AUDIO").uppercase(Locale.ROOT)}",
        isCurrent = isCurrent,
        isPlaying = isPlaying,
        onClick = onClick
    )
}

@Composable
private fun TrackItemRow(
    title: String,
    subtitle: String,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    val palette = IplusTheme.palette
    val rowShape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(rowShape)
            .background(if (isCurrent) palette.accentPrimary.copy(alpha = 0.12f) else palette.surfaceColor)
            .border(
                width = CraftSizes.Hairline,
                color = if (isCurrent) palette.accentPrimary.copy(alpha = 0.45f) else palette.surfaceBorder,
                shape = rowShape
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (isCurrent) palette.accentPrimary.copy(alpha = 0.20f) else palette.backgroundColor)
                .border(
                    width = CraftSizes.Hairline,
                    color = if (isCurrent) palette.accentPrimary.copy(alpha = 0.45f) else palette.surfaceBorder,
                    shape = RoundedCornerShape(10.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Filled.GraphicEq else Icons.Filled.MusicNote,
                contentDescription = null,
                tint = if (isCurrent) palette.accentPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title.replace(STRIP_AUDIO_EXT_REGEX, ""),
                fontSize = 14.sp,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isCurrent) palette.accentPrimary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (isCurrent) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(palette.accentPrimary.copy(alpha = 0.18f))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (isPlaying) bi("Playing", "চলছে") else bi("Active", "সক্রিয়"),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.accentPrimary
                )
            }
        }
    }
}

@Composable
private fun StudioFilterChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val palette = IplusTheme.palette
    val chipShape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(chipShape)
            .background(if (isSelected) palette.accentPrimary else palette.surfaceColor)
            .border(
                width = CraftSizes.Hairline,
                color = if (isSelected) palette.accentPrimary else palette.surfaceBorder,
                shape = chipShape
            )
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun QueueSheetContent(
    queueItems: List<AudioTrackItem>,
    currentFileId: String?,
    isPlaying: Boolean,
    onSelectIndex: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Text(
            text = bi("Playing next (Queue)", "পরবর্তী গানসমূহ (কিউ)"),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(12.dp))
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(queueItems, key = { idx, item -> "${idx}_${item.fileId}" }) { idx, item ->
                val isCur = item.fileId == currentFileId
                val ext = item.title.substringAfterLast('.', "AUDIO").uppercase(Locale.ROOT)
                val meta = buildString {
                    if (!item.artist.isNullOrBlank()) {
                        append(item.artist)
                        append(" • ")
                    }
                    if (item.sizeBytes > 0L) {
                        append(Formatters.bytes(item.sizeBytes))
                        append(" • ")
                    }
                    append(ext)
                }
                TrackItemRow(
                    title = item.title,
                    subtitle = meta,
                    isCurrent = isCur,
                    isPlaying = isCur && isPlaying,
                    onClick = { onSelectIndex(idx) }
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun EqualizerSheetContent(
    audioSessionId: Int,
    selectedPresetIndex: Int,
    onPresetSelect: (Int) -> Unit,
    boostMultiplier: Float,
    onBoostChange: (Float) -> Unit,
    onClose: () -> Unit
) {
    val palette = IplusTheme.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = bi("Audio DSP and boost", "অডিও DSP ও ভলিউম বুস্ট"),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (audioSessionId > 0) {
                    Text(
                        text = "Session #$audioSessionId",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = palette.accentPrimary
                    )
                }
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = bi("Close", "বন্ধ করুন"),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        if (audioSessionId > 0) {
            Text(
                text = bi("Equalizer presets", "ইকুয়ালাইজার প্রিসেট"),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val presets = listOf(
                    bi("Flat", "ফ্ল্যাট"),
                    bi("Bass boost", "বেস বুস্ট"),
                    bi("Vocal", "ভোকাল"),
                    bi("Rock", "রক"),
                    bi("Pop", "পপ")
                )
                presets.forEachIndexed { idx, name ->
                    val selected = selectedPresetIndex == idx
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (selected) palette.accentPrimary.copy(alpha = 0.22f)
                                else palette.backgroundColor
                            )
                            .border(
                                width = CraftSizes.Hairline,
                                color = if (selected) palette.accentPrimary else palette.surfaceBorder,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable(role = Role.RadioButton) { onPresetSelect(idx) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = name,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) palette.accentPrimary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        } else {
            Text(
                text = bi(
                    "Hardware equalizer presets activate when an Android audio session is active",
                    "অ্যান্ড্রয়েড অডিও সেশন চালু হলে হার্ডওয়্যার ইকুয়ালাইজার প্রিসেট সক্রিয় হয়"
                ),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Text(
            text = bi(
                "Volume Boost (100–200%): ${(boostMultiplier * 100).toInt()}%",
                "ভলিউম বুস্ট (১০০–২০০%): ${(boostMultiplier * 100).toInt()}%"
            ),
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface
        )
        Slider(
            value = boostMultiplier,
            onValueChange = onBoostChange,
            valueRange = 1.0f..2.0f,
            colors = SliderDefaults.colors(
                thumbColor = palette.accentPrimary,
                activeTrackColor = palette.accentPrimary,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f)
            ),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SleepTimerDialog(
    activeRemainingMs: Long,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(0, 15, 30, 45, 60)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(bi("Sleep timer", "স্লিপ টাইমার"), fontWeight = FontWeight.SemiBold)
                if (activeRemainingMs > 0L) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = bi(
                            "Remaining: ${formatAudioTime(activeRemainingMs)}",
                            "বাকি আছে: ${formatAudioTime(activeRemainingMs)}"
                        ),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { mins ->
                    val label = when (mins) {
                        0 -> bi("Off", "বন্ধ")
                        else -> bi("$mins minutes", "$mins মিনিট")
                    }
                    val isSelected = mins == 0 && activeRemainingMs <= 0L
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .clickable(role = Role.Button) { onSelect(mins) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = label,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(bi("Cancel", "বাতিল"))
            }
        }
    )
}

private fun resolveShareableLocalPath(state: AudioPlaybackState?): String? {
    val uri = state?.streamUri ?: return null
    if (!uri.startsWith("file:")) return null
    return runCatching {
        File(URI(uri)).takeIf { it.isFile && it.exists() }?.absolutePath
    }.getOrNull()
}

private fun buildTrackMetaLine(sizeBytes: Long, codecExt: String, isLocalSource: Boolean): String {
    val sizePart = if (sizeBytes > 0L) Formatters.bytes(sizeBytes) else "—"
    val sourcePart = if (isLocalSource) bi("On device", "ডিভাইসে আছে") else bi("Cloud stream", "ক্লাউড স্ট্রিম")
    return "$sizePart • $codecExt • $sourcePart"
}

fun formatSpeedLabel(speed: Float): String {
    val formatted = String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.')
    return "${formatted}x"
}

fun formatAudioTime(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}

private const val SEEK_SETTLE_TOLERANCE_MS = 1_500L
private const val SEEK_SETTLE_TIMEOUT_MS = 1_500L
