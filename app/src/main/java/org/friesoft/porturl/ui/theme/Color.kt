package org.friesoft.porturl.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Semantic surface extensions used across dashboard cards, tiles, and icon backdrops
 * so System (Material You), Predefined, and Custom themes share a consistent hierarchy.
 */
@Immutable
data class PortUrlExtendedColors(
    val categoryContainer: Color,
    val cardContainer: Color,
    val iconContainer: Color,
    val isDark: Boolean
)

@Immutable
data class ThemePaletteDefinition(
    val id: String,
    val light: ColorScheme,
    val dark: ColorScheme
)

// Shared semantic status colors
private val LightError = Color(0xFFDC2626)
private val LightOnError = Color(0xFFFFFFFF)
private val LightErrorContainer = Color(0xFFFEE2E2)
private val LightOnErrorContainer = Color(0xFF7F1D1D)

private val DarkError = Color(0xFFF87171)
private val DarkOnError = Color(0xFF450A0A)
private val DarkErrorContainer = Color(0xFF7F1D1D)
private val DarkOnErrorContainer = Color(0xFFFEE2E2)

private fun buildLightScheme(
    primary: Color,
    onPrimary: Color,
    primaryContainer: Color,
    onPrimaryContainer: Color,
    secondary: Color,
    onSecondary: Color,
    secondaryContainer: Color,
    onSecondaryContainer: Color,
    tertiary: Color,
    onTertiary: Color,
    tertiaryContainer: Color,
    onTertiaryContainer: Color,
    canvas: Color,
    category: Color,
    card: Color,
    elevated: Color,
    highest: Color,
    border: Color,
    borderStrong: Color,
    textPrimary: Color,
    textSecondary: Color,
    inversePrimary: Color
): ColorScheme = lightColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = primaryContainer,
    onPrimaryContainer = onPrimaryContainer,
    inversePrimary = inversePrimary,
    secondary = secondary,
    onSecondary = onSecondary,
    secondaryContainer = secondaryContainer,
    onSecondaryContainer = onSecondaryContainer,
    tertiary = tertiary,
    onTertiary = onTertiary,
    tertiaryContainer = tertiaryContainer,
    onTertiaryContainer = onTertiaryContainer,
    background = canvas,
    onBackground = textPrimary,
    surface = card,
    onSurface = textPrimary,
    surfaceVariant = elevated,
    onSurfaceVariant = textSecondary,
    surfaceTint = Color.Transparent,
    inverseSurface = textPrimary,
    inverseOnSurface = canvas,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer,
    outline = borderStrong,
    outlineVariant = border,
    scrim = Color(0xFF000000),
    surfaceBright = card,
    surfaceDim = elevated,
    surfaceContainerLowest = card,
    surfaceContainerLow = category,
    surfaceContainer = elevated,
    surfaceContainerHigh = highest,
    surfaceContainerHighest = highest
)

private fun buildDarkScheme(
    primary: Color,
    onPrimary: Color,
    primaryContainer: Color,
    onPrimaryContainer: Color,
    secondary: Color,
    onSecondary: Color,
    secondaryContainer: Color,
    onSecondaryContainer: Color,
    tertiary: Color,
    onTertiary: Color,
    tertiaryContainer: Color,
    onTertiaryContainer: Color,
    canvas: Color,
    category: Color,
    card: Color,
    elevated: Color,
    border: Color,
    borderStrong: Color,
    textPrimary: Color,
    textSecondary: Color,
    inversePrimary: Color
): ColorScheme = darkColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = primaryContainer,
    onPrimaryContainer = onPrimaryContainer,
    inversePrimary = inversePrimary,
    secondary = secondary,
    onSecondary = onSecondary,
    secondaryContainer = secondaryContainer,
    onSecondaryContainer = onSecondaryContainer,
    tertiary = tertiary,
    onTertiary = onTertiary,
    tertiaryContainer = tertiaryContainer,
    onTertiaryContainer = onTertiaryContainer,
    background = canvas,
    onBackground = textPrimary,
    surface = category,
    onSurface = textPrimary,
    surfaceVariant = elevated,
    onSurfaceVariant = textSecondary,
    surfaceTint = Color.Transparent,
    inverseSurface = textPrimary,
    inverseOnSurface = canvas,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer,
    outline = borderStrong,
    outlineVariant = border,
    scrim = Color(0xFF000000),
    surfaceBright = elevated,
    surfaceDim = canvas,
    surfaceContainerLowest = canvas,
    surfaceContainerLow = category,
    surfaceContainer = category,
    surfaceContainerHigh = card,
    surfaceContainerHighest = elevated
)

