package ru.vsdiary.custom.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import ru.vsdiary.custom.data.AppStyle
import ru.vsdiary.custom.data.ThemeConfig

@Composable
fun VsDiaryTheme(
    config: ThemeConfig,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val accent = Color(config.accentHex)

    val colorScheme = when {
        config.style == AppStyle.MATERIAL_3 && config.useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            dynamicDarkColorScheme(context)
        }
        config.style == AppStyle.MATERIAL_3 -> {
            darkColorScheme(
                primary = accent,
                onPrimary = Color.Black,
                secondary = accent.copy(alpha = 0.8f),
                background = if (config.pureBlackBg) Color(0xFF0A0A0D) else Color(0xFF141318),
                surface = Color(0xFF1C1B22),
                surfaceVariant = Color(0xFF282631),
                onBackground = Color(0xFFF4F4F6),
                onSurface = Color(0xFFF4F4F6),
                onSurfaceVariant = Color(0xFFABA9B5),
                outline = Color(0xFF393744)
            )
        }
        config.style == AppStyle.AMOLED_NEON -> {
            darkColorScheme(
                primary = accent,
                onPrimary = Color.White,
                secondary = accent,
                background = Color(0xFF000000),
                surface = Color(0xFF0D0D10),
                surfaceVariant = Color(0xFF17171C),
                onBackground = Color(0xFFFFFFFF),
                onSurface = Color(0xFFFFFFFF),
                onSurfaceVariant = Color(0xFF8A8A94),
                outline = accent.copy(alpha = 0.4f)
            )
        }
        else -> {
            darkColorScheme(
                primary = Color(0xFFFFFFFF),
                onPrimary = Color(0xFF000000),
                secondary = accent,
                background = Color(0xFF000000),
                surface = Color(0xFF111111),
                surfaceVariant = Color(0xFF1B1B1D),
                onBackground = Color(0xFFFFFFFF),
                onSurface = Color(0xFFFFFFFF),
                onSurfaceVariant = Color(0xFF7D7D82),
                outline = Color(0xFF2C2C2E)
            )
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
