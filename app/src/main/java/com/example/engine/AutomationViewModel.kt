package com.example.engine

import android.annotation.SuppressLint
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.model.CountryOption
import com.example.model.InstalledExtension
import com.example.model.LogLine
import com.example.model.MainNavTab
import com.example.model.TabSlotState
import com.example.model.VaultAccount
import com.example.performance.AdaptivePerformanceManager
import com.example.performance.PerformanceProfile
import com.example.security.DeviceIdentityProvider
import com.example.security.GateUiState
import com.example.security.KeystoreSecretVault
import com.example.security.LicenseGateRepository
import com.example.security.LockReason
import com.example.security.OkHttpLicenseTransport
import com.example.security.RuntimeIntegrityGuard
import com.example.security.SessionSealVerifier
import com.example.storage.VaultRepository
import java.lang.ref.WeakReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AutomationViewModel(application: Application) : AndroidViewModel(application) {

  val vaultRepo = VaultRepository(application)
  val extensionManager = ExtensionManager(application)
  private val performanceManager = AdaptivePerformanceManager(application)
  val performanceProfile: StateFlow<PerformanceProfile> = performanceManager.profile

  private val secretVault = KeystoreSecretVault(application)
  private val identityProvider = DeviceIdentityProvider(application)
  private val integrityGuard = RuntimeIntegrityGuard(application)

  private var licenseRepo =
    LicenseGateRepository(
      identityProvider = identityProvider,
      integrityChecker = integrityGuard,
      transport = OkHttpLicenseTransport { secretVault.getGitHubPat() },
      secretVault = secretVault,
    )

  private val verifyMutex = Mutex()
  private val _gateUiState =
    MutableStateFlow<GateUiState>(GateUiState.Checking(hwid = identityProvider.getPermanentHwid()))
  val gateUiState: StateFlow<GateUiState> = _gateUiState.asStateFlow()

  private val _isGateRefreshing = MutableStateFlow(false)
  val isGateRefreshing: StateFlow<Boolean> = _isGateRefreshing.asStateFlow()

  val tabBridge =
    TabRuntimeBridge(
      context = application,
      vaultRepo = vaultRepo,
      extensionManager = extensionManager,
      isAccessUnlocked = { isSealVerifiedUnlocked(_gateUiState.value) },
      performanceProfileProvider = { performanceManager.profile.value },
    )

  val tabStates: StateFlow<List<TabSlotState>> = tabBridge.tabStates
  val logs: StateFlow<List<LogLine>> = tabBridge.logs
  val vaultAccounts: StateFlow<List<VaultAccount>> = vaultRepo.accounts
  val password: StateFlow<String> = vaultRepo.password
  val country: StateFlow<CountryOption> = vaultRepo.country
  val extensions: StateFlow<List<InstalledExtension>> = extensionManager.extensions

  private val _activeNavTab = MutableStateFlow(MainNavTab.BROWSER)
  val activeNavTab: StateFlow<MainNavTab> = _activeNavTab.asStateFlow()

  private val _zoomedTabIndex = MutableStateFlow<Int?>(null)
  val zoomedTabIndex: StateFlow<Int?> = _zoomedTabIndex.asStateFlow()

  private val _controlsExpanded = MutableStateFlow(true)
  val controlsExpanded: StateFlow<Boolean> = _controlsExpanded.asStateFlow()

  private val _selectedPopupExtension = MutableStateFlow<InstalledExtension?>(null)
  val selectedPopupExtension: StateFlow<InstalledExtension?> = _selectedPopupExtension.asStateFlow()

  private val _statusBanner = MutableStateFlow<String?>(null)
  val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

  private var activePopupRef: WeakReference<Pair<String, WebView>>? = null
  private var slotsInitialized = false
  @Volatile private var lastVerifyCheckAtMs = 0L
  @Volatile private var lastVerifyElapsedMs = 0L
  private var expiryWatcherJob: Job? = null

  init {
    com.example.license.LicenseManager.warmUpSessionState(application)
    com.example.license.SubscriptionPolicyEngine.syncEntitlementCache(application)
    com.example.auth.DeviceAuthController.initializeSession(application)
    com.example.auth.TokenIntegrityBridge.handshakeSessionToken(application)
    com.example.activation.ActivationGateGuard.verifyAppSignature(application)
    com.example.scripts.AutomationScriptVault.preloadManifestMetadata()
    verifyAccessAndUpdate(forceUiChecking = true, forceFresh = true)
    viewModelScope.launch {
      while (isActive) {
        delay(180_000L)
        if (RuntimeIntegrityGuard.isQuickTamperDetected(getApplication())) {
          lockForTamper()
          continue
        }
        if (isSealVerifiedUnlocked(_gateUiState.value)) {
          verifyAccessAndUpdate(forceUiChecking = false, forceFresh = false)
        }
      }
    }
  }

  fun isGateSealValid(gate: GateUiState.Unlocked): Boolean = isSealVerifiedUnlocked(gate)

  private fun isSealVerifiedUnlocked(gate: GateUiState): Boolean {
    if (gate !is GateUiState.Unlocked) return false
    if (RuntimeIntegrityGuard.isQuickTamperDetected(getApplication())) return false
    return SessionSealVerifier.verifySeal(
      hwid = gate.hwid,
      verifiedAtMs = gate.verifiedAtMs,
      expiresAtMs = gate.expiresAtMs,
      sessionToken = gate.sessionToken,
    )
  }

  internal fun installLicenseRepositoryForTest(repo: LicenseGateRepository) {
    licenseRepo = repo
    verifyAccessAndUpdate(forceUiChecking = false, forceFresh = true)
  }

  fun onAppResumed() {
    performanceManager.restoreBaselineIfHealthy(getApplication())
    if (RuntimeIntegrityGuard.isQuickTamperDetected(getApplication())) {
      lockForTamper()
      return
    }
    val unlocked = isSealVerifiedUnlocked(_gateUiState.value)
    val now = System.currentTimeMillis()
    if (unlocked && (now - lastVerifyCheckAtMs) < 30_000L) {
      return
    }
    verifyAccessAndUpdate(
      forceUiChecking = !unlocked && _gateUiState.value !is GateUiState.ForceUpdate,
      forceFresh = !unlocked || _gateUiState.value is GateUiState.ForceUpdate,
    )
  }

  private fun lockForTamper() {
    stopAllTabsInternal()
    _gateUiState.value =
      GateUiState.Locked(
        hwid = licenseRepo.currentDeviceHwid(),
        reason = LockReason.TAMPERED,
        detailMessage = "Security integrity check failed.",
      )
  }

  fun verifyAccessAndUpdate(
    forceUiChecking: Boolean = true,
    forceFresh: Boolean = true,
  ) {
    viewModelScope.launch {
      verifyMutex.withLock {
        val current = _gateUiState.value
        if (forceUiChecking && current !is GateUiState.ForceUpdate) {
          _gateUiState.value = GateUiState.Checking(hwid = licenseRepo.currentDeviceHwid())
        }
        _isGateRefreshing.value = true
        try {
          val nextState = licenseRepo.verifyLiveAccess(forceFresh = forceFresh)
          applyVerifiedGateState(nextState)
        } finally {
          _isGateRefreshing.value = false
        }
      }
    }
  }

  private fun applyVerifiedGateState(nextState: GateUiState) {
    lastVerifyCheckAtMs = System.currentTimeMillis()
    lastVerifyElapsedMs = SystemClock.elapsedRealtime()
    expiryWatcherJob?.cancel()
    if (!isSealVerifiedUnlocked(nextState)) {
      stopAllTabsInternal()
    } else {
      val unlocked = nextState as GateUiState.Unlocked
      if (unlocked.expiresAtMs != null) {
        val remainingMs = unlocked.expiresAtMs - unlocked.verifiedAtMs
        expiryWatcherJob =
          viewModelScope.launch {
            val waitMs =
              if (remainingMs <= 0L) 200L else minOf(remainingMs, 1_800_000L) + 1_000L
            delay(waitMs)
            verifyAccessAndUpdate(forceUiChecking = false, forceFresh = true)
          }
      }
    }
    _gateUiState.value = nextState
  }

  private fun guardActionPermitted(): Boolean {
    if (RuntimeIntegrityGuard.isQuickTamperDetected(getApplication())) {
      lockForTamper()
      return false
    }
    val gate = _gateUiState.value
    if (!isSealVerifiedUnlocked(gate)) {
      return false
    }
    val unlocked = gate as GateUiState.Unlocked
    val expiresAtMs = unlocked.expiresAtMs
    if (expiresAtMs != null) {
      val estimatedNowMs =
        unlocked.verifiedAtMs + (SystemClock.elapsedRealtime() - lastVerifyElapsedMs).coerceAtLeast(0L)
      if (estimatedNowMs > expiresAtMs) {
        stopAllTabsInternal()
        _gateUiState.value =
          GateUiState.Locked(
            hwid = unlocked.hwid,
            reason = LockReason.EXPIRED,
            detailMessage = "Your timed license has expired. Request a renewal to continue.",
          )
        if (!verifyMutex.isLocked) {
          verifyAccessAndUpdate(forceUiChecking = false, forceFresh = true)
        }
        return false
      }
    }
    val now = System.currentTimeMillis()
    if (now - lastVerifyCheckAtMs > 60_000L && !verifyMutex.isLocked) {
      verifyAccessAndUpdate(forceUiChecking = false, forceFresh = false)
    }
    return isSealVerifiedUnlocked(_gateUiState.value)
  }

  fun ensureSlotsInitialized() {
    if (!guardActionPermitted()) return
    if (slotsInitialized) return
    slotsInitialized = true
    tabBridge.initializeAllSlots()
  }

  fun selectNavTab(tab: MainNavTab) {
    if (!guardActionPermitted()) return
    _activeNavTab.value = tab
  }

  fun toggleControlsExpanded() {
    if (!guardActionPermitted()) return
    _controlsExpanded.value = !_controlsExpanded.value
  }

  fun updatePassword(newPassword: String) {
    if (!guardActionPermitted()) return
    vaultRepo.setPassword(newPassword)
  }

  fun selectCountry(option: CountryOption) {
    if (!guardActionPermitted()) return
    tabBridge.setCountryOnWorkers(option)
  }

  fun startTab(slotIndex: Int) {
    if (!guardActionPermitted()) return
    val pw = password.value.trim()
    if (pw.length < 6) {
      _statusBanner.value = "Enter an Account Password (at least 6 characters)"
      return
    }
    ensureSlotsInitialized()
    tabBridge.startTab(slotIndex, pw, country.value)
  }

  fun stopTab(slotIndex: Int) {
    tabBridge.stopTab(slotIndex)
  }

  fun startAllTabs() {
    if (!guardActionPermitted()) return
    val pw = password.value.trim()
    if (pw.length < 6) {
      _statusBanner.value = "Enter an Account Password (at least 6 characters)"
      return
    }
    ensureSlotsInitialized()
    val currentCountry = country.value
    for (slot in 0 until TabRuntimeBridge.TAB_COUNT) {
      tabBridge.startTab(slot, pw, currentCountry)
    }
  }

  fun stopAllTabs() {
    stopAllTabsInternal()
  }

  private fun stopAllTabsInternal() {
    for (slot in 0 until TabRuntimeBridge.TAB_COUNT) {
      tabBridge.stopTab(slot)
    }
  }

  fun wipeTab(slotIndex: Int) {
    if (!guardActionPermitted()) return
    ensureSlotsInitialized()
    tabBridge.wipeTab(slotIndex)
  }

  fun refreshTab(slotIndex: Int) {
    if (!guardActionPermitted()) return
    tabBridge.refreshTab(slotIndex)
  }

  fun toggleZoom(slotIndex: Int) {
    if (!guardActionPermitted()) return
    val next = if (_zoomedTabIndex.value == slotIndex) null else slotIndex
    _zoomedTabIndex.value = next
    if (next != null) {
      tabBridge.setActiveSlot(next)
    }
  }

  fun exitZoom() {
    _zoomedTabIndex.value = null
  }

  fun installExtension(uri: Uri) {
    if (!guardActionPermitted()) return
    viewModelScope.launch {
      val res = extensionManager.installFromUri(uri)
      res.fold(
        onSuccess = { ext ->
          _statusBanner.value = "Installed ${ext.name} v${ext.version}"
        },
        onFailure = { err ->
          _statusBanner.value = err.message ?: "Failed to install extension archive"
        },
      )
    }
  }

  fun toggleExtension(id: String) {
    if (!guardActionPermitted()) return
    val current = extensions.value.firstOrNull { it.id == id } ?: return
    extensionManager.toggleExtension(id, !current.enabled)
  }

  fun toggleExtension(id: String, enabled: Boolean) {
    if (!guardActionPermitted()) return
    extensionManager.toggleExtension(id, enabled)
  }

  fun removeExtension(id: String) {
    if (!guardActionPermitted()) return
    if (_selectedPopupExtension.value?.id == id) {
      _selectedPopupExtension.value = null
    }
    extensionManager.removeExtension(id)
  }

  fun openExtensionPopup(ext: InstalledExtension) {
    if (!guardActionPermitted()) return
    _selectedPopupExtension.value = ext
  }

  fun closeExtensionPopup() {
    activePopupRef = null
    extensionManager.registerActivePopup(null, null)
    _selectedPopupExtension.value = null
  }

  @SuppressLint("SetJavaScriptEnabled")
  fun createPopupWebView(ext: InstalledExtension): WebView {
    val ctx = getApplication<Application>()
    val popupRel = (ext.popupPath ?: ext.optionsPath ?: "popup.html").trimStart('/').removePrefix("./")
    val popupUrl = "${ExtensionManager.VIRTUAL_ASSET_ORIGIN}/${ext.id}/$popupRel"
    val initScript = extensionManager.buildPopupInitScript(ext.id)

    return WebView(ctx).apply {
      setBackgroundColor(0xFF111827.toInt())
      if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
        runCatching {
          val workerProfile = ProfileStore.getInstance().getOrCreateProfile("meta_workers")
          WebViewCompat.setProfile(this, workerProfile.name)
        }
      }
      settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        allowFileAccess = true
        allowContentAccess = true
        cacheMode = WebSettings.LOAD_NO_CACHE
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        setSupportZoom(false)
        builtInZoomControls = false
        displayZoomControls = false
        val baseUa = userAgentString ?: ""
        userAgentString = baseUa.replace("; wv)", ")").replace(" wv", "")
      }
      addJavascriptInterface(ExtensionJsBridge(-1, extensionManager), "__AT_EXT_BRIDGE__")

      if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
        runCatching {
          WebViewCompat.addDocumentStartJavaScript(this, initScript, setOf("*"))
        }
      }

      webChromeClient =
        object : WebChromeClient() {
          override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
            if (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
              extensionManager.emitLog(0, "ERROR", "[Popup:${ext.name}] ${consoleMessage.message()}")
            }
            return super.onConsoleMessage(consoleMessage)
          }
        }

      webViewClient =
        object : WebViewClient() {
          override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest,
          ): WebResourceResponse? {
            return extensionManager.interceptRequest(request)
          }

          override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
              view.evaluateJavascript(initScript, null)
            }
          }

          override fun onRenderProcessGone(
            view: WebView,
            detail: RenderProcessGoneDetail,
          ): Boolean {
            closeExtensionPopup()
            runCatching { view.destroy() }
            return true
          }
        }

      activePopupRef = WeakReference(ext.id to this)
      extensionManager.registerActivePopup(ext.id, this)
      loadUrl(popupUrl)
    }
  }

  fun listExtensionFiles(ext: InstalledExtension): List<Pair<String, Long>> =
    extensionManager.listExtensionFiles(ext)

  fun exportVaultXlsx() {
    if (!guardActionPermitted()) return
    viewModelScope.launch {
      val res = vaultRepo.exportXlsxNow()
      res.fold(
        onSuccess = { path -> _statusBanner.value = "Saved Excel file to $path" },
        onFailure = { err -> _statusBanner.value = err.message ?: "Export failed" },
      )
    }
  }

  fun shareVaultXlsx() {
    if (!guardActionPermitted()) return
    viewModelScope.launch {
      val res = vaultRepo.getShareableXlsxUri()
      res.fold(
        onSuccess = { uri ->
          val ctx = getApplication<Application>()
          val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
              type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
              putExtra(Intent.EXTRA_STREAM, uri)
              addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
              addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
          ctx.startActivity(Intent.createChooser(shareIntent, "Share meta_vault.xlsx").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          })
        },
        onFailure = { err -> _statusBanner.value = err.message ?: "Share failed" },
      )
    }
  }

  fun clearVault() {
    if (!guardActionPermitted()) return
    vaultRepo.clearVault()
    _statusBanner.value = "Vault cleared"
  }

  fun dismissBanner() {
    _statusBanner.value = null
  }

  fun onTrimMemory(level: Int) {
    performanceManager.onTrimMemory(level)
    if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
      activePopupRef?.get()?.second?.let { runCatching { it.clearCache(false) } }
    }
    tabBridge.trimMemory(level)
    extensionManager.trimMemory(level)
  }

  override fun onCleared() {
    super.onCleared()
    expiryWatcherJob?.cancel()
    expiryWatcherJob = null
    activePopupRef?.get()?.second?.let { wv ->
      runCatching {
        wv.stopLoading()
        wv.destroy()
      }
    }
    activePopupRef = null
    tabBridge.destroyAll()
    extensionManager.destroyAll()
  }
}