// 1. Default (Indigo) — matches web PREDEFINED_PALETTES.Default
val defaultLightColors = buildLightScheme(
    primary = Color(0xFF4F46E5),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE0E7FF),
    onPrimaryContainer = Color(0xFF1E1B4B),
    secondary = Color(0xFF475569),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE2E8F0),
    onSecondaryContainer = Color(0xFF1E293B),
    tertiary = Color(0xFF6366F1),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFEEF2FF),
    onTertiaryContainer = Color(0xFF312E81),
    canvas = Color(0xFFF8FAFC),
    category = Color(0xFFF1F5F9),
    card = Color(0xFFFFFFFF),
    elevated = Color(0xFFE8EEF5),
    highest = Color(0xFFE2E8F0),
    border = Color(0xFFCBD5E1),
    borderStrong = Color(0xFF94A3B8),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    inversePrimary = Color(0xFF818CF8)
)

val defaultDarkColors = buildDarkScheme(
    primary = Color(0xFF818CF8),
    onPrimary = Color(0xFF0F102B),
    primaryContainer = Color(0xFF272B59),
    onPrimaryContainer = Color(0xFFE0E7FF),
    secondary = Color(0xFF94A3B8),
    onSecondary = Color(0xFF0F172A),
    secondaryContainer = Color(0xFF263143),
    onSecondaryContainer = Color(0xFFE2E8F0),
    tertiary = Color(0xFFA5B4FC),
    onTertiary = Color(0xFF1E1B4B),
    tertiaryContainer = Color(0xFF2E3363),
    onTertiaryContainer = Color(0xFFE0E7FF),
    canvas = Color(0xFF0E1117),
    category = Color(0xFF161B26),
    card = Color(0xFF1E2534),
    elevated = Color(0xFF273044),
    border = Color(0xFF2D3748),
    borderStrong = Color(0xFF475569),
    textPrimary = Color(0xFFF1F5F9),
    textSecondary = Color(0xFF94A3B8),
    inversePrimary = Color(0xFF4F46E5)
)

// 2. Ocean — matches web PREDEFINED_PALETTES.Ocean
val oceanLightColors = buildLightScheme(
    primary = Color(0xFF0369A1),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF082F49),
    secondary = Color(0xFF0F766E),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCCFBF1),
    onSecondaryContainer = Color(0xFF134E4A),
    tertiary = Color(0xFF0284C7),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE0F2FE),
    onTertiaryContainer = Color(0xFF0C4A6E),
    canvas = Color(0xFFF4F8FB),
    category = Color(0xFFEAF2F8),
    card = Color(0xFFFFFFFF),
    elevated = Color(0xFFDFEBF4),
    highest = Color(0xFFD6E4F0),
    border = Color(0xFFC3D8E8),
    borderStrong = Color(0xFF8FB3CE),
    textPrimary = Color(0xFF0C1E2E),
    textSecondary = Color(0xFF436076),
    inversePrimary = Color(0xFF38BDF8)
)

val oceanDarkColors = buildDarkScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF062436),
    primaryContainer = Color(0xFF113B56),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFF2DD4BF),
    onSecondary = Color(0xFF042F2E),
    secondaryContainer = Color(0xFF13413F),
    onSecondaryContainer = Color(0xFFCCFBF1),
    tertiary = Color(0xFF7DD3FC),
    onTertiary = Color(0xFF082F49),
    tertiaryContainer = Color(0xFF16435E),
    onTertiaryContainer = Color(0xFFE0F2FE),
    canvas = Color(0xFF0B1219),
    category = Color(0xFF121C26),
    card = Color(0xFF1A2836),
    elevated = Color(0xFF233447),
    border = Color(0xFF263A4D),
    borderStrong = Color(0xFF3E5B76),
    textPrimary = Color(0xFFEDF5FB),
    textSecondary = Color(0xFF8FA9BE),
    inversePrimary = Color(0xFF0369A1)
)

