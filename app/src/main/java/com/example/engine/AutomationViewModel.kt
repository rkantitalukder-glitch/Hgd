package com.example.engine

import android.annotation.SuppressLint
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.ConsoleMessage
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
import com.example.storage.VaultRepository
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AutomationViewModel(application: Application) : AndroidViewModel(application) {

  val vaultRepo = VaultRepository(application)
  val extensionManager = ExtensionManager(application)
  val tabBridge = TabRuntimeBridge(application, vaultRepo, extensionManager)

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

  fun ensureSlotsInitialized() {
    if (slotsInitialized) return
    slotsInitialized = true
    tabBridge.initializeAllSlots()
  }

  fun selectNavTab(tab: MainNavTab) {
    _activeNavTab.value = tab
  }

  fun toggleControlsExpanded() {
    _controlsExpanded.value = !_controlsExpanded.value
  }

  fun updatePassword(newPassword: String) {
    vaultRepo.setPassword(newPassword)
  }

  fun selectCountry(option: CountryOption) {
    tabBridge.setCountryOnWorkers(option)
  }

  fun startTab(slotIndex: Int) {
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
    for (slot in 0 until TabRuntimeBridge.TAB_COUNT) {
      tabBridge.stopTab(slot)
    }
  }

  fun wipeTab(slotIndex: Int) {
    ensureSlotsInitialized()
    tabBridge.wipeTab(slotIndex)
  }

  fun refreshTab(slotIndex: Int) {
    tabBridge.refreshTab(slotIndex)
  }

  fun toggleZoom(slotIndex: Int) {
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
    val current = extensions.value.firstOrNull { it.id == id } ?: return
    extensionManager.toggleExtension(id, !current.enabled)
  }

  fun toggleExtension(id: String, enabled: Boolean) {
    extensionManager.toggleExtension(id, enabled)
  }

  fun removeExtension(id: String) {
    if (_selectedPopupExtension.value?.id == id) {
      _selectedPopupExtension.value = null
    }
    extensionManager.removeExtension(id)
  }

  fun openExtensionPopup(ext: InstalledExtension) {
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
        }

      activePopupRef = WeakReference(ext.id to this)
      extensionManager.registerActivePopup(ext.id, this)
      loadUrl(popupUrl)
    }
  }

  fun listExtensionFiles(ext: InstalledExtension): List<Pair<String, Long>> =
    extensionManager.listExtensionFiles(ext)

  fun exportVaultXlsx() {
    viewModelScope.launch {
      val res = vaultRepo.exportXlsxNow()
      res.fold(
        onSuccess = { path -> _statusBanner.value = "Saved Excel file to $path" },
        onFailure = { err -> _statusBanner.value = err.message ?: "Export failed" },
      )
    }
  }

  fun shareVaultXlsx() {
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
    vaultRepo.clearVault()
    _statusBanner.value = "Vault cleared"
  }

  fun dismissBanner() {
    _statusBanner.value = null
  }

  override fun onCleared() {
    super.onCleared()
    tabBridge.destroyAll()
    extensionManager.destroyAll()
  }
}
