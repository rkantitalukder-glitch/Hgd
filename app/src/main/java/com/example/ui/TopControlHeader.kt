package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.CountryOption
import com.example.model.TabSlotState
import com.example.performance.PerformanceTier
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
import com.example.ui.theme.SpaceGroteskFont
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.appleGlassSurface
import com.example.ui.theme.pressableScale

private enum class AutomationButtonPhase {
  IDLE,
  STARTING,
  RUNNING,
  COMPLETED,
  ERROR,
}

@Composable
fun TopControlHeader(
  password: String,
  country: CountryOption,
  tabStates: List<TabSlotState>,
  controlsExpanded: Boolean,
  showControlsPanel: Boolean,
  onToggleControls: () -> Unit,
  onPasswordChange: (String) -> Unit,
  onCountrySelected: (CountryOption) -> Unit,
  onStartAll: () -> Unit,
  onStopAll: () -> Unit,
  onSelectTabSlot: (Int) -> Unit,
) {
  val profile = LocalPerformanceProfile.current
  val anyRunning = tabStates.any { it.isRunning }
  val anyError = tabStates.any { it.lastError != null }
  val readyColor by
    animateColorAsState(
      targetValue =
        when {
          anyRunning -> NeonOrange
          anyError -> NeonRed
          else -> NeonGreen
        },
      animationSpec = tween(if (profile.enableSpringMotion) 220 else 0),
      label = "ready_glow",
    )

  val pulseAlpha =
    if (profile.enableNeonGlow) {
      val transition = rememberInfiniteTransition(label = "header_pulse")
      val anim by
        transition.animateFloat(
          initialValue = 0.55f,
          targetValue = 1f,
          animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
          label = "dot_pulse",
        )
      anim
    } else {
      1f
    }

  Column(
    modifier =
      Modifier
        .fillMaxWidth()
        .background(
          Brush.verticalGradient(
            colors = listOf(DeepSpaceSurface, DeepSpaceBg),
          )
        )
        .padding(horizontal = 12.dp, vertical = 6.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Column(
      modifier = Modifier.widthIn(max = 840.dp).fillMaxWidth(),
    ) {
      // Control Center Top Bar
      Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
          Box(
            modifier =
              Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(
                  Brush.linearGradient(listOf(NeonPurple, NeonCyan.copy(alpha = 0.85f), NeonOrange))
                )
                .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              text = "M",
              fontFamily = SpaceGroteskFont,
              fontWeight = FontWeight.Bold,
              fontSize = 14.sp,
              color = TextPrimary,
            )
          }
          Text(
            text = "META AUTO PRO",
            style =
              TextStyle(
                fontFamily = SpaceGroteskFont,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                letterSpacing = 1.1.sp,
                brush = Brush.horizontalGradient(listOf(NeonPurple, NeonCyan, NeonOrange)),
              ),
            modifier = Modifier.testTag("app_brand_title"),
          )
        }

        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          // Glowing READY / RUNNING Pill
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier =
              Modifier
                .testTag("ready_status_badge")
                .appleGlassSurface(
                  shape = RoundedCornerShape(999.dp),
                  tier = profile.tier,
                  tintColor = readyColor.copy(alpha = 0.16f),
                  borderColor = readyColor.copy(alpha = 0.65f),
                  elevation = if (profile.enableNeonGlow) 6.dp else 0.dp,
                  glowColor = readyColor,
                )
                .padding(horizontal = 10.dp, vertical = 5.dp),
          ) {
            Box(
              modifier =
                Modifier
                  .size(7.dp)
                  .alpha(pulseAlpha)
                  .clip(CircleShape)
                  .background(readyColor)
            )
            Icon(
              imageVector = Icons.Default.Bolt,
              contentDescription = null,
              tint = readyColor,
              modifier = Modifier.size(13.dp),
            )
            Text(
              text =
                if (anyRunning) stringResource(R.string.running_badge)
                else stringResource(R.string.ready_badge),
              style = MaterialTheme.typography.labelMedium,
              color = readyColor,
              fontWeight = FontWeight.Bold,
            )
          }

          if (showControlsPanel) {
            IconButton(
              onClick = onToggleControls,
              modifier = Modifier.size(48.dp).testTag("toggle_controls_button"),
            ) {
              Icon(
                imageVector = if (controlsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = "Toggle control panel",
                tint = TextSecondary,
              )
            }
          }
        }
      }

      if (showControlsPanel) {
        AnimatedVisibility(
          visible = controlsExpanded,
          enter =
            if (profile.enableSpringMotion) expandVertically(tween(220)) + fadeIn(tween(180))
            else expandVertically(tween(0)),
          exit =
            if (profile.enableSpringMotion) shrinkVertically(tween(180)) + fadeOut(tween(140))
            else shrinkVertically(tween(0)),
        ) {
          ControlPanelCard(
            password = password,
            country = country,
            tabStates = tabStates,
            anyRunning = anyRunning,
            onPasswordChange = onPasswordChange,
            onCountrySelected = onCountrySelected,
            onStartAll = onStartAll,
            onStopAll = onStopAll,
            onSelectTabSlot = onSelectTabSlot,
          )
        }
      }
    }
  }
}