// 3. Forest — matches web PREDEFINED_PALETTES.Forest
val forestLightColors = buildLightScheme(
    primary = Color(0xFF15803D),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCFCE7),
    onPrimaryContainer = Color(0xFF052E16),
    secondary = Color(0xFF3F6212),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFECFCCB),
    onSecondaryContainer = Color(0xFF1A2E05),
    tertiary = Color(0xFF16A34A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDCFCE7),
    onTertiaryContainer = Color(0xFF14532D),
    canvas = Color(0xFFF5F8F6),
    category = Color(0xFFEBF2EE),
    card = Color(0xFFFFFFFF),
    elevated = Color(0xFFE0EBE4),
    highest = Color(0xFFD7E5DC),
    border = Color(0xFFC4D9CC),
    borderStrong = Color(0xFF8EB59E),
    textPrimary = Color(0xFF0F2217),
    textSecondary = Color(0xFF456352),
    inversePrimary = Color(0xFF4ADE80)
)

val forestDarkColors = buildDarkScheme(
    primary = Color(0xFF4ADE80),
    onPrimary = Color(0xFF052E16),
    primaryContainer = Color(0xFF144026),
    onPrimaryContainer = Color(0xFFDCFCE7),
    secondary = Color(0xFFA3E635),
    onSecondary = Color(0xFF1A2E05),
    secondaryContainer = Color(0xFF293F14),
    onSecondaryContainer = Color(0xFFECFCCB),
    tertiary = Color(0xFF86EFAC),
    onTertiary = Color(0xFF052E16),
    tertiaryContainer = Color(0xFF1B4A2E),
    onTertiaryContainer = Color(0xFFDCFCE7),
    canvas = Color(0xFF0C1410),
    category = Color(0xFF131E18),
    card = Color(0xFF1B2A22),
    elevated = Color(0xFF24372C),
    border = Color(0xFF283D32),
    borderStrong = Color(0xFF426352),
    textPrimary = Color(0xFFEEF6F1),
    textSecondary = Color(0xFF91AE9D),
    inversePrimary = Color(0xFF15803D)
)

// 4. Sunset — matches web PREDEFINED_PALETTES.Sunset
val sunsetLightColors = buildLightScheme(
    primary = Color(0xFFC2410C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFEDD5),
    onPrimaryContainer = Color(0xFF431407),
    secondary = Color(0xFFB45309),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFEF3C7),
    onSecondaryContainer = Color(0xFF451A03),
    tertiary = Color(0xFFEA580C),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFEDD5),
    onTertiaryContainer = Color(0xFF7C2D12),
    canvas = Color(0xFFFAF7F4),
    category = Color(0xFFF3EDE6),
    card = Color(0xFFFFFFFF),
    elevated = Color(0xFFEAE1D7),
    highest = Color(0xFFE2D7CA),
    border = Color(0xFFDDD0C2),
    borderStrong = Color(0xFFB8A28D),
    textPrimary = Color(0xFF231710),
    textSecondary = Color(0xFF665042),
    inversePrimary = Color(0xFFFB923C)
)

val sunsetDarkColors = buildDarkScheme(
    primary = Color(0xFFFB923C),
    onPrimary = Color(0xFF2D1104),
    primaryContainer = Color(0xFF4F2510),
    onPrimaryContainer = Color(0xFFFFEDD5),
    secondary = Color(0xFFFBBF24),
    onSecondary = Color(0xFF2B1803),
    secondaryContainer = Color(0xFF4A310B),
    onSecondaryContainer = Color(0xFFFEF3C7),
    tertiary = Color(0xFFFDBA74),
    onTertiary = Color(0xFF431407),
    tertiaryContainer = Color(0xFF572B14),
    onTertiaryContainer = Color(0xFFFFEDD5),
    canvas = Color(0xFF15110E),
    category = Color(0xFF1E1814),
    card = Color(0xFF29211B),
    elevated = Color(0xFF352B23),
    border = Color(0xFF3E3229),
    borderStrong = Color(0xFF635143),
    textPrimary = Color(0xFFF8F2EC),
    textSecondary = Color(0xFFB49E8E),
    inversePrimary = Color(0xFFC2410C)
)

