package com.example.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.performance.PerformanceTier

fun Modifier.appleGlassSurface(
  shape: Shape,
  tier: PerformanceTier,
  tintColor: Color = DeepSpaceCard,
  borderBrush: Brush? = null,
  borderColor: Color = GlassBorder,
  borderWidth: Dp = 1.dp,
  elevation: Dp = 0.dp,
  glowColor: Color = Color.Transparent,
): Modifier {
  val effectiveAlpha =
    when (tier) {
      PerformanceTier.HIGH_END -> 0.80f
      PerformanceTier.MID_RANGE -> 0.88f
      PerformanceTier.LOW_END -> 0.96f
    }

  val baseBrush =
    if (tier == PerformanceTier.LOW_END) {
      Brush.verticalGradient(listOf(tintColor, tintColor))
    } else {
      Brush.verticalGradient(
        listOf(
          tintColor.copy(alpha = (effectiveAlpha + 0.08f).coerceAtMost(1f)),
          DeepSpaceSurface.copy(alpha = effectiveAlpha),
        )
      )
    }

  var m = this
  if (elevation > 0.dp && tier != PerformanceTier.LOW_END) {
    val spot = if (glowColor != Color.Transparent) glowColor else NeonPurple
    m = m.shadow(
      elevation = if (tier == PerformanceTier.HIGH_END) elevation else elevation * 0.5f,
      shape = shape,
      ambientColor = spot.copy(alpha = 0.35f),
      spotColor = spot.copy(alpha = 0.45f),
    )
  }

  m = m.clip(shape).background(baseBrush)

  m =
    if (borderBrush != null) {
      m.border(borderWidth, borderBrush, shape)
    } else {
      m.border(borderWidth, borderColor, shape)
    }

  if (tier == PerformanceTier.HIGH_END) {
    m =
      m.drawBehind {
        // Crisp iOS top specular highlight edge
        drawLine(
          color = Color.White.copy(alpha = 0.09f),
          start = Offset(size.width * 0.06f, 1.dp.toPx()),
          end = Offset(size.width * 0.94f, 1.dp.toPx()),
          strokeWidth = 1.dp.toPx(),
        )
      }
  }
  return m
}

fun Modifier.pressableScale(
  enabled: Boolean = true,
  pressedScale: Float = 0.97f,
  onClick: () -> Unit,
): Modifier = composed {
  val profile = LocalPerformanceProfile.current
  val interactionSource = remember { MutableInteractionSource() }
  val isPressed by interactionSource.collectIsPressedAsState()
  val scale by
    animateFloatAsState(
      targetValue = if (enabled && isPressed && profile.enableSpringMotion) pressedScale else 1f,
      animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
      label = "press_scale",
    )

  this
    .graphicsLayer {
      if (profile.enableSpringMotion) {
        scaleX = scale
        scaleY = scale
      }
    }
    .clickable(
      enabled = enabled,
      interactionSource = interactionSource,
      indication = ripple(bounded = true),
      onClick = onClick,
    )
}