@Composable
private fun ControlPanelCard(
  password: String,
  country: CountryOption,
  tabStates: List<TabSlotState>,
  anyRunning: Boolean,
  onPasswordChange: (String) -> Unit,
  onCountrySelected: (CountryOption) -> Unit,
  onStartAll: () -> Unit,
  onStopAll: () -> Unit,
  onSelectTabSlot: (Int) -> Unit,
) {
  val profile = LocalPerformanceProfile.current
  val focusManager = LocalFocusManager.current
  val keyboardController = LocalSoftwareKeyboardController.current
  var passwordVisible by remember { mutableStateOf(false) }

  val runningCount = tabStates.count { it.isRunning }
  val completedTotal = tabStates.sumOf { it.completedCount }
  val anyError = tabStates.any { it.lastError != null }
  val anyStarting =
    tabStates.any {
      it.isRunning &&
        (it.currentStep.equals("starting", ignoreCase = true) ||
          it.currentStep.equals("idle", ignoreCase = true))
    }

  val buttonPhase =
    when {
      anyRunning && anyStarting -> AutomationButtonPhase.STARTING
      anyRunning -> AutomationButtonPhase.RUNNING
      anyError -> AutomationButtonPhase.ERROR
      completedTotal > 0 -> AutomationButtonPhase.COMPLETED
      else -> AutomationButtonPhase.IDLE
    }

  Column(
    modifier =
      Modifier
        .fillMaxWidth()
        .padding(top = 4.dp)
        .appleGlassSurface(
          shape = RoundedCornerShape(18.dp),
          tier = profile.tier,
          tintColor = DeepSpaceCard,
          borderBrush =
            Brush.linearGradient(
              listOf(
                NeonPurple.copy(alpha = 0.50f),
                NeonCyan.copy(alpha = 0.30f),
                NeonOrange.copy(alpha = 0.45f),
              )
            ),
          elevation = if (profile.enableNeonGlow) 10.dp else 0.dp,
          glowColor = NeonPurple,
        )
        .padding(11.dp),
    verticalArrangement = Arrangement.spacedBy(9.dp),
  ) {
    // iOS-Style Glass Password Input Field
    OutlinedTextField(
      value = password,
      onValueChange = onPasswordChange,
      singleLine = true,
      label = {
        Text(
          text = stringResource(R.string.account_password_label),
          style = MaterialTheme.typography.bodySmall,
        )
      },
      placeholder = {
        Text(
          text = stringResource(R.string.account_password_hint),
          style = MaterialTheme.typography.bodySmall,
          color = TextMuted,
        )
      },
      leadingIcon = {
        Icon(
          imageVector = Icons.Default.Key,
          contentDescription = null,
          tint = NeonCyan,
          modifier = Modifier.size(18.dp),
        )
      },
      trailingIcon = {
        IconButton(
          onClick = { passwordVisible = !passwordVisible },
          modifier = Modifier.size(48.dp).testTag("password_visibility_button"),
        ) {
          Icon(
            imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
            contentDescription = stringResource(R.string.cd_toggle_password),
            tint = TextSecondary,
            modifier = Modifier.size(18.dp),
          )
        }
      },
      visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
      keyboardOptions =
        KeyboardOptions(
          keyboardType = KeyboardType.Password,
          imeAction = ImeAction.Done,
        ),
      keyboardActions =
        KeyboardActions(
          onDone = {
            keyboardController?.hide()
            focusManager.clearFocus()
          }
        ),
      textStyle = MaterialTheme.typography.bodyMedium.copy(color = TextPrimary),
      colors =
        OutlinedTextFieldDefaults.colors(
          focusedBorderColor = NeonCyan,
          unfocusedBorderColor = GlassBorder,
          focusedContainerColor = DeepSpaceBg.copy(alpha = 0.72f),
          unfocusedContainerColor = DeepSpaceBg.copy(alpha = 0.56f),
          focusedLabelColor = NeonCyan,
          unfocusedLabelColor = TextSecondary,
          cursorColor = NeonCyan,
        ),
      shape = RoundedCornerShape(14.dp),
      modifier = Modifier.fillMaxWidth().testTag("account_password_input"),
    )

    // 4 Tab Status Chips (T1, T2, T3, T4)
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      tabStates.forEach { slot ->
        val hasError = slot.lastError != null
        val accent by
          animateColorAsState(
            targetValue =
              when {
                hasError -> NeonRed
                slot.isRunning -> NeonOrange
                slot.isWorkerReady -> NeonGreen
                else -> TextMuted
              },
            animationSpec = tween(if (profile.enableSpringMotion) 200 else 0),
            label = "slot_chip_accent_${slot.tabIndex}",
          )

        val chipBg =
          when {
            hasError -> NeonRed.copy(alpha = 0.12f)
            slot.isRunning -> NeonOrange.copy(alpha = 0.14f)
            slot.isWorkerReady -> DeepSpaceBg.copy(alpha = 0.72f)
            else -> DeepSpaceBg.copy(alpha = 0.55f)
          }

        Box(
          modifier =
            Modifier
              .weight(1f)
              .heightIn(min = 40.dp)
              .clip(RoundedCornerShape(11.dp))
              .background(chipBg)
              .border(
                width = 1.dp,
                color = if (slot.isRunning || hasError) accent.copy(alpha = 0.75f) else GlassBorder,
                shape = RoundedCornerShape(11.dp),
              )
              .pressableScale(pressedScale = 0.96f) { onSelectTabSlot(slot.tabIndex) }
              .padding(horizontal = 6.dp, vertical = 5.dp)
              .testTag("status_badge_t${slot.tabIndex + 1}"),
          contentAlignment = Alignment.Center,
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(accent))
              Text(
                text = slot.label,
                style = MaterialTheme.typography.labelMedium,
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
              )
            }
            Text(
              text =
                when {
                  hasError -> "error"
                  slot.completedCount > 0 -> "${slot.currentStep} (${slot.completedCount})"
                  else -> slot.currentStep
                },
              style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
              color = if (slot.isRunning || hasError) accent else TextSecondary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    }

    // Modern Rounded Country Selector Chips
    Row(
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      CountryOption.entries.forEach { option ->
        val selected = option == country
        val chipBg =
          if (selected) {
            Brush.horizontalGradient(
              listOf(NeonPurple.copy(alpha = 0.34f), NeonCyan.copy(alpha = 0.24f))
            )
          } else {
            Brush.horizontalGradient(
              listOf(DeepSpaceBg.copy(alpha = 0.65f), DeepSpaceBg.copy(alpha = 0.65f))
            )
          }

        Box(
          modifier =
            Modifier
              .widthIn(min = 86.dp)
              .heightIn(min = 38.dp)
              .clip(RoundedCornerShape(999.dp))
              .background(chipBg)
              .border(
                width = 1.dp,
                brush =
                  if (selected) Brush.horizontalGradient(listOf(NeonPurple, NeonCyan))
                  else Brush.horizontalGradient(listOf(GlassBorder, GlassBorder)),
                shape = RoundedCornerShape(999.dp),
              )
              .pressableScale(pressedScale = 0.96f) { onCountrySelected(option) }
              .padding(horizontal = 11.dp, vertical = 6.dp)
              .testTag("country_${option.code.lowercase()}"),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = option.label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) TextPrimary else TextSecondary,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
          )
        }
      }
    }

    // Full-Width Purple-to-Orange Automation CTA Button
    val buttonGradient =
      when (buttonPhase) {
        AutomationButtonPhase.RUNNING -> listOf(NeonRed, NeonOrange)
        AutomationButtonPhase.STARTING -> listOf(NeonPurple, NeonOrange)
        AutomationButtonPhase.ERROR -> listOf(NeonPurple, NeonRed)
        AutomationButtonPhase.COMPLETED,
        AutomationButtonPhase.IDLE -> listOf(NeonPurple, NeonOrange)
      }

    val glowModifier =
      if (profile.tier != PerformanceTier.LOW_END) {
        Modifier.appleGlassSurface(
          shape = RoundedCornerShape(14.dp),
          tier = profile.tier,
          tintColor = Color.Transparent,
          borderColor = Color.White.copy(alpha = 0.20f),
          elevation = 10.dp,
          glowColor = if (anyRunning) NeonOrange else NeonPurple,
        )
      } else {
        Modifier
          .clip(RoundedCornerShape(14.dp))
          .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
      }

    Button(
      onClick = if (anyRunning) onStopAll else onStartAll,
      colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
      contentPadding = PaddingValues(0.dp),
      shape = RoundedCornerShape(14.dp),
      modifier =
        Modifier
          .fillMaxWidth()
          .height(50.dp)
          .then(glowModifier)
          .background(
            brush = Brush.horizontalGradient(buttonGradient),
            shape = RoundedCornerShape(14.dp),
          )
          .testTag("start_automation_button"),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier.padding(horizontal = 12.dp),
      ) {
        when (buttonPhase) {
          AutomationButtonPhase.STARTING -> {
            CircularProgressIndicator(
              modifier = Modifier.size(17.dp),
              strokeWidth = 2.dp,
              color = TextPrimary,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = stringResource(R.string.starting_automation),
              style = MaterialTheme.typography.titleMedium,
              color = TextPrimary,
              fontWeight = FontWeight.Bold,
            )
          }
          AutomationButtonPhase.RUNNING -> {
            Icon(
              imageVector = Icons.Default.Stop,
              contentDescription = null,
              tint = TextPrimary,
              modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = stringResource(R.string.stop_automation),
              style = MaterialTheme.typography.titleMedium,
              color = TextPrimary,
              fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(
              modifier =
                Modifier
                  .clip(RoundedCornerShape(999.dp))
                  .background(Color.Black.copy(alpha = 0.25f))
                  .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
              Text(
                text = "$runningCount/4",
                style = MaterialTheme.typography.labelSmall,
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
              )
            }
          }
          AutomationButtonPhase.ERROR -> {
            Icon(
              imageVector = Icons.Default.Refresh,
              contentDescription = null,
              tint = TextPrimary,
              modifier = Modifier.size(19.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = stringResource(R.string.start_automation),
              style = MaterialTheme.typography.titleMedium,
              color = TextPrimary,
              fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
              imageVector = Icons.Default.ErrorOutline,
              contentDescription = null,
              tint = TextPrimary,
              modifier = Modifier.size(16.dp),
            )
          }
          AutomationButtonPhase.COMPLETED -> {
            Icon(
              imageVector = Icons.Default.PlayArrow,
              contentDescription = null,
              tint = TextPrimary,
              modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = stringResource(R.string.start_automation),
              style = MaterialTheme.typography.titleMedium,
              color = TextPrimary,
              fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(3.dp),
              modifier =
                Modifier
                  .clip(RoundedCornerShape(999.dp))
                  .background(Color.Black.copy(alpha = 0.24f))
                  .padding(horizontal = 7.dp, vertical = 2.dp),
            ) {
              Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = NeonGreen,
                modifier = Modifier.size(12.dp),
              )
              Text(
                text = "$completedTotal",
                style = MaterialTheme.typography.labelSmall,
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
              )
            }
          }
          AutomationButtonPhase.IDLE -> {
            Icon(
              imageVector = Icons.Default.PlayArrow,
              contentDescription = null,
              tint = TextPrimary,
              modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = stringResource(R.string.start_automation),
              style = MaterialTheme.typography.titleMedium,
              color = TextPrimary,
              fontWeight = FontWeight.Bold,
            )
          }
        }
      }
    }
  }
}
