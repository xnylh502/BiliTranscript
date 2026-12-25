package com.example.bilitranscript.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * 面向 Codex / Antigravity / link-downloader 风格的现代 Agent 设计色板。
 * 支持浅色（暖白宣纸）、深色（沉稳炭灰）、纯黑 OLED（防晕光低饱和）三套主题。
 */
@Immutable
data class AgentPalette(
    val dark: Boolean,
    val bg: Color,
    val sidebar: Color,
    val surface: Color,
    val subtle: Color,
    val chip: Color,
    val hover: Color,
    val selected: Color,
    val border: Color,
    val borderStrong: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val text4: Color,
    val brand: Color,
    val accent: Color,
    val accentOff: Color,
    val onAccent: Color,
    val tintAccent: Color,
    val primary: Color,
    val onPrimary: Color,
    val primaryOff: Color,
    val ok: Color,
    val tintOk: Color,
    val err: Color,
    val tintErr: Color,
    val warn: Color,
    val tintWarn: Color,
    val info: Color,
    val tintInfo: Color,
    val track: Color,
    val tooltip: Color,
    val onTooltip: Color,
    val scrim: Color
)

val LightPalette = AgentPalette(
    dark = false,
    bg = Color(0xFFF9F9F7),
    sidebar = Color(0xFFF3F3F0),
    surface = Color(0xFFFFFFFF),
    subtle = Color(0xFFF0EFEC),
    chip = Color(0xFFF5F5F2),
    hover = Color(0x0D1E1E1D),
    selected = Color(0xFFE7E6E1),
    border = Color(0x1C1E1E1D),
    borderStrong = Color(0x331E1E1D),
    text = Color(0xFF131313),
    text2 = Color(0xFF383835),
    text3 = Color(0xFF7B7974),
    text4 = Color(0xFFA5A49A),
    brand = Color(0xFFD97757),
    accent = Color(0xFFC6613F),
    accentOff = Color(0xFFE9B9A7),
    onAccent = Color.White,
    tintAccent = Color(0x1FD97757),
    primary = Color(0xFF131313),
    onPrimary = Color(0xFFF9F9F7),
    primaryOff = Color(0xFFD2D1C7),
    ok = Color(0xFF3F7A2E),
    tintOk = Color(0x1F4F8A3A),
    err = Color(0xFFC0392F),
    tintErr = Color(0x1AD03B3B),
    warn = Color(0xFF9A6A12),
    tintWarn = Color(0x1FD99B26),
    info = Color(0xFF256ABF),
    tintInfo = Color(0x1F2370CD),
    track = Color(0xFFE7E6E1),
    tooltip = Color(0xFF131313),
    onTooltip = Color(0xFFF9F9F7),
    scrim = Color(0x52131313)
)

val DarkPalette = AgentPalette(
    dark = true,
    bg = Color(0xFF171717),
    sidebar = Color(0xFF1D1D1D),
    surface = Color(0xFF202020),
    subtle = Color(0xFF272727),
    chip = Color(0xFF222222),
    hover = Color(0x12FFFFFF),
    selected = Color(0xFF3A3A3A),
    border = Color(0x1AFFFFFF),
    borderStrong = Color(0x2EFFFFFF),
    text = Color(0xFFF6F6F3),
    text2 = Color(0xFFC6C5BC),
    text3 = Color(0xFF96948C),
    text4 = Color(0xFF6B6964),
    brand = Color(0xFFD97757),
    accent = Color(0xFFD97757),
    accentOff = Color(0xFF5A3628),
    onAccent = Color.White,
    tintAccent = Color(0x2BD97757),
    primary = Color(0xFFF6F6F3),
    onPrimary = Color(0xFF131313),
    primaryOff = Color(0xFF444340),
    ok = Color(0xFF8CC26A),
    tintOk = Color(0x384F8A3A),
    err = Color(0xFFEB6A64),
    tintErr = Color(0x33D03B3B),
    warn = Color(0xFFDCAA4F),
    tintWarn = Color(0x33DCAA4F),
    info = Color(0xFF6BA6EA),
    tintInfo = Color(0x332370CD),
    track = Color(0xFF2E2E2E),
    tooltip = Color(0xFFF6F6F3),
    onTooltip = Color(0xFF131313),
    scrim = Color(0x8C000000)
)

/** 纯黑 OLED：降低高反差晕光，卡片以 #121212 + 细边框构建层次。 */
val OledPalette = AgentPalette(
    dark = true,
    bg = Color(0xFF000000),
    sidebar = Color(0xFF000000),
    surface = Color(0xFF121212),
    subtle = Color(0xFF181818),
    chip = Color(0xFF141414),
    hover = Color(0x12FFFFFF),
    selected = Color(0xFF222222),
    border = Color(0x1FFFFFFF),
    borderStrong = Color(0x33FFFFFF),
    text = Color(0xFFE2E1DC),
    text2 = Color(0xFFB5B3AB),
    text3 = Color(0xFF8E8C85),
    text4 = Color(0xFF64625D),
    brand = Color(0xFFD97757),
    accent = Color(0xFFC6613F),
    accentOff = Color(0xFF4D2F24),
    onAccent = Color(0xFFF4F3EF),
    tintAccent = Color(0x26D97757),
    primary = Color(0xFFDCDAD3),
    onPrimary = Color(0xFF121212),
    primaryOff = Color(0xFF3A3936),
    ok = Color(0xFF93B885),
    tintOk = Color(0x334F8A3A),
    err = Color(0xFFE07A72),
    tintErr = Color(0x30D03B3B),
    warn = Color(0xFFD6AD62),
    tintWarn = Color(0x30D6AD62),
    info = Color(0xFF86AEE0),
    tintInfo = Color(0x302370CD),
    track = Color(0xFF242424),
    tooltip = Color(0xFFE2E1DC),
    onTooltip = Color(0xFF121212),
    scrim = Color(0xB8000000)
)

/** 各平台指示圆点颜色 */
val PlatformColors = mapOf(
    "B站" to Color(0xFFFB7299),
    "抖音" to Color(0xFF52525B),
    "小红书" to Color(0xFFFF2442),
    "快手" to Color(0xFFFF5000),
    "本地文件" to Color(0xFF256ABF)
)

// 兼容旧符号（确保任何未迁移的引用也能平滑过渡）
val ClaudeBackground = LightPalette.bg
val ClaudeSurface = LightPalette.surface
val ClaudeAccent = LightPalette.accent
val ClaudeAccentUltraLight = LightPalette.tintAccent
val ClaudeTextPrimary = LightPalette.text
val ClaudeTextSecondary = LightPalette.text2
val ClaudeTextTertiary = LightPalette.text3
val ClaudeTextOnAccent = LightPalette.onAccent
val ClaudeBorder = LightPalette.border
val ClaudeInputBorder = LightPalette.borderStrong
val ClaudeInputFocusBorder = LightPalette.accent
val ClaudeSuccess = LightPalette.ok
val ClaudeWarning = LightPalette.warn
val ClaudeError = LightPalette.err
val ClaudeInfo = LightPalette.info
val ClaudeSurfaceHover = LightPalette.subtle
val ClaudeScrim = LightPalette.scrim
val ClaudeProgressTrack = LightPalette.track
val ClaudeProgressFill = LightPalette.accent
