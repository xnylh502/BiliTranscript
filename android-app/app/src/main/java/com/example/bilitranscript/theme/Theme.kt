package com.example.bilitranscript.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.example.bilitranscript.ThemeMode

val LocalAgentPalette = staticCompositionLocalOf { LightPalette }

/** 当前激活色板的简短访问入口。 */
val P: AgentPalette
    @Composable get() = LocalAgentPalette.current

@Composable
fun isDarkThemeActive(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.LIGHT -> false
    ThemeMode.DARK, ThemeMode.OLED -> true
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
}

@Composable
fun BiliTranscriptTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val dark = isDarkThemeActive(themeMode)
    val palette = when {
        !dark -> LightPalette
        themeMode == ThemeMode.OLED -> OledPalette
        else -> DarkPalette
    }

    val base = if (palette.dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = palette.accent,
        onPrimary = palette.onAccent,
        primaryContainer = palette.tintAccent,
        onPrimaryContainer = palette.accent,
        secondary = palette.text2,
        onSecondary = palette.bg,
        secondaryContainer = palette.selected,
        onSecondaryContainer = palette.text,
        tertiary = palette.info,
        background = palette.bg,
        onBackground = palette.text,
        surface = palette.bg,
        onSurface = palette.text,
        surfaceVariant = palette.subtle,
        onSurfaceVariant = palette.text3,
        surfaceTint = Color.Transparent,
        inverseSurface = palette.tooltip,
        inverseOnSurface = palette.onTooltip,
        surfaceContainerLowest = palette.surface,
        surfaceContainerLow = palette.surface,
        surfaceContainer = palette.surface,
        surfaceContainerHigh = palette.surface,
        surfaceContainerHighest = palette.selected,
        outline = palette.borderStrong,
        outlineVariant = palette.border,
        error = palette.err,
        scrim = palette.scrim
    )

    CompositionLocalProvider(LocalAgentPalette provides palette) {
        MaterialTheme(
            colorScheme = scheme,
            typography = ClaudeTypography,
            content = content
        )
    }
}
