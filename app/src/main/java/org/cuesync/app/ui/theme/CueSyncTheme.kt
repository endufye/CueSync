package org.cuesync.app.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object CueColors {
    val BgObsidian = Color(0xFF070A12)
    val SurfaceDark = Color(0xFF0E1424)
    val SurfaceElevated = Color(0xFF151E35)
    val BorderSubtle = Color(0xFF223154)

    val NeonCyan = Color(0xFF00F0FF)
    val NeonViolet = Color(0xFFB026FF)
    val NeonGreen = Color(0xFF00E676)
    val NeonAmber = Color(0xFFFFB300)
    val NeonRed = Color(0xFFFF3B6B)

    val TextPrimary = Color(0xFFEAF2FF)
    val TextSecondary = Color(0xFF8FA3C8)
}

private val CueDarkColorScheme = darkColorScheme(
    primary = CueColors.NeonCyan,
    onPrimary = CueColors.BgObsidian,
    secondary = CueColors.NeonViolet,
    onSecondary = Color.White,
    tertiary = CueColors.NeonGreen,
    onTertiary = CueColors.BgObsidian,
    background = CueColors.BgObsidian,
    onBackground = CueColors.TextPrimary,
    surface = CueColors.SurfaceDark,
    onSurface = CueColors.TextPrimary,
    surfaceVariant = CueColors.SurfaceElevated,
    onSurfaceVariant = CueColors.TextSecondary,
    outline = CueColors.BorderSubtle,
    error = CueColors.NeonRed,
    onError = Color.White
)

@Composable
fun CueSyncTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CueDarkColorScheme,
        content = content
    )
}

@Composable
fun NeonCard(
    modifier: Modifier = Modifier,
    borderColor: Color = CueColors.BorderSubtle,
    containerColor: Color = CueColors.SurfaceDark,
    contentPadding: Dp = 16.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = shape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor)
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor)
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(accentColor.copy(alpha = 0.14f))
            .border(1.dp, accentColor.copy(alpha = 0.45f), shape)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            color = accentColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.4.sp
        )
    }
}
