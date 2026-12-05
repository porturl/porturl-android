package org.friesoft.porturl.ui.theme

import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.friesoft.porturl.data.model.ColorSource
import org.friesoft.porturl.data.model.ThemeMode
import org.friesoft.porturl.data.model.UserPreferences

private val PortUrlShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(16.dp)
)

val LocalPortUrlColors = staticCompositionLocalOf {
    PortUrlExtendedColors(
        categoryContainer = defaultLightColors.surfaceContainerLow,
        cardContainer = defaultLightColors.surfaceContainerLowest,
        iconContainer = defaultLightColors.surfaceContainer,
        isDark = false
    )
}

object PortUrlThemeDefaults {
    val extendedColors: PortUrlExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalPortUrlColors.current
}

/**
 * The main theme for the PortURL application, unified with the Web theme system.
 *
 * Supports System (Material You dynamic colors), Predefined palettes (Indigo, Ocean, Forest,
 * Sunset, Rose, Monochrome), and Custom single-accent palettes in both Light and Dark modes,
 * while syncing edge-to-edge system bar icon contrast.
 */
@Composable
fun PortUrlTheme(
    userPreferences: UserPreferences,
    content: @Composable () -> Unit
) {
    val darkTheme = when (userPreferences.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val activity = LocalActivity.current as? ComponentActivity
    DisposableEffect(activity, darkTheme) {
        activity?.enableEdgeToEdge(
            statusBarStyle = if (darkTheme) {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            },
            navigationBarStyle = if (darkTheme) {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            }
        )
        onDispose {}
    }

    val colorScheme = when (userPreferences.colorSource) {
        ColorSource.SYSTEM -> {
            val context = LocalContext.current
            if (darkTheme) {
                dynamicDarkColorScheme(context)
            } else {
                dynamicLightColorScheme(context)
            }
        }
        ColorSource.PREDEFINED -> {
            val (light, dark) = predefinedThemes[userPreferences.predefinedColorName]
                ?: (defaultLightColors to defaultDarkColors)
            if (darkTheme) dark else light
        }
        ColorSource.CUSTOM -> {
            userPreferences.customColors?.let { custom ->
                generateCustomColorScheme(Color(custom.primary), darkTheme)
            } ?: (if (darkTheme) defaultDarkColors else defaultLightColors)
        }
    }

    val extendedColors = PortUrlExtendedColors(
        categoryContainer = colorScheme.surfaceContainerLow,
        cardContainer = if (darkTheme) colorScheme.surfaceContainerHigh else colorScheme.surfaceContainerLowest,
        iconContainer = if (darkTheme) colorScheme.surfaceContainerHighest else colorScheme.surfaceContainer,
        isDark = darkTheme
    )

    CompositionLocalProvider(LocalPortUrlColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = PortUrlShapes,
            content = content
        )
    }
}
