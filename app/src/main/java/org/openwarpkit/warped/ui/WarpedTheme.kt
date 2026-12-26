package org.openwarpkit.warped.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.Appearance

private val Light =
    lightColorScheme(
        primary = Color(0xFF3849CA),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFE1E5FF),
        onPrimaryContainer = Color(0xFF16256F),
        secondary = Color(0xFF515B7B),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFE6E9FA),
        onSecondaryContainer = Color(0xFF253156),
        tertiary = Color(0xFF006B5A),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFB5F1DF),
        onTertiaryContainer = Color(0xFF00382F),
        surface = Color(0xFFF9FAFF),
        onSurface = Color(0xFF171B2C),
        onSurfaceVariant = Color(0xFF535C75),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF1F3FC),
        surfaceContainer = Color(0xFFEBEEF9),
        surfaceContainerHigh = Color(0xFFE6E9F6),
        surfaceContainerHighest = Color(0xFFE1E5F2),
        outline = Color(0xFF727D98),
        outlineVariant = Color(0xFFCDD3E7),
        inverseSurface = Color(0xFF262D43),
        inverseOnSurface = Color(0xFFF2F4FF),
        inversePrimary = Color(0xFFBEC7FF),
    )

private val Dark =
    darkColorScheme(
        primary = Color(0xFFA8B6FF),
        onPrimary = Color(0xFF112165),
        primaryContainer = Color(0xFF2D3C79),
        onPrimaryContainer = Color(0xFFE3E7FF),
        secondary = Color(0xFFBAC4E1),
        onSecondary = Color(0xFF232C44),
        secondaryContainer = Color(0xFF303952),
        onSecondaryContainer = Color(0xFFE1E7FC),
        tertiary = Color(0xFF6FE1C0),
        onTertiary = Color(0xFF073A30),
        tertiaryContainer = Color(0xFF0C5044),
        onTertiaryContainer = Color(0xFFB5F1DF),
        surface = Color(0xFF111521),
        onSurface = Color(0xFFF0F1FA),
        onSurfaceVariant = Color(0xFFB4BBD1),
        surfaceContainerLowest = Color(0xFF0D101A),
        surfaceContainerLow = Color(0xFF181D2D),
        surfaceContainer = Color(0xFF1F2434),
        surfaceContainerHigh = Color(0xFF262C3F),
        surfaceContainerHighest = Color(0xFF32384C),
        outline = Color(0xFF8993B0),
        outlineVariant = Color(0xFF40485E),
        inverseSurface = Color(0xFFDFE6FF),
        inverseOnSurface = Color(0xFF111521),
        inversePrimary = Color(0xFF3849CA),
    )

private val Inter = FontFamily(Font(R.font.inter))

private fun textStyle(size: Int, height: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(
        fontFamily = Inter,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = height.sp,
        letterSpacing = 0.sp,
    )

private val WarpedType =
    Typography(
        headlineSmall = textStyle(24, 32, FontWeight.SemiBold),
        titleLarge = textStyle(22, 28, FontWeight.SemiBold),
        titleMedium = textStyle(17, 24, FontWeight.Medium),
        titleSmall = textStyle(14, 20, FontWeight.SemiBold),
        bodyLarge = textStyle(16, 24),
        bodyMedium = textStyle(14, 20),
        bodySmall = textStyle(12, 18),
        labelLarge = textStyle(14, 20, FontWeight.SemiBold),
        labelMedium = textStyle(12, 16, FontWeight.Medium),
    )

@Composable
internal fun WarpedTheme(appearance: Appearance, content: @Composable () -> Unit) {
    val dark =
        when (appearance) {
            Appearance.SYSTEM -> isSystemInDarkTheme()
            Appearance.LIGHT -> false
            Appearance.DARK -> true
        }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            (view.context as? Activity)?.window?.let { window ->
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(
        colorScheme = if (dark) Dark else Light,
        typography = WarpedType,
        content = content,
    )
}