// 5. Rose — matches web PREDEFINED_PALETTES.Rose
val roseLightColors = buildLightScheme(
    primary = Color(0xFFBE123C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFE4E6),
    onPrimaryContainer = Color(0xFF4C0519),
    secondary = Color(0xFF9D174D),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFCE7F3),
    onSecondaryContainer = Color(0xFF500724),
    tertiary = Color(0xFFE11D48),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFE4E6),
    onTertiaryContainer = Color(0xFF881337),
    canvas = Color(0xFFFAF6F7),
    category = Color(0xFFF3EAEF),
    card = Color(0xFFFFFFFF),
    elevated = Color(0xFFEBE0E6),
    highest = Color(0xFFE3D5DD),
    border = Color(0xFFDECBD5),
    borderStrong = Color(0xFFB899AA),
    textPrimary = Color(0xFF241019),
    textSecondary = Color(0xFF684858),
    inversePrimary = Color(0xFFFB7185)
)

val roseDarkColors = buildDarkScheme(
    primary = Color(0xFFFB7185),
    onPrimary = Color(0xFF3B0614),
    primaryContainer = Color(0xFF521627),
    onPrimaryContainer = Color(0xFFFFE4E6),
    secondary = Color(0xFFF472B6),
    onSecondary = Color(0xFF3B0721),
    secondaryContainer = Color(0xFF4D1734),
    onSecondaryContainer = Color(0xFFFCE7F3),
    tertiary = Color(0xFFFDA4AF),
    onTertiary = Color(0xFF4C0519),
    tertiaryContainer = Color(0xFF5A1B2E),
    onTertiaryContainer = Color(0xFFFFE4E6),
    canvas = Color(0xFF150F12),
    category = Color(0xFF1E151A),
    card = Color(0xFF2A1D24),
    elevated = Color(0xFF36262F),
    border = Color(0xFF402B36),
    borderStrong = Color(0xFF664657),
    textPrimary = Color(0xFFF8EFF3),
    textSecondary = Color(0xFFB594A5),
    inversePrimary = Color(0xFFBE123C)
)

// 6. Monochrome — matches web PREDEFINED_PALETTES.Monochrome
val monochromeLightColors = buildLightScheme(
    primary = Color(0xFF27272A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE4E4E7),
    onPrimaryContainer = Color(0xFF18181B),
    secondary = Color(0xFF52525B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE4E4E7),
    onSecondaryContainer = Color(0xFF27272A),
    tertiary = Color(0xFF3F3F46),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF4F4F5),
    onTertiaryContainer = Color(0xFF18181B),
    canvas = Color(0xFFF9FAFB),
    category = Color(0xFFF2F3F5),
    card = Color(0xFFFFFFFF),
    elevated = Color(0xFFE8EAEE),
    highest = Color(0xFFDFE2E7),
    border = Color(0xFFD4D4D8),
    borderStrong = Color(0xFFA1A1AA),
    textPrimary = Color(0xFF111114),
    textSecondary = Color(0xFF52525B),
    inversePrimary = Color(0xFFE4E4E7)
)

val monochromeDarkColors = buildDarkScheme(
    primary = Color(0xFFE4E4E7),
    onPrimary = Color(0xFF18181B),
    primaryContainer = Color(0xFF2E2E33),
    onPrimaryContainer = Color(0xFFF4F4F5),
    secondary = Color(0xFFA1A1AA),
    onSecondary = Color(0xFF18181B),
    secondaryContainer = Color(0xFF27272A),
    onSecondaryContainer = Color(0xFFE4E4E7),
    tertiary = Color(0xFFD4D4D8),
    onTertiary = Color(0xFF18181B),
    tertiaryContainer = Color(0xFF33333A),
    onTertiaryContainer = Color(0xFFF4F4F5),
    canvas = Color(0xFF0A0A0C),
    category = Color(0xFF131316),
    card = Color(0xFF1C1C21),
    elevated = Color(0xFF26262C),
    border = Color(0xFF2E2E36),
    borderStrong = Color(0xFF52525B),
    textPrimary = Color(0xFFF4F4F5),
    textSecondary = Color(0xFFA1A1AA),
    inversePrimary = Color(0xFF27272A)
)

