package com.novo.drive.presentation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.novo.drive.domain.model.AppTheme

data class IplusPalette(
    val theme: AppTheme,
    val name: String,
    val backgroundBrush: Brush,
    val backgroundColor: Color,
    val surfaceColor: Color,
    val surfaceBorder: Color,
    val cardBackground: Color,
    val cardBorder: Color,
    val accentPrimary: Color,
    val accentSecondary: Color,
    val glowColor: Color,
    val folderPhotosColor: Color,
    val folderVideosColor: Color,
    val folderSongsColor: Color,
    val folderDocsColor: Color,
    val gaugeGradient: List<Color>,
    val navBarAura: Color
)

// Theme 1: Cyber Guard (Calm Deep Emerald Charcoal & Crisp Mint Accent)
val CyberGuardPalette = IplusPalette(
    theme = AppTheme.CYBER_GUARD,
    name = "Cyber Guard",
    backgroundBrush = Brush.verticalGradient(
        listOf(Color(0xFF0A1413), Color(0xFF0E1B19), Color(0xFF0B1514))
    ),
    backgroundColor = Color(0xFF0B1514),
    surfaceColor = Color(0xFF12211F),
    surfaceBorder = Color(0xFF2DD4BF).copy(alpha = 0.16f),
    cardBackground = Color(0xFF152724).copy(alpha = 0.92f),
    cardBorder = Color(0xFF2DD4BF).copy(alpha = 0.20f),
    accentPrimary = Color(0xFF10B981),
    accentSecondary = Color(0xFF38BDF8),
    glowColor = Color(0xFF10B981).copy(alpha = 0.25f),
    folderPhotosColor = Color(0xFF10B981),
    folderVideosColor = Color(0xFF38BDF8),
    folderSongsColor = Color(0xFF8B5CF6),
    folderDocsColor = Color(0xFF34D399),
    gaugeGradient = listOf(Color(0xFF10B981), Color(0xFF38BDF8), Color(0xFF34D399)),
    navBarAura = Color(0xFF10B981).copy(alpha = 0.25f)
)

// Theme 2: Hussuu Cyber (Calm Obsidian Deck — Crisp Cyan & Indigo)
val HussuuCyberPalette = IplusPalette(
    theme = AppTheme.HUSSUU_CYBER,
    name = "Hussuu Cyber",
    backgroundBrush = Brush.verticalGradient(
        listOf(Color(0xFF111319), Color(0xFF151923), Color(0xFF111319))
    ),
    backgroundColor = Color(0xFF12151C),
    surfaceColor = Color(0xFF191E29),
    surfaceBorder = Color.White.copy(alpha = 0.09f),
    cardBackground = Color(0xFF1D2330).copy(alpha = 0.92f),
    cardBorder = Color.White.copy(alpha = 0.11f),
    accentPrimary = Color(0xFF38BDF8),
    accentSecondary = Color(0xFF818CF8),
    glowColor = Color(0xFF38BDF8).copy(alpha = 0.22f),
    folderPhotosColor = Color(0xFF38BDF8),
    folderVideosColor = Color(0xFF818CF8),
    folderSongsColor = Color(0xFFF472B6),
    folderDocsColor = Color(0xFF2DD4BF),
    gaugeGradient = listOf(Color(0xFF38BDF8), Color(0xFF818CF8), Color(0xFF2DD4BF)),
    navBarAura = Color(0xFF38BDF8).copy(alpha = 0.22f)
)

// Theme 3: Minimal Drive (Graphite Slate & Sky Cobalt)
val MinimalDrivePalette = IplusPalette(
    theme = AppTheme.MINIMAL_DRIVE,
    name = "Minimal Drive",
    backgroundBrush = Brush.verticalGradient(
        listOf(Color(0xFF141519), Color(0xFF181A20), Color(0xFF141519))
    ),
    backgroundColor = Color(0xFF141519),
    surfaceColor = Color(0xFF1C1E24),
    surfaceBorder = Color.White.copy(alpha = 0.08f),
    cardBackground = Color(0xFF20232A).copy(alpha = 0.94f),
    cardBorder = Color.White.copy(alpha = 0.10f),
    accentPrimary = Color(0xFF60A5FA),
    accentSecondary = Color(0xFF34D399),
    glowColor = Color(0xFF60A5FA).copy(alpha = 0.20f),
    folderPhotosColor = Color(0xFF60A5FA),
    folderVideosColor = Color(0xFFA78BFA),
    folderSongsColor = Color(0xFF8B5CF6),
    folderDocsColor = Color(0xFF34D399),
    gaugeGradient = listOf(Color(0xFF60A5FA), Color(0xFF34D399), Color(0xFF818CF8)),
    navBarAura = Color(0xFF60A5FA).copy(alpha = 0.20f)
)

