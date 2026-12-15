package com.example.ui

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.engine.TabRuntimeBridge
import com.example.model.TabSlotState
import com.example.ui.theme.DeepSpaceBg
import com.example.ui.theme.DeepSpaceCard
import com.example.ui.theme.DeepSpaceSurface
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.LocalPerformanceProfile
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonGreen
import com.example.ui.theme.NeonOrange
import com.example.ui.theme.NeonPurple
import com.example.ui.theme.NeonRed
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.pressableScale

@Composable
fun WebGridScreen(
  tabStates: List<TabSlotState>,
  zoomedTabIndex: Int?,
  isGridVisible: Boolean,
  tabBridge: TabRuntimeBridge,
  onRunTab: (Int) -> Unit,
  onStopTab: (Int) -> Unit,
  onWipeTab: (Int) -> Unit,
  onToggleZoom: (Int) -> Unit,
  onExitZoom: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(enabled = isGridVisible && zoomedTabIndex != null) {
    onExitZoom()
  }

  BoxWithConstraints(
    modifier =
      modifier
        .fillMaxSize()
        .padding(horizontal = 8.dp, vertical = 4.dp)
  ) {
    val compactLabels = maxWidth < 380.dp && zoomedTabIndex == null
    val gridGap = if (zoomedTabIndex == null) 8.dp else 0.dp

    // 1x1 hidden worker container keeps JS timers running unthrottled
    AndroidView(
      factory = {
        tabBridge.getWorkerContainer().also { parent ->
          (parent.parent as? ViewGroup)?.removeView(parent)
        }
      },
      modifier = Modifier.size(1.dp).alpha(0.01f),
    )

    // Keep all 4 WebView quadrants permanently mounted so zooming or switching nav tabs
    // never destroys, blanks, or reloads a running WebView.
    Column(
      modifier = Modifier.fillMaxSize(),
      verticalArrangement = Arrangement.spacedBy(gridGap),
    ) {
      val topRowVisible = zoomedTabIndex == null || zoomedTabIndex == 0 || zoomedTabIndex == 1
      val bottomRowVisible = zoomedTabIndex == null || zoomedTabIndex == 2 || zoomedTabIndex == 3

      // Top Row (T1, T2)
      Row(
        modifier =
          Modifier
            .fillMaxWidth()
            .then(if (topRowVisible) Modifier.weight(1f) else Modifier.height(1.dp).alpha(0.01f)),
        horizontalArrangement = Arrangement.spacedBy(gridGap),
      ) {
        val t1Weight =
          when (zoomedTabIndex) {
            null -> 1f
            0 -> 1f
            else -> 0.0001f
          }
        val t2Weight =
          when (zoomedTabIndex) {
            null -> 1f
            1 -> 1f
            else -> 0.0001f
          }
        key(0) {
          TabQuadrantCell(
            slot = tabStates[0],
            isZoomed = zoomedTabIndex == 0,
            isHidden = zoomedTabIndex != null && zoomedTabIndex != 0,
            compactLabels = compactLabels,
            tabBridge = tabBridge,
            onRun = { onRunTab(0) },
            onStop = { onStopTab(0) },
            onWipe = { onWipeTab(0) },
            onZoom = { onToggleZoom(0) },
            modifier =
              if (zoomedTabIndex == 1) Modifier.width(1.dp).fillMaxHeight().alpha(0.01f)
              else Modifier.weight(t1Weight).fillMaxSize(),
          )
        }
        key(1) {
          TabQuadrantCell(
            slot = tabStates[1],
            isZoomed = zoomedTabIndex == 1,
            isHidden = zoomedTabIndex != null && zoomedTabIndex != 1,
            compactLabels = compactLabels,
            tabBridge = tabBridge,
            onRun = { onRunTab(1) },
            onStop = { onStopTab(1) },
            onWipe = { onWipeTab(1) },
            onZoom = { onToggleZoom(1) },
            modifier =
              if (zoomedTabIndex == 0) Modifier.width(1.dp).fillMaxHeight().alpha(0.01f)
              else Modifier.weight(t2Weight).fillMaxSize(),
          )
        }
      }

      // Bottom Row (T3, T4)
      Row(
        modifier =
          Modifier
            .fillMaxWidth()
            .then(if (bottomRowVisible) Modifier.weight(1f) else Modifier.height(1.dp).alpha(0.01f)),
        horizontalArrangement = Arrangement.spacedBy(gridGap),
      ) {
        val t3Weight =
          when (zoomedTabIndex) {
            null -> 1f
            2 -> 1f
            else -> 0.0001f
          }
        val t4Weight =
          when (zoomedTabIndex) {
            null -> 1f
            3 -> 1f
            else -> 0.0001f
          }
        key(2) {
          TabQuadrantCell(
            slot = tabStates[2],
            isZoomed = zoomedTabIndex == 2,
            isHidden = zoomedTabIndex != null && zoomedTabIndex != 2,
            compactLabels = compactLabels,
            tabBridge = tabBridge,
            onRun = { onRunTab(2) },
            onStop = { onStopTab(2) },
            onWipe = { onWipeTab(2) },
            onZoom = { onToggleZoom(2) },
            modifier =
              if (zoomedTabIndex == 3) Modifier.width(1.dp).fillMaxHeight().alpha(0.01f)
              else Modifier.weight(t3Weight).fillMaxSize(),
          )
        }
        key(3) {
          TabQuadrantCell(
            slot = tabStates[3],
            isZoomed = zoomedTabIndex == 3,
            isHidden = zoomedTabIndex != null && zoomedTabIndex != 3,
            compactLabels = compactLabels,
            tabBridge = tabBridge,
            onRun = { onRunTab(3) },
            onStop = { onStopTab(3) },
            onWipe = { onWipeTab(3) },
            onZoom = { onToggleZoom(3) },
            modifier =
              if (zoomedTabIndex == 2) Modifier.width(1.dp).fillMaxHeight().alpha(0.01f)
              else Modifier.weight(t4Weight).fillMaxSize(),
          )
        }
      }
    }
  }
}