val predefinedThemeList: List<ThemePaletteDefinition> = listOf(
    ThemePaletteDefinition("Default", defaultLightColors, defaultDarkColors),
    ThemePaletteDefinition("Ocean", oceanLightColors, oceanDarkColors),
    ThemePaletteDefinition("Forest", forestLightColors, forestDarkColors),
    ThemePaletteDefinition("Sunset", sunsetLightColors, sunsetDarkColors),
    ThemePaletteDefinition("Rose", roseLightColors, roseDarkColors),
    ThemePaletteDefinition("Monochrome", monochromeLightColors, monochromeDarkColors)
)

val predefinedThemes: Map<String, Pair<ColorScheme, ColorScheme>> =
    predefinedThemeList.associate { it.id to (it.light to it.dark) }

val quickCustomSwatches: List<Color> = listOf(
    Color(0xFF4F46E5),
    Color(0xFF2563EB),
    Color(0xFF0891B2),
    Color(0xFF059669),
    Color(0xFFCA8A04),
    Color(0xFFEA580C),
    Color(0xFFDC2626),
    Color(0xFF9333EA)
)

private fun rgbToHsl(color: Color): FloatArray {
    val r = color.red
    val g = color.green
    val b = color.blue
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val l = (maxC + minC) / 2f
    if (maxC == minC) {
        return floatArrayOf(0f, 0f, l)
    }
    val d = maxC - minC
    val s = if (l > 0.5f) d / (2f - maxC - minC) else d / (maxC + minC)
    val h = when (maxC) {
        r -> ((g - b) / d + if (g < b) 6f else 0f) / 6f
        g -> ((b - r) / d + 2f) / 6f
        else -> ((r - g) / d + 4f) / 6f
    }
    return floatArrayOf(h * 360f, s, l)
}

