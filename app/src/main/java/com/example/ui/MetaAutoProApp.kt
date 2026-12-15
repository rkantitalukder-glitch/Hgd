package com.example.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.engine.AutomationViewModel
import com.example.model.MainNavTab
import com.example.security.GateUiState
import com.example.security.LockReason
import com.example.ui.theme.DeepSpaceBg
import com.example.ui.theme.DeepSpaceCard
import com.example.ui.theme.LocalPerformanceProfile
import com.example.ui.theme.MetaAutoProTheme
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonOrange
import com.example.ui.theme.NeonPurple
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.appleGlassSurface
import com.example.ui.theme.pressableScale

@Composable
fun MetaAutoProApp(viewModel: AutomationViewModel = viewModel()) {
  val performanceProfile by viewModel.performanceProfile.collectAsStateWithLifecycle()
  val gateUiState by viewModel.gateUiState.collectAsStateWithLifecycle()
  val isGateRefreshing by viewModel.isGateRefreshing.collectAsStateWithLifecycle()

  MetaAutoProTheme(performanceProfile = performanceProfile) {
    when (val gate = gateUiState) {
      is GateUiState.ForceUpdate -> {
        ForceUpdateScreen(
          updateInfo = gate.updateInfo,
          isRefreshing = isGateRefreshing,
          onCheckAgain = { viewModel.verifyAccessAndUpdate(forceUiChecking = false, forceFresh = true) },
        )
      }
      is GateUiState.Checking,
      is GateUiState.Locked -> {
        LicenseLockScreen(
          gateState = gate,
          onRetryVerify = { viewModel.verifyAccessAndUpdate(forceUiChecking = true, forceFresh = true) },
        )
      }
      is GateUiState.Unlocked -> {
        if (viewModel.isGateSealValid(gate)) {
          UnlockedMetaAutoProContent(viewModel = viewModel)
        } else {
          LicenseLockScreen(
            gateState =
              GateUiState.Locked(
                hwid = gate.hwid,
                reason = LockReason.TAMPERED,
                detailMessage = "Session seal verification failed.",
              ),
            onRetryVerify = { viewModel.verifyAccessAndUpdate(forceUiChecking = true, forceFresh = true) },
          )
        }
      }
    }
  }
}

