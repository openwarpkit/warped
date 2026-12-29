package org.openwarpkit.warped.ui

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.Appearance

internal val Meteor = Color(0xFFF35E01)
internal val MeteorInk = Color(0xFF151B20)

private val Light =
    lightColorScheme(
        primary = Color(0xFFA83C00),
        onPrimary = Color.White,
        primaryContainer = Meteor,
        onPrimaryContainer = MeteorInk,
        secondary = Color(0xFF775646),
        onSecondary = Color.White,
        secondaryContainer = Meteor,
        onSecondaryContainer = MeteorInk,
        tertiary = Color(0xFF006B53),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFA7F4D7),
        onTertiaryContainer = Color(0xFF002117),
        background = Color(0xFFFFFAF8),
        onBackground = MeteorInk,
        surface = Color(0xFFFFFAF8),
        surfaceDim = Color(0xFFE4DBD6),
        surfaceBright = Color(0xFFFFFAF8),
        surfaceTint = Meteor,
        onSurface = MeteorInk,
        surfaceVariant = Color(0xFFF2E5DD),
        onSurfaceVariant = Color(0xFF58463D),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFFFF4EE),
        surfaceContainer = Color(0xFFF9EDE6),
        surfaceContainerHigh = Color(0xFFF3E6DE),
        surfaceContainerHighest = Color(0xFFECDFD7),
        outline = Color(0xFF806F65),
        outlineVariant = Color(0xFFDAC6BB),
        inverseSurface = Color(0xFF293139),
        inverseOnSurface = Color(0xFFF7F9FA),
        inversePrimary = Color(0xFFFFAB76),
    )

private val Dark =
    darkColorScheme(
        primary = Color(0xFFFFA366),
        onPrimary = Color(0xFF401600),
        primaryContainer = Meteor,
        onPrimaryContainer = MeteorInk,
        secondary = Color(0xFFE6BCA5),
        onSecondary = Color(0xFF432A1E),
        secondaryContainer = Meteor,
        onSecondaryContainer = MeteorInk,
        tertiary = Color(0xFF71DFB7),
        onTertiary = Color(0xFF003827),
        tertiaryContainer = Color(0xFF005139),
        onTertiaryContainer = Color(0xFFA7F4D7),
        background = MeteorInk,
        onBackground = Color(0xFFF2F4F5),
        surface = MeteorInk,
        surfaceDim = Color(0xFF101519),
        surfaceBright = Color(0xFF363F46),
        surfaceTint = Meteor,
        onSurface = Color(0xFFF2F4F5),
        surfaceVariant = Color(0xFF323A40),
        onSurfaceVariant = Color(0xFFC0C8CC),
        surfaceContainerLowest = Color(0xFF101519),
        surfaceContainerLow = Color(0xFF1A2127),
        surfaceContainer = Color(0xFF20282E),
        surfaceContainerHigh = Color(0xFF293137),
        surfaceContainerHighest = Color(0xFF333C42),
        outline = Color(0xFF929EA5),
        outlineVariant = Color(0xFF424C53),
        inverseSurface = Color(0xFFF3E6DE),
        inverseOnSurface = MeteorInk,
        inversePrimary = Color(0xFFA83C00),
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
            Appearance.SYSTEM,
            Appearance.ADAPTIVE -> isSystemInDarkTheme()
            Appearance.LIGHT -> false
            Appearance.DARK -> true
        }
    val colors =
        if (appearance == Appearance.ADAPTIVE && Build.VERSION.SDK_INT >= 31) {
            val context = LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (dark) Dark else Light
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
        colorScheme = colors,
        typography = WarpedType,
        content = content,
    )
}
