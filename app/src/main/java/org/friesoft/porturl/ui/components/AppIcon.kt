package org.friesoft.porturl.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import org.friesoft.porturl.R
import org.friesoft.porturl.ui.theme.PortUrlThemeDefaults
import kotlin.math.abs

private val LightMonogramBg = listOf(
    Color(0xFFE0E7FF), // Indigo
    Color(0xFFE0F2FE), // Sky
    Color(0xFFDCFCE7), // Emerald
    Color(0xFFFFEDD5), // Amber
    Color(0xFFFFE4E6), // Rose
    Color(0xFFF3E8FF), // Violet
    Color(0xFFCCFBF1), // Teal
    Color(0xFFFEF3C7)  // Gold
)

private val LightMonogramFg = listOf(
    Color(0xFF3730A3),
    Color(0xFF075985),
    Color(0xFF166534),
    Color(0xFF9A3412),
    Color(0xFF9F1239),
    Color(0xFF6B21A8),
    Color(0xFF115E59),
    Color(0xFF92400E)
)

private val DarkMonogramBg = listOf(
    Color(0xFF272B59),
    Color(0xFF113B56),
    Color(0xFF144026),
    Color(0xFF4F2510),
    Color(0xFF521627),
    Color(0xFF3B1E54),
    Color(0xFF13413F),
    Color(0xFF4A310B)
)

private val DarkMonogramFg = listOf(
    Color(0xFFC7D2FE),
    Color(0xFFBAE6FD),
    Color(0xFFBBF7D0),
    Color(0xFFFED7AA),
    Color(0xFFFECDD3),
    Color(0xFFE9D5FF),
    Color(0xFF99F6E4),
    Color(0xFFFDE68A)
)

/**
 * Renders an application icon from [iconUrl] with SVG support and a clean deterministic
 * monogram fallback whenever no icon is configured or loading fails (replacing BrokenImage).
 */
@Composable
fun AppIcon(
    name: String?,
    iconUrl: String?,
    size: Dp,
    modifier: Modifier = Modifier
) {
    val label = name.orEmpty()
    if (iconUrl.isNullOrBlank()) {
        AppMonogram(name = label, size = size, modifier = modifier)
        return
    }

    val context = LocalContext.current
    val request = remember(iconUrl, context) {
        ImageRequest.Builder(context)
            .data(iconUrl)
            .crossfade(true)
            .build()
    }

    SubcomposeAsyncImage(
        model = request,
        contentDescription = stringResource(id = R.string.application_icon_description, label),
        contentScale = ContentScale.Fit,
        modifier = modifier.size(size),
        loading = {
            AppMonogram(name = label, size = size, showInitials = false)
        },
        error = {
            AppMonogram(name = label, size = size)
        }
    )
}

@Composable
fun AppMonogram(
    name: String,
    size: Dp,
    modifier: Modifier = Modifier,
    showInitials: Boolean = true
) {
    val isDark = PortUrlThemeDefaults.extendedColors.isDark
    val initials = remember(name) { extractInitials(name) }
    val paletteIndex = remember(name) { abs(name.trim().lowercase().hashCode()) % LightMonogramBg.size }
    val bgColor = if (isDark) DarkMonogramBg[paletteIndex] else LightMonogramBg[paletteIndex]
    val fgColor = if (isDark) DarkMonogramFg[paletteIndex] else LightMonogramFg[paletteIndex]
    val cornerRadius = (size * 0.24f)
    val fontSize = (size.value * (if (initials.length > 1) 0.36f else 0.44f)).sp

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(bgColor),
        contentAlignment = Alignment.Center
    ) {
        if (showInitials) {
            Text(
                text = initials,
                color = fgColor,
                fontSize = fontSize,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

private fun extractInitials(name: String): String {
    val words = name.trim()
        .split(Regex("[\\s_-]+"))
        .filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(1).uppercase()
        else -> (words[0].take(1) + words[1].take(1)).uppercase()
    }
}