@Composable
private fun UnlockedMetaAutoProContent(viewModel: AutomationViewModel) {
  val tabStates by viewModel.tabStates.collectAsStateWithLifecycle()
  val logs by viewModel.logs.collectAsStateWithLifecycle()
  val vaultAccounts by viewModel.vaultAccounts.collectAsStateWithLifecycle()
  val password by viewModel.password.collectAsStateWithLifecycle()
  val country by viewModel.country.collectAsStateWithLifecycle()
  val extensions by viewModel.extensions.collectAsStateWithLifecycle()
  val activeNavTab by viewModel.activeNavTab.collectAsStateWithLifecycle()
  val zoomedTabIndex by viewModel.zoomedTabIndex.collectAsStateWithLifecycle()
  val controlsExpanded by viewModel.controlsExpanded.collectAsStateWithLifecycle()
  val selectedPopupExtension by viewModel.selectedPopupExtension.collectAsStateWithLifecycle()
  val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()

  val snackbarHostState = remember { SnackbarHostState() }

  // Initialize WebViews strictly after License & Update gates unlock
  LaunchedEffect(Unit) {
    viewModel.ensureSlotsInitialized()
  }

  LaunchedEffect(statusBanner) {
    val msg = statusBanner
    if (!msg.isNullOrBlank()) {
      snackbarHostState.showSnackbar(msg)
      viewModel.dismissBanner()
    }
  }

  Scaffold(
    containerColor = DeepSpaceBg,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    snackbarHost = {
      SnackbarHost(hostState = snackbarHostState) { data ->
        Snackbar(
          snackbarData = data,
          containerColor = DeepSpaceCard,
          contentColor = TextPrimary,
          shape = RoundedCornerShape(14.dp),
        )
      }
    },
    bottomBar = {
      FloatingNavigationDock(
        activeTab = activeNavTab,
        vaultCount = vaultAccounts.size,
        extensionCount = extensions.size,
        onSelectTab = { viewModel.selectNavTab(it) },
      )
    },
  ) { innerPadding ->
    Column(
      modifier =
        Modifier
          .fillMaxSize()
          .background(DeepSpaceBg)
          .windowInsetsPadding(WindowInsets.statusBars)
          .padding(innerPadding)
    ) {
      TopControlHeader(
        password = password,
        country = country,
        tabStates = tabStates,
        controlsExpanded = controlsExpanded,
        showControlsPanel = activeNavTab == MainNavTab.BROWSER && zoomedTabIndex == null,
        onToggleControls = { viewModel.toggleControlsExpanded() },
        onPasswordChange = { viewModel.updatePassword(it) },
        onCountrySelected = { viewModel.selectCountry(it) },
        onStartAll = { viewModel.startAllTabs() },
        onStopAll = { viewModel.stopAllTabs() },
        onSelectTabSlot = { slot ->
          viewModel.selectNavTab(MainNavTab.BROWSER)
          viewModel.toggleZoom(slot)
        },
      )

      Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
        // Always keep WebGridScreen mounted underneath so 4 WebViews never reload or blank
        WebGridScreen(
          tabStates = tabStates,
          zoomedTabIndex = zoomedTabIndex,
          isGridVisible = activeNavTab == MainNavTab.BROWSER,
          tabBridge = viewModel.tabBridge,
          onRunTab = { viewModel.startTab(it) },
          onStopTab = { viewModel.stopTab(it) },
          onWipeTab = { viewModel.wipeTab(it) },
          onToggleZoom = { viewModel.toggleZoom(it) },
          onExitZoom = { viewModel.exitZoom() },
          modifier = Modifier.zIndex(if (activeNavTab == MainNavTab.BROWSER) 1f else -1f),
        )

        if (activeNavTab == MainNavTab.VAULT) {
          VaultLogsScreen(
            accounts = vaultAccounts,
            logs = logs,
            onExportXlsx = { viewModel.exportVaultXlsx() },
            onShareXlsx = { viewModel.shareVaultXlsx() },
            onClearVault = { viewModel.clearVault() },
            onBackToBrowser = { viewModel.selectNavTab(MainNavTab.BROWSER) },
            modifier = Modifier.zIndex(2f),
          )
        }

        if (activeNavTab == MainNavTab.EXTENSIONS) {
          ExtensionsScreen(
            extensions = extensions,
            selectedPopupExtension = selectedPopupExtension,
            onInstallExtensionUri = { viewModel.installExtension(it) },
            onToggleExtension = { viewModel.toggleExtension(it) },
            onRemoveExtension = { viewModel.removeExtension(it) },
            onOpenPopup = { viewModel.openExtensionPopup(it) },
            onClosePopup = { viewModel.closeExtensionPopup() },
            createPopupWebView = { viewModel.createPopupWebView(it) },
            listExtensionFiles = { viewModel.listExtensionFiles(it) },
            onBackToBrowser = { viewModel.selectNavTab(MainNavTab.BROWSER) },
            modifier = Modifier.zIndex(2f),
          )
        }
      }
    }
  }
}

