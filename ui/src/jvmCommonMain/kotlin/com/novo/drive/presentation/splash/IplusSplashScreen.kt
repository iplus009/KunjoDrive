package com.novo.drive.presentation.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.novo.drive.presentation.common.isBengaliUi
import com.novo.drive.presentation.components.craft.CraftBadge
import com.novo.drive.presentation.components.craft.CraftRadius
import com.novo.drive.presentation.components.craft.CraftShapes
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.components.craft.CraftSpacing
import com.novo.drive.presentation.platform.LocalAppVersion
import com.novo.drive.presentation.theme.KunjoTheme
import com.novo.drive.resources.Res
import com.novo.drive.resources.ic_launcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource

/** Calm tactile Craft splash screen adapting cleanly to both light and dark themes. */
@Composable
fun KunjoSplashScreen(
    onSplashFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = KunjoTheme.palette
    val appVersion = LocalAppVersion.current
    val isBn = isBengaliUi()

    val coreScale = remember { Animatable(0.88f) }
    val coreAlpha = remember { Animatable(0f) }
    val sheenSweep = remember { Animatable(-0.6f) }
    val titleAlpha = remember { Animatable(0f) }
    val titleRise = remember { Animatable(12f) }

    val infinite = rememberInfiniteTransition(label = "craftSplashSweep")
    val loaderFraction by infinite.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "loaderFraction"
    )

    LaunchedEffect(Unit) {
        launch {
            coreAlpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing)
            )
        }
        launch {
            coreScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)
            )
        }
        delay(180)
        launch {
            sheenSweep.animateTo(
                targetValue = 1.6f,
                animationSpec = tween(durationMillis = 680, easing = FastOutSlowInEasing)
            )
        }
        launch {
            titleAlpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 360)
            )
        }
        launch {
            titleRise.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
            )
        }
        delay(920)
        onSplashFinished()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.backgroundBrush)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onSplashFinished
            )
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = CraftSpacing.Xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                modifier = Modifier
                    .size(116.dp)
                    .scale(coreScale.value)
                    .alpha(coreAlpha.value),
                shape = RoundedCornerShape(CraftRadius.Xxl),
                color = palette.cardBackground,
                border = BorderStroke(CraftSizes.Hairline, palette.cardBorder),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithContent {
                            drawContent()
                            val sweep = sheenSweep.value
                            if (sweep in -0.5f..1.6f) {
                                val startX = size.width * sweep
                                drawRect(
                                    brush = Brush.linearGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            Color.White.copy(alpha = 0.20f),
                                            Color.Transparent
                                        ),
                                        start = Offset(startX - size.width * 0.45f, 0f),
                                        end = Offset(startX + size.width * 0.15f, size.height)
                                    )
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(Res.drawable.ic_launcher),
                        contentDescription = "Kunjo Drive Logo",
                        modifier = Modifier
                            .size(92.dp)
                            .clip(CraftShapes.XlOrDefault())
                    )
                }
            }

            Spacer(modifier = Modifier.height(CraftSpacing.Xl))

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .offset(y = titleRise.value.dp)
                    .alpha(titleAlpha.value)
            ) {
                Text(
                    text = if (isBn) "কুঞ্জ ড্রাইভ" else "Kunjo Drive",
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(CraftSpacing.Xxs))
                Text(
                    text = if (isBn) {
                        "আপনার টেলিগ্রামে ব্যক্তিগত ক্লাউড"
                    } else {
                        "Private cloud in your own Telegram"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(CraftSpacing.Md))
                CraftBadge(
                    text = "v$appVersion",
                    accent = palette.accentPrimary
                )
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = CraftSpacing.Xxl)
                .width(120.dp)
                .height(3.dp)
                .clip(CraftShapes.Pill)
                .background(palette.surfaceBorder)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val barW = size.width * 0.40f
                val startX = (size.width * loaderFraction).coerceIn(0f, size.width)
                val endX = (startX + barW).coerceAtMost(size.width)
                if (endX > startX) {
                    drawRect(
                        color = palette.accentPrimary,
                        topLeft = Offset(startX, 0f),
                        size = Size(endX - startX, size.height)
                    )
                }
            }
        }
    }
}

private fun CraftShapes.XlOrDefault(): RoundedCornerShape = RoundedCornerShape(CraftRadius.Xl)

@Composable
fun IplusSplashScreen(
    onSplashFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    KunjoSplashScreen(onSplashFinished = onSplashFinished, modifier = modifier)
}