private fun hslToColor(h: Float, s: Float, l: Float): Color {
    val hue = ((h % 360f) + 360f) % 360f
    val sat = s.coerceIn(0f, 1f)
    val lig = l.coerceIn(0f, 1f)
    val c = (1f - abs(2f * lig - 1f)) * sat
    val x = c * (1f - abs(((hue / 60f) % 2f) - 1f))
    val m = lig - c / 2f
    val (rn, gn, bn) = when {
        hue < 60f -> Triple(c, x, 0f)
        hue < 120f -> Triple(x, c, 0f)
        hue < 180f -> Triple(0f, c, x)
        hue < 240f -> Triple(0f, x, c)
        hue < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(
        red = (rn + m).coerceIn(0f, 1f),
        green = (gn + m).coerceIn(0f, 1f),
        blue = (bn + m).coerceIn(0f, 1f)
    )
}

private fun contrastRatio(a: Color, b: Color): Float {
    val l1 = a.luminance()
    val l2 = b.luminance()
    val lighter = max(l1, l2)
    val darker = min(l1, l2)
    return (lighter + 0.05f) / (darker + 0.05f)
}

/**
 * Generates a full Material 3 ColorScheme (matching web generateCustomTokens) from a single
 * accent seed color so custom themes always have clean neutral surfaces and WCAG AA contrast.
 */
fun generateCustomColorScheme(seedColor: Color, darkTheme: Boolean): ColorScheme {
    val (hue, sat, _) = rgbToHsl(seedColor)
    val secondaryHue = (hue + 24f) % 360f

    if (!darkTheme) {
        var primaryL = 0.44f
        val primaryS = min(sat, 0.85f)
        var primary = hslToColor(hue, primaryS, primaryL)
        while (contrastRatio(primary, Color.White) < 4.5f && primaryL > 0.22f) {
            primaryL -= 0.02f
            primary = hslToColor(hue, primaryS, primaryL)
        }
        val neutralS = min(sat * 0.16f, 0.12f)
        val secondary = hslToColor(secondaryHue, min(sat * 0.45f, 0.35f), 0.38f)

        return buildLightScheme(
            primary = primary,
            onPrimary = Color.White,
            primaryContainer = hslToColor(hue, min(sat * 0.75f, 0.65f), 0.92f),
            onPrimaryContainer = hslToColor(hue, min(sat * 0.75f, 0.65f), 0.18f),
            secondary = secondary,
            onSecondary = Color.White,
            secondaryContainer = hslToColor(secondaryHue, min(sat * 0.4f, 0.35f), 0.91f),
            onSecondaryContainer = hslToColor(secondaryHue, min(sat * 0.4f, 0.35f), 0.20f),
            tertiary = hslToColor(hue, min(sat * 0.8f, 0.70f), 0.50f),
            onTertiary = Color.White,
            tertiaryContainer = hslToColor(hue, min(sat * 0.7f, 0.60f), 0.94f),
            onTertiaryContainer = hslToColor(hue, min(sat * 0.7f, 0.60f), 0.20f),
            canvas = hslToColor(hue, neutralS, 0.975f),
            category = hslToColor(hue, neutralS, 0.945f),
            card = Color.White,
            elevated = hslToColor(hue, neutralS, 0.91f),
            highest = hslToColor(hue, neutralS, 0.88f),
            border = hslToColor(hue, neutralS * 1.4f, 0.83f),
            borderStrong = hslToColor(hue, neutralS * 1.4f, 0.66f),
            textPrimary = hslToColor(hue, min(sat * 0.2f, 0.16f), 0.11f),
            textSecondary = hslToColor(hue, min(sat * 0.18f, 0.14f), 0.36f),
            inversePrimary = hslToColor(hue, primaryS, 0.72f)
        )
    }

    var primaryL = 0.72f
    val primaryS = min(sat, 0.85f)
    var primary = hslToColor(hue, primaryS, primaryL)
    val darkBase = hslToColor(hue, min(sat * 0.22f, 0.16f), 0.08f)
    while (contrastRatio(primary, darkBase) < 4.8f && primaryL < 0.86f) {
        primaryL += 0.02f
        primary = hslToColor(hue, primaryS, primaryL)
    }
    val onPrimary = if (contrastRatio(primary, Color(0xFF0B0D12)) >= contrastRatio(primary, Color.White)) {
        hslToColor(hue, min(sat * 0.6f, 0.45f), 0.10f)
    } else {
        Color.White
    }
    val neutralS = min(sat * 0.22f, 0.16f)
    val secondary = hslToColor(secondaryHue, min(sat * 0.5f, 0.45f), 0.72f)

    return buildDarkScheme(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = hslToColor(hue, min(sat * 0.55f, 0.45f), 0.24f),
        onPrimaryContainer = hslToColor(hue, min(sat * 0.75f, 0.68f), 0.92f),
        secondary = secondary,
        onSecondary = hslToColor(secondaryHue, min(sat * 0.5f, 0.45f), 0.12f),
        secondaryContainer = hslToColor(secondaryHue, min(sat * 0.4f, 0.32f), 0.22f),
        onSecondaryContainer = hslToColor(secondaryHue, min(sat * 0.5f, 0.45f), 0.90f),
        tertiary = hslToColor(hue, min(sat * 0.75f, 0.68f), 0.78f),
        onTertiary = hslToColor(hue, min(sat * 0.6f, 0.45f), 0.12f),
        tertiaryContainer = hslToColor(hue, min(sat * 0.5f, 0.40f), 0.28f),
        onTertiaryContainer = hslToColor(hue, min(sat * 0.75f, 0.68f), 0.92f),
        canvas = hslToColor(hue, neutralS, 0.07f),
        category = hslToColor(hue, neutralS, 0.11f),
        card = hslToColor(hue, neutralS, 0.155f),
        elevated = hslToColor(hue, neutralS, 0.205f),
        border = hslToColor(hue, neutralS * 1.2f, 0.23f),
        borderStrong = hslToColor(hue, neutralS * 1.2f, 0.38f),
        textPrimary = hslToColor(hue, min(sat * 0.15f, 0.12f), 0.95f),
        textSecondary = hslToColor(hue, min(sat * 0.16f, 0.14f), 0.66f),
        inversePrimary = hslToColor(hue, primaryS, 0.42f)
    )
}

/**
 * Generates a background color by reducing the saturation and adjusting the brightness of the primary color.
 */
fun generateBackgroundColor(primary: Color, isDark: Boolean): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(primary.toArgb(), hsv)
    hsv[1] = if (isDark) hsv[1] * 0.4f else hsv[1] * 0.1f
    hsv[2] = if (isDark) 0.1f else 0.98f
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/**
 * Determines whether a color is light or dark.
 */
fun Color.isLight(): Boolean = this.luminance() > 0.5f
