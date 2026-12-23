package com.amaan.parent.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

val AmaanBlue = Color(0xFF0B5FA5)
val AmaanNavy = Color(0xFF0B2E4F)
val AmaanTeal = Color(0xFF2E7D6B)
val AmaanSurface = Color(0xFFF7F9FC)

private val scheme = lightColorScheme(
    primary = AmaanBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E8F8),
    onPrimaryContainer = AmaanNavy,
    secondary = AmaanTeal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5EDE7),
    onSecondaryContainer = Color(0xFF0B3B32),
    background = AmaanSurface,
    onBackground = Color(0xFF14181D),
    surface = Color.White,
    onSurface = Color(0xFF14181D),
    surfaceVariant = Color(0xFFEDF1F6),
    onSurfaceVariant = Color(0xFF43505C),
    error = Color(0xFFB3261E),
    onError = Color.White
)

@Composable
fun AmaanTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography(),
        shapes = Shapes(
            extraSmall = RoundedCornerShape(6.dp),
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(22.dp)
        ),
        content = content
    )
}
