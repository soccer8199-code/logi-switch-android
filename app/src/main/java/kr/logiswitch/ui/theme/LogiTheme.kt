package kr.logiswitch.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object LogiColors {
    val Background = Color(0xFF121418)
    val Card = Color(0xFF1B1F26)
    val Elevated = Color(0xFF242933)
    val Border = Color(0xFF2D3442)
    val BorderActive = Color(0xFF00B8FC)

    val Cyan = Color(0xFF00B8FC)
    val Mint = Color(0xFF00E5B0)
    val Amber = Color(0xFFFFB547)
    val Coral = Color(0xFFFF6B6B)

    val TextPrimary = Color(0xFFF3F5F8)
    val TextSecondary = Color(0xFF9AA4B2)
    val TextMuted = Color(0xFF6B7484)
}

private val LogiDarkColorScheme = darkColorScheme(
    primary = LogiColors.Cyan,
    onPrimary = Color(0xFF061620),
    primaryContainer = Color(0xFF0F2C3D),
    onPrimaryContainer = LogiColors.Cyan,
    secondary = LogiColors.Mint,
    onSecondary = Color(0xFF041D16),
    secondaryContainer = Color(0xFF0E2E26),
    onSecondaryContainer = LogiColors.Mint,
    background = LogiColors.Background,
    onBackground = LogiColors.TextPrimary,
    surface = LogiColors.Card,
    onSurface = LogiColors.TextPrimary,
    surfaceVariant = LogiColors.Elevated,
    onSurfaceVariant = LogiColors.TextSecondary,
    outline = LogiColors.Border,
    error = LogiColors.Coral,
    onError = Color(0xFF230A0A)
)

@Composable
fun LogiSwitchTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LogiDarkColorScheme,
        content = content
    )
}