@Composable
private fun FloatingNavigationDock(
  activeTab: MainNavTab,
  vaultCount: Int,
  extensionCount: Int,
  onSelectTab: (MainNavTab) -> Unit,
) {
  val profile = LocalPerformanceProfile.current

  Box(
    modifier =
      Modifier
        .fillMaxWidth()
        .windowInsetsPadding(WindowInsets.navigationBars)
        .padding(horizontal = 16.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
  ) {
    Row(
      modifier =
        Modifier
          .widthIn(max = 460.dp)
          .fillMaxWidth()
          .appleGlassSurface(
            shape = RoundedCornerShape(24.dp),
            tier = profile.tier,
            tintColor = DeepSpaceCard,
            borderBrush =
              Brush.horizontalGradient(
                listOf(
                  NeonPurple.copy(alpha = 0.45f),
                  NeonCyan.copy(alpha = 0.35f),
                  NeonOrange.copy(alpha = 0.40f),
                )
              ),
            elevation = if (profile.enableNeonGlow) 14.dp else 0.dp,
            glowColor = NeonPurple,
          )
          .padding(horizontal = 8.dp, vertical = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      DockNavItem(
        label = stringResource(R.string.nav_automation),
        badgeCount = 0,
        selected = activeTab == MainNavTab.BROWSER,
        selectedIcon = Icons.Default.GridView,
        unselectedIcon = Icons.Outlined.GridView,
        onClick = { onSelectTab(MainNavTab.BROWSER) },
        modifier = Modifier.weight(1f).testTag("nav_browser"),
      )
      DockNavItem(
        label = stringResource(R.string.nav_vault),
        badgeCount = vaultCount,
        selected = activeTab == MainNavTab.VAULT,
        selectedIcon = Icons.Default.Storage,
        unselectedIcon = Icons.Outlined.Storage,
        onClick = { onSelectTab(MainNavTab.VAULT) },
        modifier = Modifier.weight(1f).testTag("nav_vault"),
      )
      DockNavItem(
        label = stringResource(R.string.nav_extensions),
        badgeCount = extensionCount,
        selected = activeTab == MainNavTab.EXTENSIONS,
        selectedIcon = Icons.Default.Extension,
        unselectedIcon = Icons.Outlined.Extension,
        onClick = { onSelectTab(MainNavTab.EXTENSIONS) },
        modifier = Modifier.weight(1f).testTag("nav_extensions"),
      )
    }
  }
}

@Composable
private fun DockNavItem(
  label: String,
  badgeCount: Int,
  selected: Boolean,
  selectedIcon: ImageVector,
  unselectedIcon: ImageVector,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val profile = LocalPerformanceProfile.current

  val iconLiftY by
    animateDpAsState(
      targetValue = if (selected && profile.enableSpringMotion) (-2).dp else 0.dp,
      animationSpec = spring(stiffness = Spring.StiffnessMedium),
      label = "dock_lift",
    )
  val iconScale by
    animateFloatAsState(
      targetValue = if (selected && profile.enableSpringMotion) 1.08f else 1f,
      animationSpec = spring(stiffness = Spring.StiffnessMedium),
      label = "dock_scale",
    )
  val tintColor by
    animateColorAsState(
      targetValue = if (selected) NeonCyan else TextSecondary,
      animationSpec = tween(if (profile.enableSpringMotion) 200 else 0),
      label = "dock_tint",
    )

  val labelText = if (badgeCount > 0) "$label ($badgeCount)" else label

  Column(
    modifier =
      modifier
        .heightIn(min = 50.dp)
        .clip(RoundedCornerShape(18.dp))
        .background(
          if (selected) {
            Brush.verticalGradient(
              listOf(NeonPurple.copy(alpha = 0.24f), NeonCyan.copy(alpha = 0.14f))
            )
          } else {
            Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
          }
        )
        .then(
          if (selected) {
            Modifier.border(1.dp, NeonCyan.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
          } else {
            Modifier
          }
        )
        .pressableScale(pressedScale = 0.94f, onClick = onClick)
        .padding(horizontal = 6.dp, vertical = 6.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Box(
      modifier =
        Modifier
          .offset(y = iconLiftY)
          .graphicsLayer {
            scaleX = iconScale
            scaleY = iconScale
          },
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = if (selected) selectedIcon else unselectedIcon,
        contentDescription = labelText,
        tint = tintColor,
        modifier = Modifier.size(21.dp),
      )
      if (badgeCount > 0) {
        Box(
          modifier =
            Modifier
              .align(Alignment.TopEnd)
              .offset(x = 5.dp, y = (-2).dp)
              .size(6.dp)
              .clip(CircleShape)
              .background(NeonOrange)
        )
      }
    }

    Spacer(modifier = Modifier.height(3.dp))

    Text(
      text = labelText,
      style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
      color = if (selected) TextPrimary else TextSecondary,
      fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
      maxLines = 1,
    )

    Spacer(modifier = Modifier.height(3.dp))

    Box(
      modifier =
        Modifier
          .width(if (selected) 26.dp else 0.dp)
          .height(2.5.dp)
          .clip(CircleShape)
          .background(
            Brush.horizontalGradient(listOf(NeonPurple, NeonCyan, NeonOrange))
          )
    )
  }
}
