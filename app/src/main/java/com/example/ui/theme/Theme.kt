package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.example.performance.PerformanceProfile
import com.example.performance.PerformanceTier

private val DeepSpaceColorScheme =
  darkColorScheme(
    primary = NeonPurple,
    onPrimary = TextPrimary,
    primaryContainer = DeepBlue,
    onPrimaryContainer = TextPrimary,
    secondary = NeonOrange,
    onSecondary = TextPrimary,
    tertiary = NeonCyan,
    onTertiary = DeepSpaceBg,
    background = DeepSpaceBg,
    onBackground = TextPrimary,
    surface = DeepSpaceSurface,
    onSurface = TextPrimary,
    surfaceVariant = DeepSpaceCard,
    onSurfaceVariant = TextSecondary,
    outline = DeepSpaceCardBorder,
    error = NeonRed,
    onError = TextPrimary,
  )

private val AppShapes =
  Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
  )

val LocalPerformanceProfile =
  staticCompositionLocalOf {
    PerformanceProfile.forTier(
      tier = PerformanceTier.MID_RANGE,
      totalRamMb = 4096L,
      cpuCores = 8,
      isLowRamFlag = false,
    )
  }

@Composable
fun MetaAutoProTheme(
  performanceProfile: PerformanceProfile = LocalPerformanceProfile.current,
  content: @Composable () -> Unit,
) {
  CompositionLocalProvider(LocalPerformanceProfile provides performanceProfile) {
    MaterialTheme(
      colorScheme = DeepSpaceColorScheme,
      typography = Typography,
      shapes = AppShapes,
      content = content,
    )
  }
}
