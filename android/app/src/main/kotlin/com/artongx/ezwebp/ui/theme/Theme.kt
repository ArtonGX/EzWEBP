package com.artongx.ezwebp.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.artongx.ezwebp.data.ThemeMode

val LocalEzColors = staticCompositionLocalOf { DarkEzColors }

object EzTheme {
    val colors: EzWebpColors
        @Composable
        @ReadOnlyComposable
        get() = LocalEzColors.current
}

@Composable
fun EzWebpTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit,
) {
    val ez = when (themeMode) {
        ThemeMode.OLED -> OledEzColors
        ThemeMode.LIGHT -> LightEzColors
        ThemeMode.DARK -> DarkEzColors
    }

    val colorScheme = if (ez.isDark) {
        darkColorScheme(
            primary = ez.primary,
            onPrimary = ez.primaryInk,
            secondary = ez.fresh,
            onSecondary = ez.primaryInk,
            background = ez.bg,
            onBackground = ez.ink,
            surface = ez.surface,
            onSurface = ez.ink,
            surfaceVariant = ez.surfaceSubtle,
            onSurfaceVariant = ez.inkSecondary,
            outline = ez.border,
            outlineVariant = ez.borderStrong,
            error = ez.danger,
        )
    } else {
        lightColorScheme(
            primary = ez.primary,
            onPrimary = ez.primaryInk,
            secondary = ez.fresh,
            onSecondary = ez.primaryInk,
            background = ez.bg,
            onBackground = ez.ink,
            surface = ez.surface,
            onSurface = ez.ink,
            surfaceVariant = ez.surfaceSubtle,
            onSurfaceVariant = ez.inkSecondary,
            outline = ez.border,
            outlineVariant = ez.borderStrong,
            error = ez.danger,
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !ez.isDark
            controller.isAppearanceLightNavigationBars = !ez.isDark
        }
    }

    CompositionLocalProvider(LocalEzColors provides ez) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content,
        )
    }
}
