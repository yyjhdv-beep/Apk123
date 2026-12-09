package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.ui.i18n.AppStrings
import com.example.ui.i18n.EnStrings
import com.example.ui.i18n.LocalAppStrings

@Immutable
data class AetherStatusColors(
  val aetherConnected: Color = StatusAetherConnected,
  val openVpnConnecting: Color = StatusOpenVpnConnecting,
  val openVpnConnected: Color = StatusOpenVpnConnected,
  val openVpnDisconnected: Color = StatusOpenVpnDisconnected,
  val connectionError: Color = StatusConnectionError,
)

val LocalAetherStatusColors = staticCompositionLocalOf { AetherStatusColors() }

private val AetherDarkColorScheme =
  darkColorScheme(
    primary = AetherCyan,
    onPrimary = AetherObsidian,
    primaryContainer = AetherCyanMuted,
    onPrimaryContainer = AetherTextPrimaryDark,
    secondary = AetherIndigo,
    onSecondary = Color.White,
    secondaryContainer = AetherSurfaceVariantDark,
    onSecondaryContainer = AetherIndigoSoft,
    tertiary = StatusOpenVpnConnected,
    onTertiary = AetherObsidian,
    background = AetherObsidian,
    onBackground = AetherTextPrimaryDark,
    surface = AetherSurfaceDark,
    onSurface = AetherTextPrimaryDark,
    surfaceVariant = AetherSurfaceElevated,
    onSurfaceVariant = AetherTextSecondaryDark,
    outline = AetherBorderDark,
    outlineVariant = AetherSurfaceVariantDark,
    error = StatusConnectionError,
    onError = Color.White,
  )

private val AetherLightColorScheme =
  lightColorScheme(
    primary = AetherCyanLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8F3FF),
    onPrimaryContainer = Color(0xFF002A3D),
    secondary = AetherIndigoLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE5E7FF),
    onSecondaryContainer = Color(0xFF1A1B5E),
    tertiary = Color(0xFF059669),
    onTertiary = Color.White,
    background = AetherLightBg,
    onBackground = Color(0xFF0F172A),
    surface = AetherLightSurface,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = AetherLightSurfaceVariant,
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFDC2626),
    onError = Color.White,
  )

val AetherShapes =
  Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
  )

@Composable
fun AetherStTheme(
  darkTheme: Boolean = true,
  strings: AppStrings = EnStrings,
  content: @Composable () -> Unit,
) {
  val colorScheme = if (darkTheme) AetherDarkColorScheme else AetherLightColorScheme
  val layoutDirection = if (strings.isPersian) LayoutDirection.Rtl else LayoutDirection.Ltr
  CompositionLocalProvider(
    LocalAetherStatusColors provides AetherStatusColors(),
    LocalAppStrings provides strings,
    LocalLayoutDirection provides layoutDirection,
  ) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = buildTypography(strings.isPersian),
      shapes = AetherShapes,
      content = content,
    )
  }
}
