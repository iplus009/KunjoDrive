package com.novo.drive.presentation.music

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import com.novo.drive.core.bridge.KunjoBridge
import com.novo.drive.core.common.bi
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.theme.IplusTheme

/**
 * Floating Mini Player hosted in MainScaffold above the bottom navigation bar.
 * Displays real embedded album art when available and meets 48.dp touch targets.
 */
@Composable
fun IplusMiniPlayer(
    bridge: KunjoBridge,
    onOpenStudio: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentAudio by bridge.media.currentAudio.collectAsStateWithLifecycle()
    val isVisible by bridge.media.isMiniPlayerVisible.collectAsStateWithLifecycle()

    val showPlayer = isVisible && currentAudio != null

    AnimatedVisibility(
        visible = showPlayer,
        enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it / 2 }) + fadeOut(),
        modifier = modifier
    ) {
        currentAudio?.let { audio ->
            val palette = IplusTheme.palette
            val shape = CraftShapes.Card

            val rotation = if (audio.isPlaying) {
                val infinite = rememberInfiniteTransition(label = "miniVinylSpin")
                val angle by infinite.animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 4000, easing = LinearEasing)
                    ),
                    label = "miniVinylRotation"
                )
                angle
            } else {
                0f
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(shape)
                    .background(palette.surfaceColor.copy(alpha = 0.96f))
                    .border(CraftSizes.Hairline, palette.surfaceBorder, shape)
                    .clickable(
                        role = Role.Button,
                        onClick = onOpenStudio
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    var artState by remember(audio.fileId, audio.artworkBytes) {
                        mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty)
                    }
                    val hasArtwork = audio.artworkBytes != null && artState !is AsyncImagePainter.State.Error

                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(if (hasArtwork) CraftShapes.CardCompact else CircleShape)
                            .background(palette.cardBackground)
                            .border(
                                CraftSizes.Hairline,
                                palette.cardBorder,
                                if (hasArtwork) CraftShapes.CardCompact else CircleShape
                            )
                            .then(if (!hasArtwork && audio.isPlaying) Modifier.rotate(rotation) else Modifier),
                        contentAlignment = Alignment.Center
                    ) {
                        if (hasArtwork) {
                            AsyncImage(
                                model = audio.artworkBytes,
                                contentDescription = audio.title,
                                contentScale = ContentScale.Crop,
                                onState = { artState = it },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                drawCircle(color = palette.cardBorder, radius = size.minDimension / 2.3f)
                                drawCircle(color = palette.surfaceColor, radius = size.minDimension / 3.2f)
                            }
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(palette.accentPrimary),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.MusicNote,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(10.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(12.dp))

                    val displayTitle = audio.title.replace(AUDIO_EXT_REGEX, "")
                    val subtitleText = when {
                        !audio.errorMessage.isNullOrBlank() -> audio.errorMessage!!
                        !audio.artist.isNullOrBlank() -> audio.artist!!
                        audio.isPlaying -> bi("Now playing", "এখন বাজছে")
                        else -> bi("Paused", "স্থগিত")
                    }
                    val subtitleColor = if (!audio.errorMessage.isNullOrBlank()) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = displayTitle,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.GraphicEq,
                                contentDescription = null,
                                tint = if (!audio.errorMessage.isNullOrBlank()) MaterialTheme.colorScheme.error else palette.accentPrimary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = subtitleText,
                                fontSize = 12.sp,
                                color = subtitleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                if (audio.isPlaying) bridge.media.pauseAudio()
                                else bridge.media.resumeAudio()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(palette.accentPrimary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (audio.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (audio.isPlaying) bi("Pause", "বিরতি") else bi("Play", "চালান"),
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = { bridge.media.skipNext() },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipNext,
                            contentDescription = bi("Next", "পরবর্তী"),
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    IconButton(
                        onClick = { bridge.media.stopAudio() },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = bi("Close", "বন্ধ করুন"),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

private val AUDIO_EXT_REGEX = Regex("\\.(mp3|m4a|flac|wav|ogg|aac|opus|wma)$", RegexOption.IGNORE_CASE)