// Theme 4: Donut Neon (Refined Plum Dusk — Muted Rose & Teal)
val DonutNeonPalette = IplusPalette(
    theme = AppTheme.DONUT_NEON,
    name = "Donut Neon",
    backgroundBrush = Brush.verticalGradient(
        listOf(Color(0xFF191122), Color(0xFF21162E), Color(0xFF170F1F))
    ),
    backgroundColor = Color(0xFF191122),
    surfaceColor = Color(0xFF241932),
    surfaceBorder = Color(0xFFF472B6).copy(alpha = 0.16f),
    cardBackground = Color(0xFF2A1D3B).copy(alpha = 0.92f),
    cardBorder = Color(0xFFF472B6).copy(alpha = 0.20f),
    accentPrimary = Color(0xFFF43F5E),
    accentSecondary = Color(0xFF2DD4BF),
    glowColor = Color(0xFFF43F5E).copy(alpha = 0.22f),
    folderPhotosColor = Color(0xFFF43F5E),
    folderVideosColor = Color(0xFF10B981),
    folderSongsColor = Color(0xFFA78BFA),
    folderDocsColor = Color(0xFF38BDF8),
    gaugeGradient = listOf(Color(0xFFF43F5E), Color(0xFFA78BFA), Color(0xFF10B981)),
    navBarAura = Color(0xFFF43F5E).copy(alpha = 0.22f)
)

// Clean Light Palette: Craft Warm Paper & Crisp Surfaces
val CleanLightPalette = IplusPalette(
    theme = AppTheme.LIGHT,
    name = "Clean Light",
    backgroundBrush = Brush.verticalGradient(
        listOf(Color(0xFFF7F6F3), Color(0xFFF3F1EC), Color(0xFFF7F6F3))
    ),
    backgroundColor = Color(0xFFF7F6F3),
    surfaceColor = Color(0xFFFFFFFF),
    surfaceBorder = Color.Black.copy(alpha = 0.08f),
    cardBackground = Color(0xFFFFFFFF),
    cardBorder = Color.Black.copy(alpha = 0.07f),
    accentPrimary = Color(0xFF2563EB),
    accentSecondary = Color(0xFF0F766E),
    glowColor = Color(0xFF2563EB).copy(alpha = 0.14f),
    folderPhotosColor = Color(0xFF2563EB),
    folderVideosColor = Color(0xFF7C3AED),
    folderSongsColor = Color(0xFFEA580C),
    folderDocsColor = Color(0xFF16A34A),
    gaugeGradient = listOf(Color(0xFF2563EB), Color(0xFF0F766E), Color(0xFF6366F1)),
    navBarAura = Color(0xFF2563EB).copy(alpha = 0.14f)
)

// Dedicated Media Theme 1: Neutral Mastering-Desk Studio (Music Player & Audio Experience)
val AcousticStudioPalette = IplusPalette(
    theme = AppTheme.DARK,
    name = "Audio Studio",
    backgroundBrush = Brush.verticalGradient(
        listOf(Color(0xFF0E1117), Color(0xFF0B0E14), Color(0xFF090B10))
    ),
    backgroundColor = Color(0xFF0E1117),
    surfaceColor = Color(0xFF161B24),
    surfaceBorder = Color.White.copy(alpha = 0.09f),
    cardBackground = Color(0xFF161B24).copy(alpha = 0.94f),
    cardBorder = Color.White.copy(alpha = 0.11f),
    accentPrimary = Color(0xFF38BDF8),
    accentSecondary = Color(0xFF34D399),
    glowColor = Color(0xFF38BDF8).copy(alpha = 0.16f),
    folderPhotosColor = Color(0xFF38BDF8),
    folderVideosColor = Color(0xFF60A5FA),
    folderSongsColor = Color(0xFF34D399),
    folderDocsColor = Color(0xFF34D399),
    gaugeGradient = listOf(Color(0xFF38BDF8), Color(0xFF34D399)),
    navBarAura = Color(0xFF38BDF8)
)