@Composable
private fun TabQuadrantCell(
  slot: TabSlotState,
  isZoomed: Boolean,
  isHidden: Boolean,
  compactLabels: Boolean,
  tabBridge: TabRuntimeBridge,
  onRun: () -> Unit,
  onStop: () -> Unit,
  onWipe: () -> Unit,
  onZoom: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val profile = LocalPerformanceProfile.current
  val hasError = slot.lastError != null

  val borderBrush =
    when {
      hasError -> Brush.linearGradient(listOf(NeonRed.copy(alpha = 0.85f), NeonOrange.copy(alpha = 0.65f)))
      slot.isRunning -> Brush.linearGradient(listOf(NeonOrange, NeonPurple))
      isZoomed -> Brush.linearGradient(listOf(NeonPurple, NeonCyan))
      else -> Brush.linearGradient(listOf(NeonPurple.copy(alpha = 0.25f), NeonCyan.copy(alpha = 0.18f)))
    }

  val cardShape = RoundedCornerShape(14.dp)

  Column(
    modifier =
      modifier
        .clip(cardShape)
        .background(DeepSpaceBg)
        .border(1.dp, borderBrush, cardShape)
        .testTag("tab_cell_t${slot.tabIndex + 1}")
  ) {
    if (!isHidden) {
      val indicatorColor by
        animateColorAsState(
          targetValue =
            when {
              hasError -> NeonRed
              slot.isRunning -> NeonOrange
              slot.isWorkerReady -> NeonGreen
              else -> TextMuted
            },
          animationSpec = tween(if (profile.enableSpringMotion) 200 else 0),
          label = "tab_dot_${slot.tabIndex}",
        )

      val headerGlowMod =
        if (profile.enableNeonGlow) {
          Modifier.drawBehind {
            val cornerGlow =
              when {
                hasError -> NeonRed
                slot.isRunning -> NeonOrange
                else -> NeonPurple
              }
            drawCircle(
              brush = Brush.radialGradient(listOf(cornerGlow.copy(alpha = 0.16f), Color.Transparent)),
              center = Offset(0f, 0f),
              radius = size.height * 1.6f,
            )
          }
        } else {
          Modifier
        }

      // Compact Glass Toolbar: [T1 • step] [Run/Stop] [Wipe] [Zoom]
      Row(
        modifier =
          Modifier
            .fillMaxWidth()
            .background(
              if (profile.enableNeonGlow) {
                Brush.verticalGradient(listOf(DeepSpaceCard, DeepSpaceSurface))
              } else {
                Brush.verticalGradient(listOf(DeepSpaceCard, DeepSpaceCard))
              }
            )
            .then(headerGlowMod)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          modifier = Modifier.weight(1f).padding(end = 3.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(indicatorColor))
          Text(
            text = slot.label,
            style = MaterialTheme.typography.labelMedium,
            color = TextPrimary,
            fontWeight = FontWeight.Bold,
          )
          if (!compactLabels || isZoomed) {
            Text(
              text = slot.currentStep,
              style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
              color = if (slot.isRunning) NeonOrange else TextSecondary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        Row(
          horizontalArrangement = Arrangement.spacedBy(3.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          MiniTabActionChip(
            label =
              if (slot.isRunning) stringResource(R.string.action_stop)
              else stringResource(R.string.action_run),
            accent = if (slot.isRunning) NeonRed else NeonGreen,
            onClick = if (slot.isRunning) onStop else onRun,
            modifier = Modifier.testTag("tab_run_t${slot.tabIndex + 1}"),
          )
          MiniTabActionChip(
            label = stringResource(R.string.action_wipe),
            accent = NeonOrange,
            onClick = onWipe,
            modifier = Modifier.testTag("tab_wipe_t${slot.tabIndex + 1}"),
          )
          MiniTabActionChip(
            label =
              if (isZoomed) stringResource(R.string.action_unzoom)
              else stringResource(R.string.action_zoom),
            accent = if (isZoomed) NeonCyan else NeonPurple,
            onClick = onZoom,
            modifier = Modifier.testTag("tab_zoom_t${slot.tabIndex + 1}"),
          )
        }
      }

      if (slot.isLoading) {
        LinearProgressIndicator(
          progress = { (slot.pageProgress / 100f).coerceIn(0.06f, 1f) },
          color = NeonCyan,
          trackColor = DeepSpaceBg,
          modifier = Modifier.fillMaxWidth().height(2.dp),
        )
      }

      if (hasError) {
        Row(
          modifier =
            Modifier
              .fillMaxWidth()
              .background(NeonRed.copy(alpha = 0.14f))
              .padding(horizontal = 8.dp, vertical = 3.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Icon(
            imageVector = Icons.Default.ErrorOutline,
            contentDescription = null,
            tint = NeonRed,
            modifier = Modifier.size(12.dp),
          )
          Text(
            text = slot.lastError.orEmpty(),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
            color = NeonRed,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }

    // Mounted WebView Container (NEVER wrapped in blur/shadow/alpha modifiers)
    Box(
      modifier =
        Modifier
          .fillMaxWidth()
          .weight(1f)
          .background(DeepSpaceBg)
    ) {
      AndroidView(
        factory = {
          tabBridge.getPageContainer(slot.tabIndex).also { container ->
            (container.parent as? ViewGroup)?.removeView(container)
          }
        },
        modifier = Modifier.fillMaxSize(),
      )

      if (!isHidden && (slot.currentUrl.isBlank() || slot.currentUrl == "about:blank")) {
        Box(
          modifier = Modifier.fillMaxSize().background(DeepSpaceBg.copy(alpha = 0.72f)),
          contentAlignment = Alignment.Center,
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(10.dp),
          ) {
            Box(
              modifier =
                Modifier
                  .size(34.dp)
                  .clip(RoundedCornerShape(11.dp))
                  .background(DeepSpaceCard)
                  .border(
                    1.dp,
                    Brush.linearGradient(listOf(NeonPurple.copy(alpha = 0.55f), NeonCyan.copy(alpha = 0.45f))),
                    RoundedCornerShape(11.dp),
                  ),
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                imageVector = Icons.Default.Language,
                contentDescription = null,
                tint = if (slot.isWorkerReady) NeonCyan else TextMuted,
                modifier = Modifier.size(18.dp),
              )
            }
            Text(
              text =
                if (slot.isWorkerReady) "${slot.label} Ready to automate"
                else "${slot.label} Warming engine...",
              style = MaterialTheme.typography.labelMedium,
              color = TextPrimary,
              fontWeight = FontWeight.SemiBold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            if (isZoomed) {
              Text(
                text = "Tap Run or Start Automation to launch",
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun MiniTabActionChip(
  label: String,
  accent: Color,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier =
      modifier
        .heightIn(min = 26.dp)
        .clip(RoundedCornerShape(8.dp))
        .background(accent.copy(alpha = 0.16f))
        .border(1.dp, accent.copy(alpha = 0.62f), RoundedCornerShape(8.dp))
        .pressableScale(pressedScale = 0.94f, onClick = onClick)
        .padding(horizontal = 6.dp, vertical = 4.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
      color = accent,
      fontWeight = FontWeight.Bold,
      maxLines = 1,
    )
  }
}