// Dedicated Media Theme 2: Cinematic OLED Theater (Video Player & Cinema Experience)
val CinemaTheaterPalette = IplusPalette(
    theme = AppTheme.DARK,
    name = "Cinema Theater",
    backgroundBrush = Brush.verticalGradient(
        listOf(Color(0xFF000000), Color(0xFF0B0B10), Color(0xFF000000))
    ),
    backgroundColor = Color(0xFF000000),
    surfaceColor = Color(0xFF0E0E14),
    surfaceBorder = Color(0xFF00E5FF).copy(alpha = 0.35f),
    cardBackground = Color(0xFF13131D).copy(alpha = 0.85f),
    cardBorder = Color(0xFF00E5FF).copy(alpha = 0.45f),
    accentPrimary = Color(0xFF00E5FF),
    accentSecondary = Color(0xFF8B5CF6),
    glowColor = Color(0xFF00E5FF).copy(alpha = 0.25f),
    folderPhotosColor = Color(0xFF00F0FF),
    folderVideosColor = Color(0xFF8B5CF6),
    folderSongsColor = Color(0xFFFF007F),
    folderDocsColor = Color(0xFF10B981),
    gaugeGradient = listOf(Color(0xFF00E5FF), Color(0xFF8B5CF6), Color(0xFFE63946)),
    navBarAura = Color(0xFF00E5FF)
)

typealias KunjoPalette = IplusPalette

val LocalKunjoPalette = staticCompositionLocalOf { HussuuCyberPalette }
val LocalIplusPalette = LocalKunjoPalette

object KunjoTheme {
    val palette: KunjoPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalKunjoPalette.current
}

object IplusTheme {
    val palette: KunjoPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalKunjoPalette.current
}

fun getPaletteForTheme(theme: AppTheme, isDark: Boolean = true): IplusPalette = when (theme) {
    AppTheme.CYBER_GUARD -> CyberGuardPalette
    AppTheme.HUSSUU_CYBER -> HussuuCyberPalette
    AppTheme.MINIMAL_DRIVE -> MinimalDrivePalette
    AppTheme.DONUT_NEON -> DonutNeonPalette
    AppTheme.LIGHT -> CleanLightPalette
    AppTheme.DARK -> HussuuCyberPalette
    AppTheme.SYSTEM -> if (isDark) HussuuCyberPalette else CleanLightPalette
}

fun getColorSchemeForTheme(theme: AppTheme, isDark: Boolean = true): ColorScheme = when (theme) {
    AppTheme.CYBER_GUARD -> darkColorScheme(
        primary = Color(0xFF10B981),
        onPrimary = Color(0xFF032318),
        primaryContainer = Color(0xFF0A3A2B),
        onPrimaryContainer = Color(0xFFA7F3D0),
        secondary = Color(0xFF38BDF8),
        onSecondary = Color(0xFF06253A),
        secondaryContainer = Color(0xFF0D3B5C),
        onSecondaryContainer = Color(0xFFBAE6FD),
        background = Color(0xFF0B1514),
        onBackground = Color(0xFFEAF5F2),
        surface = Color(0xFF12211F),
        onSurface = Color(0xFFEAF5F2),
        surfaceVariant = Color(0xFF152724),
        onSurfaceVariant = Color(0xFF94B5AC),
        surfaceContainerLowest = Color(0xFF08100F),
        surfaceContainerLow = Color(0xFF0E1B19),
        surfaceContainer = Color(0xFF12211F),
        surfaceContainerHigh = Color(0xFF182C29),
        surfaceContainerHighest = Color(0xFF203834),
        outline = Color(0xFF2DD4BF).copy(alpha = 0.24f),
        outlineVariant = Color(0xFF2DD4BF).copy(alpha = 0.14f)
    )
    AppTheme.HUSSUU_CYBER, AppTheme.DARK -> darkColorScheme(
        primary = Color(0xFF38BDF8),
        onPrimary = Color(0xFF062033),
        primaryContainer = Color(0xFF142E47),
        onPrimaryContainer = Color(0xFFBAE6FD),
        secondary = Color(0xFF818CF8),
        onSecondary = Color(0xFF1A1D4D),
        secondaryContainer = Color(0xFF272B6B),
        onSecondaryContainer = Color(0xFFE0E7FF),
        background = Color(0xFF12151C),
        onBackground = Color(0xFFF1F5F9),
        surface = Color(0xFF191E29),
        onSurface = Color(0xFFF1F5F9),
        surfaceVariant = Color(0xFF1D2330),
        onSurfaceVariant = Color(0xFFA1AAB8),
        surfaceContainerLowest = Color(0xFF0E1016),
        surfaceContainerLow = Color(0xFF151923),
        surfaceContainer = Color(0xFF191E29),
        surfaceContainerHigh = Color(0xFF222836),
        surfaceContainerHighest = Color(0xFF2A3142),
        outline = Color.White.copy(alpha = 0.14f),
        outlineVariant = Color.White.copy(alpha = 0.08f)
    )
    AppTheme.MINIMAL_DRIVE -> BlueDarkColorScheme
    AppTheme.DONUT_NEON -> darkColorScheme(
        primary = Color(0xFFF43F5E),
        onPrimary = Color(0xFF3B0813),
        primaryContainer = Color(0xFF5E1223),
        onPrimaryContainer = Color(0xFFFFE4E6),
        secondary = Color(0xFF2DD4BF),
        onSecondary = Color(0xFF062E2A),
        secondaryContainer = Color(0xFF0E4741),
        onSecondaryContainer = Color(0xFFCCFBF1),
        background = Color(0xFF191122),
        onBackground = Color(0xFFF8F2FA),
        surface = Color(0xFF241932),
        onSurface = Color(0xFFF8F2FA),
        surfaceVariant = Color(0xFF2A1D3B),
        onSurfaceVariant = Color(0xFFCBBAD9),
        surfaceContainerLowest = Color(0xFF130D1A),
        surfaceContainerLow = Color(0xFF1E1529),
        surfaceContainer = Color(0xFF241932),
        surfaceContainerHigh = Color(0xFF2F2142),
        surfaceContainerHighest = Color(0xFF3A2952),
        outline = Color(0xFFF472B6).copy(alpha = 0.24f),
        outlineVariant = Color(0xFFF472B6).copy(alpha = 0.14f)
    )
    AppTheme.LIGHT -> BlueLightColorScheme
    AppTheme.SYSTEM -> if (isDark) {
        getColorSchemeForTheme(AppTheme.HUSSUU_CYBER, true)
    } else {
        getColorSchemeForTheme(AppTheme.LIGHT, false)
    }
}

val AcousticStudioColorScheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF05202D),
    primaryContainer = Color(0xFF103147),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = Color(0xFF34D399),
    onSecondary = Color(0xFF04271B),
    secondaryContainer = Color(0xFF0D3A2B),
    onSecondaryContainer = Color(0xFFA7F3D0),
    background = Color(0xFF0E1117),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF161B24),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1D2430),
    onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainerLowest = Color(0xFF090B10),
    surfaceContainerLow = Color(0xFF12161E),
    surfaceContainer = Color(0xFF161B24),
    surfaceContainerHigh = Color(0xFF1D2430),
    surfaceContainerHighest = Color(0xFF242D3C),
    outline = Color.White.copy(alpha = 0.14f),
    outlineVariant = Color.White.copy(alpha = 0.08f)
)

val CinemaTheaterColorScheme = darkColorScheme(
    primary = Color(0xFF00E5FF),
    onPrimary = Color(0xFF00363D),
    primaryContainer = Color(0xFF004F58),
    onPrimaryContainer = Color(0xFF70F5FF),
    secondary = Color(0xFF8B5CF6),
    onSecondary = Color(0xFF280056),
    secondaryContainer = Color(0xFF411475),
    onSecondaryContainer = Color(0xFFE8DDFF),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF0F0F2),
    surface = Color(0xFF0E0E14),
    onSurface = Color(0xFFF0F0F2),
    surfaceVariant = Color(0xFF181822),
    onSurfaceVariant = Color(0xFFA1A1AA),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF08080C),
    surfaceContainer = Color(0xFF0E0E14),
    surfaceContainerHigh = Color(0xFF161620),
    surfaceContainerHighest = Color(0xFF22222E),
    outline = Color(0xFF00E5FF).copy(alpha = 0.40f),
    outlineVariant = Color(0xFF8B5CF6).copy(alpha = 0.22f)
)

@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DedicatedAcousticStudioTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalKunjoPalette provides AcousticStudioPalette,
        LocalIplusPalette provides AcousticStudioPalette
    ) {
        androidx.compose.material3.MaterialExpressiveTheme(
            colorScheme = AcousticStudioColorScheme,
            typography = IplusDriveTypography,
            shapes = IplusDriveShapes,
            content = content
        )
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DedicatedCinemaTheaterTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalKunjoPalette provides CinemaTheaterPalette,
        LocalIplusPalette provides CinemaTheaterPalette
    ) {
        androidx.compose.material3.MaterialExpressiveTheme(
            colorScheme = CinemaTheaterColorScheme,
            typography = IplusDriveTypography,
            shapes = IplusDriveShapes,
            content = content
        )
    }
}

