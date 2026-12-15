package com.example.engine

import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Message
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.model.CountryOption
import com.example.model.LogLine
import com.example.model.TabSlotState
import com.example.performance.PerformanceProfile
import com.example.performance.PerformanceTier
import com.example.security.RuntimeBundleAssembler
import com.example.security.RuntimeIntegrityGuard
import com.example.storage.VaultRepository
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

class ScaledWebContainer(context: Context) : FrameLayout(context) {
  private val minLogicalWidthPx =
    (360f * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(320)

  init {
    clipChildren = true
    clipToPadding = true
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val availW = MeasureSpec.getSize(widthMeasureSpec)
    val availH = MeasureSpec.getSize(heightMeasureSpec)
    setMeasuredDimension(availW, availH)
    if (availW <= 0 || availH <= 0) {
      val zeroSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY)
      for (i in 0 until childCount) {
        getChildAt(i).measure(zeroSpec, zeroSpec)
      }
      return
    }
    val scale = if (availW < minLogicalWidthPx) availW.toFloat() / minLogicalWidthPx.toFloat() else 1f
    val logicalW = if (scale < 1f) minLogicalWidthPx else availW
    val logicalH = if (scale < 1f) ceil(availH / scale).toInt() else availH
    val childWSpec = MeasureSpec.makeMeasureSpec(logicalW, MeasureSpec.EXACTLY)
    val childHSpec = MeasureSpec.makeMeasureSpec(logicalH, MeasureSpec.EXACTLY)
    for (i in 0 until childCount) {
      getChildAt(i).measure(childWSpec, childHSpec)
    }
  }

  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    val availW = right - left
    val availH = bottom - top
    if (availW <= 0 || availH <= 0) return
    val scale = if (availW < minLogicalWidthPx) availW.toFloat() / minLogicalWidthPx.toFloat() else 1f
    val logicalW = if (scale < 1f) minLogicalWidthPx else availW
    val logicalH = if (scale < 1f) ceil(availH / scale).toInt() else availH
    for (i in 0 until childCount) {
      val child = getChildAt(i)
      child.layout(0, 0, logicalW, logicalH)
      child.pivotX = 0f
      child.pivotY = 0f
      child.scaleX = scale
      child.scaleY = scale
    }
  }
}

class TabRuntimeBridge(
  private val context: Context,
  private val vaultRepo: VaultRepository,
  private val extensionManager: ExtensionManager,
  private val isAccessUnlocked: () -> Boolean = { true },
  private val performanceProfileProvider: () -> PerformanceProfile = {
    PerformanceProfile.forTier(PerformanceTier.MID_RANGE, 4096L, 8, false)
  },
) {
  companion object {
    const val TAB_COUNT = 4
    private const val ASSET_WORKER_URL = "https://appassets.androidplatform.net/ext/worker.html"
    private val MEDIA_BLOCK_EXTENSIONS =
      listOf(".mp4", ".webm", ".mp3", ".wav", ".ogg", ".m4a", ".avi", ".mov", ".m3u8")

    fun buildAssetLoader(ctx: Context): WebViewAssetLoader =
      WebViewAssetLoader.Builder()
        .addPathHandler("/", WebViewAssetLoader.AssetsPathHandler(ctx))
        .build()

    fun interceptRuntimeAsset(
      assetLoader: WebViewAssetLoader,
      uri: android.net.Uri,
      isAccessUnlocked: () -> Boolean = { true },
    ): WebResourceResponse? {
      if (uri.host == "appassets.androidplatform.net" && uri.path?.startsWith("/ext/") == true) {
        val relPath = uri.path?.removePrefix("/ext/").orEmpty()
        RuntimeBundleAssembler.openAssetResponse(relPath, isAccessUnlocked)?.let { return it }
        return assetLoader.shouldInterceptRequest(uri)
      }
      return null
    }
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val safeAccessUnlocked: () -> Boolean = {
    isAccessUnlocked() && !RuntimeIntegrityGuard.isQuickTamperDetected(context)
  }
  private val logSeq = AtomicLong(1L)
  private val relaySeq = AtomicLong(1L)
  private val tabIdSeq = AtomicInteger(100)
  private val actionSeq = AtomicInteger(1)

  private val assetLoader = buildAssetLoader(context)

  private val _tabStates =
    MutableStateFlow(List(TAB_COUNT) { idx -> TabSlotState(tabIndex = idx) })
  val tabStates: StateFlow<List<TabSlotState>> = _tabStates.asStateFlow()

  private val _logs = MutableStateFlow<List<LogLine>>(emptyList())
  val logs: StateFlow<List<LogLine>> = _logs.asStateFlow()

  // Persistent containers for page WebViews and 1dp worker WebViews
  private val pageContainers = Array(TAB_COUNT) { ScaledWebContainer(context) }
  private val workerContainer = FrameLayout(context)

  private val pageWebViews = arrayOfNulls<WebView>(TAB_COUNT)
  private val docStartScriptHandlers = arrayOfNulls<ScriptHandler>(TAB_COUNT)
  private val workerWebViews = arrayOfNulls<WebView>(TAB_COUNT)
  private val profiles = arrayOfNulls<Profile>(TAB_COUNT)

  private val activeTabIds = IntArray(TAB_COUNT) { idx -> 1000 + idx * 100 }
  private val activeSlotIndex = AtomicInteger(0)
  private val tabUrls = AtomicReferenceArray(Array(TAB_COUNT) { "about:blank" })
  private val tabStatuses = AtomicReferenceArray(Array(TAB_COUNT) { "complete" })
  private val slotUserAgents = Array(TAB_COUNT) { "" }
  private val mediaBlockEnabled = BooleanArray(TAB_COUNT) { false }

  private val ipRotationManager = IpRotationManager(context)
  private val slotFingerprints =
    Array(TAB_COUNT) { BrowserFingerprintManager.generateProfile(vaultRepo.country.value.code) }
  private val cyclesSinceRecycle = IntArray(TAB_COUNT) { 0 }

  private val pendingScriptCallbacks = ConcurrentHashMap<String, (String) -> Unit>()
  private val pendingActionCallbacks = ConcurrentHashMap<String, (String) -> Unit>()
  private val pendingWorkerActions = Array(TAB_COUNT) { mutableListOf<JSONObject>() }
  private val workerReadyFlags = BooleanArray(TAB_COUNT) { false }
  private val lastReportedProgress = IntArray(TAB_COUNT) { -1 }
  private val pageCrashTimestamps = LongArray(TAB_COUNT)
  private val pageCrashCounts = IntArray(TAB_COUNT)
  private val workerCrashTimestamps = LongArray(TAB_COUNT)
  private val workerCrashCounts = IntArray(TAB_COUNT)

  init {
    val bgContainer = extensionManager.getBackgroundContainer()
    (bgContainer.parent as? android.view.ViewGroup)?.removeView(bgContainer)
    workerContainer.addView(bgContainer, FrameLayout.LayoutParams(1, 1))

    extensionManager.onExtensionLog = { slotIdx, _, msg ->
      appendLog(if (slotIdx in 0 until TAB_COUNT) slotIdx else 0, msg)
    }
    extensionManager.onStorageChanged = { extId, changesJson ->
      broadcastRelayToTabs("storage", extId, changesJson)
    }
    extensionManager.onTabUrlsProvider = {
      (0 until TAB_COUNT).map { tabUrls.get(it) }
    }
    extensionManager.onActiveTabIndexProvider = {
      activeSlotIndex.get()
    }
    extensionManager.onCaptureTabProvider = { slotIdx, format, quality, cb ->
      val safeSlot = slotIdx.coerceIn(0, TAB_COUNT - 1)
      val wv = pageWebViews.getOrNull(safeSlot)
      if (wv == null) {
        cb(null)
      } else {
        wv.post {
          val w = wv.width
          val h = wv.height
          if (w <= 0 || h <= 0) {
            cb(null)
            return@post
          }
          var bmp: Bitmap? = null
          try {
            val perf = performanceProfileProvider()
            val scale =
              minOf(
                1f,
                minOf(
                  perf.captureMaxWidthPx.toFloat() / w.toFloat(),
                  perf.captureMaxHeightPx.toFloat() / h.toFloat(),
                ),
              )
            val outW = (w * scale).roundToInt().coerceAtLeast(1)
            val outH = (h * scale).roundToInt().coerceAtLeast(1)
            val cfg =
              if (perf.tier == PerformanceTier.LOW_END) Bitmap.Config.RGB_565
              else Bitmap.Config.ARGB_8888
            val created = Bitmap.createBitmap(outW, outH, cfg)
            bmp = created
            val canvas = android.graphics.Canvas(created)
            if (scale < 1f) {
              canvas.scale(scale, scale)
            }
            wv.draw(canvas)
            scope.launch(Dispatchers.Default) {
              try {
                val baos = java.io.ByteArrayOutputStream()
                val isPng = format.equals("png", ignoreCase = true)
                val compressFormat = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                val mime = if (isPng) "image/png" else "image/jpeg"
                created.compress(compressFormat, quality.coerceIn(10, 100), baos)
                val b64 = android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
                cb("data:$mime;base64,$b64")
              } catch (_: Throwable) {
                cb(null)
              } finally {
                if (!created.isRecycled) {
                  created.recycle()
                }
              }
            }
          } catch (_: Throwable) {
            bmp?.let { if (!it.isRecycled) it.recycle() }
            cb(null)
          }
        }
      }
    }
    extensionManager.onResolveTabRuntimeMessage = { slotIdx, extId, reqId, replyJson ->
      broadcastRelayToSlot(slotIdx, "resolve", extId, reqId, replyJson)
    }
    extensionManager.onDispatchToTab = { slotIdx, extId, reqId, targetFrameId, msgJson ->
      broadcastRelayToSlot(slotIdx, "contentMsg", extId, reqId, msgJson, targetFrameId)
    }
    extensionManager.onExecuteScriptInTab = { slotIdx, extId, allFrames, targetFrameId, jsCode ->
      val wv = pageWebViews.getOrNull(slotIdx)
      if (wv != null && targetFrameId <= 0) {
        wv.post { wv.evaluateJavascript(jsCode, null) }
      }
      if (allFrames || targetFrameId > 0) {
        broadcastRelayToSlot(slotIdx, "execScript", extId, jsCode, "", targetFrameId)
      }
    }
    extensionManager.onEvaluateInMainFrame = { slotIdx, jsCode ->
      pageWebViews.getOrNull(slotIdx)?.let { wv ->
        wv.post { wv.evaluateJavascript(jsCode, null) }
      }
    }
    scope.launch {
      extensionManager.revision.drop(1).collect {
        refreshExtensionScripts()
        extensionManager.syncBackgroundRunners()
      }
    }
  }

  fun setActiveSlot(slotIndex: Int) {
    if (slotIndex in 0 until TAB_COUNT) {
      activeSlotIndex.set(slotIndex)
      updateSlotRendererPriority(slotIndex, important = true)
    }
  }

  private fun updateSlotRendererPriority(slotIndex: Int, important: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val wv = pageWebViews.getOrNull(slotIndex) ?: return
    val tier = performanceProfileProvider().tier
    val isRunning = _tabStates.value.getOrNull(slotIndex)?.isRunning == true
    val keepActive = important || isRunning
    val priority =
      when {
        keepActive -> WebView.RENDERER_PRIORITY_BOUND
        tier == PerformanceTier.LOW_END -> WebView.RENDERER_PRIORITY_WAIVED
        else -> WebView.RENDERER_PRIORITY_BOUND
      }
    runCatching { wv.setRendererPriorityPolicy(priority, !keepActive && tier == PerformanceTier.LOW_END) }
  }

  fun getPageContainer(slotIndex: Int): FrameLayout = pageContainers[slotIndex]

  fun getWorkerContainer(): FrameLayout = workerContainer

  fun initializeAllSlots() {
    extensionManager.syncBackgroundRunners()
    val staggerMs = performanceProfileProvider().webViewInitStaggerMs
    for (slot in 0 until TAB_COUNT) {
      if (slot == 0) {
        ensureSlotInitialized(0)
      } else {
        pageContainers[slot].postDelayed({ ensureSlotInitialized(slot) }, slot * staggerMs)
      }
    }
  }

  private fun buildSlotDocumentStartScript(slotIndex: Int): String {
    val fpJs = BrowserFingerprintManager.buildDocumentStartFingerprintJs(slotFingerprints[slotIndex])
    val extJs = extensionManager.buildDocumentStartScript()
    return "$fpJs\n$extJs"
  }

  fun refreshExtensionScripts(targetSlot: Int = -1) {
    val slots = if (targetSlot in 0 until TAB_COUNT) listOf(targetSlot) else (0 until TAB_COUNT).toList()
    for (slot in slots) {
      val wv = pageWebViews[slot] ?: continue
      val script = buildSlotDocumentStartScript(slot)
      wv.post {
        runCatching {
          docStartScriptHandlers[slot]?.remove()
          docStartScriptHandlers[slot] = null
          if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            docStartScriptHandlers[slot] =
              WebViewCompat.addDocumentStartJavaScript(wv, script, setOf("*"))
          }
        }
      }
    }
  }

  private fun buildFrameRelayJs(
    action: String,
    extId: String,
    a: String,
    b: String = "",
    targetFrameId: Int = -1,
  ): String {
    val uid = "r_${relaySeq.incrementAndGet()}"
    return """
      (function(act, uid, eid, a, b, f){
        if (act === 'storage' && window.__atNotifyStorageChanged) window.__atNotifyStorageChanged(eid, a);
        if (act === 'resolve' && window.__atResolveRuntimeReply) window.__atResolveRuntimeReply(eid, a, b);
        if (act === 'contentMsg' && window.__atDispatchToContent) window.__atDispatchToContent(eid, a, b, f);
        function relay(win){
          try {
            for (var i = 0; i < win.frames.length; i++) {
              try {
                win.frames[i].postMessage({ __atExtRelay: act, uid: uid, extId: eid, a: a, b: b, f: f }, '*');
                relay(win.frames[i]);
              } catch(e){}
            }
          } catch(e){}
        }
        relay(window);
      })(${JSONObject.quote(action)}, ${JSONObject.quote(uid)}, ${JSONObject.quote(extId)}, ${JSONObject.quote(a)}, ${JSONObject.quote(b)}, $targetFrameId);
    """.trimIndent()
  }

  private fun broadcastRelayToTabs(
    action: String,
    extId: String,
    a: String,
    b: String = "",
    targetFrameId: Int = -1,
  ) {
    val js = buildFrameRelayJs(action, extId, a, b, targetFrameId)
    for (slot in 0 until TAB_COUNT) {
      val wv = pageWebViews[slot] ?: continue
      wv.post { wv.evaluateJavascript(js, null) }
    }
  }

  private fun broadcastRelayToSlot(
    slotIndex: Int,
    action: String,
    extId: String,
    a: String,
    b: String = "",
    targetFrameId: Int = -1,
  ) {
    val wv = pageWebViews.getOrNull(slotIndex) ?: return
    val js = buildFrameRelayJs(action, extId, a, b, targetFrameId)
    wv.post { wv.evaluateJavascript(js, null) }
  }

  fun ensureSlotInitialized(slot: Int) {
    if (pageWebViews[slot] == null) {
      initPageWebView(slot)
    }
    if (workerWebViews[slot] == null) {
      initWorkerWebView(slot)
    }
  }

  private fun getSlotProfile(slotIndex: Int): Profile? {
    if (profiles[slotIndex] != null) return profiles[slotIndex]
    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
      return runCatching {
        ProfileStore.getInstance().getOrCreateProfile("meta_tab_$slotIndex").also {
          profiles[slotIndex] = it
        }
      }.getOrNull()
    }
    return null
  }

  private fun getSlotCookieManager(slotIndex: Int): CookieManager {
    val profile = getSlotProfile(slotIndex)
    return if (profile != null) profile.cookieManager else CookieManager.getInstance()
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun initPageWebView(slotIndex: Int, initialUrl: String = "about:blank") {
    pageWebViews[slotIndex]?.let { old ->
      runCatching { docStartScriptHandlers[slotIndex]?.remove() }
      docStartScriptHandlers[slotIndex] = null
      pageContainers[slotIndex].removeView(old)
      runCatching {
        old.stopLoading()
        old.destroy()
      }
    }

    val wv =
      WebView(context).apply {
        setBackgroundColor(0xFF090B10.toInt())
        val perf = performanceProfileProvider()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          val initialPriority =
            if (perf.tier == PerformanceTier.LOW_END && slotIndex > 0) WebView.RENDERER_PRIORITY_WAIVED
            else WebView.RENDERER_PRIORITY_BOUND
          runCatching {
            setRendererPriorityPolicy(initialPriority, perf.tier == PerformanceTier.LOW_END && slotIndex > 0)
          }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
          getSlotProfile(slotIndex)?.let { prof ->
            runCatching { WebViewCompat.setProfile(this, prof.name) }
          }
        }
        settings.apply {
          javaScriptEnabled = true
          domStorageEnabled = true
          cacheMode = WebSettings.LOAD_DEFAULT
          @Suppress("DEPRECATION")
          setRenderPriority(WebSettings.RenderPriority.HIGH)
          useWideViewPort = true
          loadWithOverviewMode = true
          setSupportZoom(false)
          builtInZoomControls = false
          displayZoomControls = false
          setSupportMultipleWindows(true)
          javaScriptCanOpenWindowsAutomatically = true
          mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
          mediaPlaybackRequiresUserGesture = false
          setNeedInitialFocus(false)
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && perf.tier == PerformanceTier.LOW_END) {
            offscreenPreRaster = false
          }
          val fp = slotFingerprints[slotIndex]
          userAgentString = fp.userAgent
          slotUserAgents[slotIndex] = fp.userAgent
        }

        val cm = getSlotCookieManager(slotIndex)
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(this, true)

        addJavascriptInterface(PageScriptBridge(), "__ExtPageBridge")
        addJavascriptInterface(ExtensionJsBridge(slotIndex, extensionManager), "__AT_EXT_BRIDGE__")

        webChromeClient =
          object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
              val prev = lastReportedProgress[slotIndex]
              if (newProgress == 0 || newProgress == 100 || kotlin.math.abs(newProgress - prev) >= 15) {
                lastReportedProgress[slotIndex] = newProgress
                updateSlotState(slotIndex) {
                  it.copy(
                    pageProgress = newProgress,
                    isLoading = newProgress < 100,
                  )
                }
              }
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
              return super.onConsoleMessage(consoleMessage)
            }

            override fun onCreateWindow(
              view: WebView?,
              isDialog: Boolean,
              isUserGesture: Boolean,
              resultMsg: Message?,
            ): Boolean {
              val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
              val tempWebView = WebView(context)
              val destroyed = AtomicBoolean(false)
              val destroyTemp = {
                if (destroyed.compareAndSet(false, true)) {
                  runCatching {
                    tempWebView.stopLoading()
                    tempWebView.destroy()
                  }
                }
              }
              tempWebView.webViewClient =
                object : WebViewClient() {
                  override fun shouldOverrideUrlLoading(
                    v: WebView,
                    request: WebResourceRequest,
                  ): Boolean {
                    val targetUrl = request.url?.toString().orEmpty()
                    if (targetUrl.isNotBlank()) {
                      view?.loadUrl(targetUrl)
                    }
                    destroyTemp()
                    return true
                  }

                  override fun onRenderProcessGone(
                    v: WebView,
                    detail: RenderProcessGoneDetail,
                  ): Boolean {
                    destroyTemp()
                    return true
                  }
                }
              view?.postDelayed({ destroyTemp() }, 4000L)
              transport.webView = tempWebView
              resultMsg.sendToTarget()
              return true
            }
          }

        webViewClient =
          object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
              view: WebView,
              request: WebResourceRequest,
            ): Boolean {
              val url = request.url?.toString().orEmpty()
              val lower = url.lowercase(Locale.US)
              if (
                lower.startsWith("http://") ||
                  lower.startsWith("https://") ||
                  lower.startsWith("about:") ||
                  lower.startsWith("data:") ||
                  lower.startsWith("blob:")
              ) {
                return false
              }
              return true
            }

            override fun shouldInterceptRequest(
              view: WebView,
              request: WebResourceRequest,
            ): WebResourceResponse? {
              extensionManager.interceptRequest(request)?.let { return it }

              val url = request.url?.toString().orEmpty()
              val lower = url.lowercase(Locale.US)

              val cleanPath = lower.substringBefore('?')
              if (mediaBlockEnabled[slotIndex] &&
                  MEDIA_BLOCK_EXTENSIONS.any { ext -> cleanPath.endsWith(ext) || lower.contains(ext) }
              ) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
              }

              return extensionManager.maybeInterceptSubframeHtml(
                request = request,
                cookieManager = getSlotCookieManager(slotIndex),
                slotIndex = slotIndex,
                userAgent = slotUserAgents[slotIndex],
              )
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
              val safeUrl = url.orEmpty()
              tabUrls.set(slotIndex, safeUrl)
              tabStatuses.set(slotIndex, "loading")
              if (safeUrl.startsWith("http")) {
                extensionManager.clearTabFrames(slotIndex)
                if (tabUrls.get(activeSlotIndex.get()) == "about:blank") {
                  activeSlotIndex.set(slotIndex)
                }
              }
              updateSlotState(slotIndex) {
                it.copy(currentUrl = safeUrl, isLoading = true)
              }
              dispatchTabUpdated(slotIndex, activeTabIds[slotIndex], "loading", safeUrl)
              if (
                safeUrl.startsWith("http") &&
                  !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
              ) {
                view.evaluateJavascript(buildSlotDocumentStartScript(slotIndex), null)
              }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
              super.doUpdateVisitedHistory(view, url, isReload)
              val safeUrl = url.orEmpty()
              if (safeUrl.isNotBlank() && safeUrl != tabUrls.get(slotIndex)) {
                tabUrls.set(slotIndex, safeUrl)
                tabStatuses.set(slotIndex, "complete")
                updateSlotState(slotIndex) {
                  it.copy(currentUrl = safeUrl, isLoading = false, pageProgress = 100)
                }
                dispatchTabUpdated(slotIndex, activeTabIds[slotIndex], "complete", safeUrl)
                if (safeUrl.startsWith("http")) {
                  injectSaveLoginDismissHelper(view, safeUrl)
                }
              }
            }

            override fun onPageFinished(view: WebView, url: String?) {
              val safeUrl = view.url?.takeIf { it.isNotBlank() } ?: url.orEmpty()
              tabUrls.set(slotIndex, safeUrl)
              tabStatuses.set(slotIndex, "complete")
              updateSlotState(slotIndex) {
                it.copy(currentUrl = safeUrl, isLoading = false, pageProgress = 100)
              }
              dispatchTabUpdated(slotIndex, activeTabIds[slotIndex], "complete", safeUrl)
              if (safeUrl.startsWith("http")) {
                injectSaveLoginDismissHelper(view, safeUrl)
              }
            }

            override fun onRenderProcessGone(
              view: WebView,
              detail: RenderProcessGoneDetail,
            ): Boolean {
              val now = System.currentTimeMillis()
              if (now - pageCrashTimestamps[slotIndex] < 20_000L) {
                pageCrashCounts[slotIndex] = pageCrashCounts[slotIndex] + 1
              } else {
                pageCrashCounts[slotIndex] = 1
              }
              pageCrashTimestamps[slotIndex] = now
              val count = pageCrashCounts[slotIndex]
              if (count > 3) {
                appendLog(
                  slotIndex,
                  "Renderer crashed repeatedly; pausing tab to protect device memory.",
                )
                tabUrls.set(slotIndex, "about:blank")
                tabStatuses.set(slotIndex, "complete")
                updateSlotState(slotIndex) {
                  it.copy(
                    isRunning = false,
                    isLoading = false,
                    currentUrl = "about:blank",
                    lastError = "Renderer crashed repeatedly",
                  )
                }
                pageContainers[slotIndex].post { initPageWebView(slotIndex, "about:blank") }
              } else {
                appendLog(
                  slotIndex,
                  "WebView renderer recovered automatically (didCrash=${detail.didCrash()})",
                )
                pageContainers[slotIndex].postDelayed(
                  {
                    val resumeUrl = tabUrls.get(slotIndex).ifBlank { "about:blank" }
                    initPageWebView(slotIndex, resumeUrl)
                  },
                  450L * count,
                )
              }
              return true
            }
          }
      }

    pageWebViews[slotIndex] = wv
    lastReportedProgress[slotIndex] = -1
    if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
      runCatching {
        docStartScriptHandlers[slotIndex] =
          WebViewCompat.addDocumentStartJavaScript(
            wv,
            buildSlotDocumentStartScript(slotIndex),
            setOf("*"),
          )
      }
    }
    pageContainers[slotIndex].addView(
      wv,
      FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
      ),
    )
    if (initialUrl != "about:blank") {
      wv.loadUrl(initialUrl)
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun initWorkerWebView(slotIndex: Int) {
    workerWebViews[slotIndex]?.let { old ->
      workerContainer.removeView(old)
      runCatching {
        old.stopLoading()
        old.destroy()
      }
    }

    val worker =
      WebView(context).apply {
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        setBackgroundColor(0x00000000)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          runCatching { setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, false) }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
          runCatching {
            val workerProfile = ProfileStore.getInstance().getOrCreateProfile("meta_workers")
            WebViewCompat.setProfile(this, workerProfile.name)
          }
        }
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        addJavascriptInterface(WorkerJsBridge(slotIndex), "AndroidWorkerBridge")
        webViewClient =
          object : WebViewClient() {
            override fun shouldInterceptRequest(
              view: WebView,
              request: WebResourceRequest,
            ): WebResourceResponse? {
              val uri = request.url ?: return null
              if (uri.path?.endsWith("/favicon.ico") == true) {
                return WebResourceResponse("image/x-icon", null, 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
              }
              interceptRuntimeAsset(assetLoader, uri, safeAccessUnlocked)?.let { return it }
              return null
            }

            override fun onRenderProcessGone(
              view: WebView,
              detail: RenderProcessGoneDetail,
            ): Boolean {
              workerReadyFlags[slotIndex] = false
              val now = System.currentTimeMillis()
              if (now - workerCrashTimestamps[slotIndex] < 20_000L) {
                workerCrashCounts[slotIndex] = workerCrashCounts[slotIndex] + 1
              } else {
                workerCrashCounts[slotIndex] = 1
              }
              workerCrashTimestamps[slotIndex] = now
              val count = workerCrashCounts[slotIndex]
              if (count > 3) {
                appendLog(slotIndex, "Worker renderer crashed repeatedly; tab worker paused.")
                updateSlotState(slotIndex) {
                  it.copy(isRunning = false, isWorkerReady = false, lastError = "Worker crashed repeatedly")
                }
              } else {
                workerContainer.postDelayed({ initWorkerWebView(slotIndex) }, 450L * count)
              }
              return true
            }
          }
      }

    workerWebViews[slotIndex] = worker
    workerContainer.addView(worker, FrameLayout.LayoutParams(1, 1))
    worker.loadUrl(ASSET_WORKER_URL)
  }

  fun startTab(slotIndex: Int, password: String, country: CountryOption) {
    if (!safeAccessUnlocked()) return
    ensureSlotInitialized(slotIndex)
    setActiveSlot(slotIndex)
    updateSlotRendererPriority(slotIndex, important = true)
    pageCrashCounts[slotIndex] = 0
    workerCrashCounts[slotIndex] = 0
    if (tabUrls.get(slotIndex) == "about:blank") {
      applyFreshSlotFingerprint(slotIndex, country.code, recycleWebView = false, reason = "start")
    }
    updateSlotState(slotIndex) { it.copy(lastError = null) }
    vaultRepo.setPassword(password)
    vaultRepo.setCountry(country)
    val payload =
      JSONObject().apply {
        put("action", "start")
        put("password", password)
        put("country", country.code)
      }
    sendActionToWorker(slotIndex, payload)
  }

  fun stopTab(slotIndex: Int) {
    val payload = JSONObject().apply { put("action", "stop") }
    sendActionToWorker(slotIndex, payload)
    updateSlotRendererPriority(slotIndex, important = false)
  }

  fun setCountryOnWorkers(country: CountryOption) {
    vaultRepo.setCountry(country)
    val payload =
      JSONObject().apply {
        put("action", "setCountry")
        put("country", country.code)
      }
    for (slot in 0 until TAB_COUNT) {
      sendActionToWorker(slot, payload)
    }
  }

  fun wipeTab(slotIndex: Int) {
    ensureSlotInitialized(slotIndex)
    scope.launch {
      stopTab(slotIndex)
      synchronized(pendingWorkerActions[slotIndex]) {
        pendingWorkerActions[slotIndex].clear()
      }
      extensionManager.clearTabFrames(slotIndex)
      clearSlotSessionData(slotIndex)
      applyFreshSlotFingerprint(
        slotIndex = slotIndex,
        countryCode = vaultRepo.country.value.code,
        recycleWebView = true,
        reason = "manual_wipe",
      )
      tabUrls.set(slotIndex, "about:blank")
      tabStatuses.set(slotIndex, "complete")
      updateSlotState(slotIndex) {
        it.copy(
          isRunning = false,
          currentStep = "wiped",
          currentUrl = "about:blank",
          isLoading = false,
          lastError = null,
        )
      }
      appendLog(slotIndex, "Session wiped + fresh device fingerprint applied.")
    }
  }

  private fun applyFreshSlotFingerprint(
    slotIndex: Int,
    countryCode: String,
    recycleWebView: Boolean,
    reason: String,
  ): Pair<DeviceFingerprintProfile, IpRotationManager.RotationOutcome> {
    val nextCount = cyclesSinceRecycle[slotIndex] + 1
    cyclesSinceRecycle[slotIndex] = nextCount
    val shouldRecycle = recycleWebView || nextCount >= 3

    val fp = BrowserFingerprintManager.generateProfile(countryCode)
    slotFingerprints[slotIndex] = fp
    slotUserAgents[slotIndex] = fp.userAgent
    val ipOutcome = ipRotationManager.rotateForReason(reason)

    if (shouldRecycle) {
      cyclesSinceRecycle[slotIndex] = 0
      initPageWebView(slotIndex, "about:blank")
      tabUrls.set(slotIndex, "about:blank")
      tabStatuses.set(slotIndex, "complete")
    } else {
      val wv = pageWebViews[slotIndex]
      if (wv != null) {
        runCatching { wv.settings.userAgentString = fp.userAgent }
        refreshExtensionScripts(slotIndex)
      }
    }
    return fp to ipOutcome
  }

  fun refreshTab(slotIndex: Int) {
    setActiveSlot(slotIndex)
    pageWebViews[slotIndex]?.reload()
  }

  fun destroyAll() {
    for (i in 0 until TAB_COUNT) {
      synchronized(pendingWorkerActions[i]) {
        pendingWorkerActions[i].clear()
      }
      runCatching { docStartScriptHandlers[i]?.remove() }
      docStartScriptHandlers[i] = null
      pageWebViews[i]?.let { wv ->
        pageContainers[i].removeView(wv)
        runCatching {
          wv.stopLoading()
          wv.destroy()
        }
      }
      pageWebViews[i] = null
      workerWebViews[i]?.let { wv ->
        workerContainer.removeView(wv)
        runCatching {
          wv.stopLoading()
          wv.destroy()
        }
      }
      workerWebViews[i] = null
    }
    pendingScriptCallbacks.clear()
    pendingActionCallbacks.clear()
    scope.cancel()
  }

  fun trimMemory(level: Int) {
    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
      val keepLogs = minOf(80, performanceProfileProvider().maxLogLines)
      _logs.update { it.takeLast(keepLogs) }
      val currentStates = _tabStates.value
      workerContainer.post {
        for (slot in 0 until TAB_COUNT) {
          val isRunning = currentStates.getOrNull(slot)?.isRunning == true
          if (!isRunning) {
            runCatching {
              pageWebViews[slot]?.clearCache(false)
              pageWebViews[slot]?.clearFormData()
            }
            updateSlotRendererPriority(slot, important = false)
          }
        }
      }
    }
  }

  private fun sendActionToWorker(slotIndex: Int, payload: JSONObject) {
    if (!safeAccessUnlocked() && payload.optString("action") != "stop") return
    val worker = workerWebViews[slotIndex]
    if (worker == null || !workerReadyFlags[slotIndex]) {
      synchronized(pendingWorkerActions[slotIndex]) {
        if (pendingWorkerActions[slotIndex].size >= 40) {
          pendingWorkerActions[slotIndex].removeAt(0)
        }
        pendingWorkerActions[slotIndex].add(payload)
      }
      return
    }
    val reqId = "act_${slotIndex}_${actionSeq.incrementAndGet()}"
    val callJs =
      "window.__dispatchRuntimeAction && window.__dispatchRuntimeAction(${JSONObject.quote(reqId)}, ${JSONObject.quote(payload.toString())});"
    worker.post { worker.evaluateJavascript(callJs, null) }
  }

  private fun dispatchTabUpdated(slotIndex: Int, tabId: Int, status: String, url: String) {
    extensionManager.notifyTabLifecycle(slotIndex, status, url)
    val worker = workerWebViews[slotIndex] ?: return
    val changeInfo = JSONObject().apply {
      put("status", status)
      put("url", url)
    }
    val tabObj = JSONObject().apply {
      put("id", tabId)
      put("url", url)
      put("status", status)
      put("active", true)
    }
    val js =
      "window.__dispatchTabUpdated && window.__dispatchTabUpdated($tabId, ${JSONObject.quote(changeInfo.toString())}, ${JSONObject.quote(tabObj.toString())});"
    worker.post { worker.evaluateJavascript(js, null) }
  }

  private fun resolveWorkerAsync(slotIndex: Int, reqId: String, ok: Boolean, payloadJson: String) {
    val worker = workerWebViews[slotIndex] ?: return
    val js =
      "window.__resolveBridgeAsync && window.__resolveBridgeAsync(${JSONObject.quote(reqId)}, $ok, ${JSONObject.quote(payloadJson)});"
    worker.post { worker.evaluateJavascript(js, null) }
  }

  private suspend fun clearSlotSessionData(slotIndex: Int) {
    withContext(Dispatchers.Main) {
      runCatching {
        val wv = pageWebViews[slotIndex]
        val profile = getSlotProfile(slotIndex)
        wv?.stopLoading()
        wv?.clearFormData()
        wv?.clearHistory()
        wv?.clearCache(false)
        if (profile != null) {
          withTimeoutOrNull(450) {
            suspendCancellableCoroutine<Unit> { cont ->
              profile.cookieManager.removeAllCookies {
                runCatching { profile.cookieManager.flush() }
                if (cont.isActive) cont.resume(Unit)
              }
            }
          }
          runCatching { profile.webStorage.deleteAllData() }
        } else {
          // On Android 10-12 without MULTI_PROFILE: expire target domains without crashing other tabs
          val cm = CookieManager.getInstance()
          val domains =
            listOf(
              "https://www.meta.ai",
              "https://meta.ai",
              "https://auth.meta.com",
              "https://accountscenter.meta.com",
              "https://meta.com",
              "https://www.meta.com",
              "https://muse.ai",
              "https://www.facebook.com",
            )
          val otherTabsRunning = _tabStates.value.any { it.tabIndex != slotIndex && it.isRunning }
          if (!otherTabsRunning) {
            withTimeoutOrNull(450) {
              suspendCancellableCoroutine<Unit> { cont ->
                cm.removeAllCookies {
                  runCatching { cm.flush() }
                  if (cont.isActive) cont.resume(Unit)
                }
              }
            }
            runCatching { WebStorage.getInstance().deleteAllData() }
          } else {
            for (d in domains) {
              expireCookiesForUrl(cm, d)
            }
            runCatching { cm.flush() }
          }
        }
      }
    }
  }

  private fun expireCookiesForUrl(cm: CookieManager, url: String) {
    val raw = cm.getCookie(url).orEmpty()
    if (raw.isBlank()) return
    raw.split(";").forEach { part ->
      val name = part.substringBefore("=").trim()
      if (name.isNotBlank()) {
        cm.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
      }
    }
  }

  private fun injectSaveLoginDismissHelper(view: WebView, url: String) {
    val lower = url.lowercase(Locale.US)
    if (
      !lower.contains("meta.ai") &&
      !lower.contains("meta.com") &&
      !lower.contains("facebook.com")
    ) {
      return
    }
    val js =
      """
      (function() {
        try {
          if (window.__metaAutoSaveDismissInstalled) {
            if (typeof window.__metaAutoDismissSaveLogin === 'function') {
              window.__metaAutoDismissSaveLogin();
            }
            return;
          }
          window.__metaAutoSaveDismissInstalled = true;
          var lastNotNowAt = 0;
          var lastStayAt = 0;

          var isVisible = function(el) {
            if (!el || !el.isConnected) return false;
            var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
            if (!rect || rect.width < 10 || rect.height < 10) return false;
            var cs = window.getComputedStyle ? window.getComputedStyle(el) : null;
            if (cs && (cs.display === 'none' || cs.visibility === 'hidden' || cs.opacity === '0')) {
              return false;
            }
            return true;
          };

          var clickElement = function(el) {
            try {
              el.scrollIntoView({ block: 'center', inline: 'center' });
            } catch(_) {}
            try {
              var opts = { bubbles: true, cancelable: true, view: window };
              if (typeof PointerEvent === 'function') {
                el.dispatchEvent(new PointerEvent('pointerdown', opts));
                el.dispatchEvent(new PointerEvent('pointerup', opts));
              }
              el.dispatchEvent(new MouseEvent('mousedown', opts));
              el.dispatchEvent(new MouseEvent('mouseup', opts));
              el.dispatchEvent(new MouseEvent('click', opts));
              if (typeof el.click === 'function') el.click();
            } catch(_) {}
          };

          window.__metaAutoDismissSaveLogin = function() {
            try {
              if (document.hidden) return;
              var now = Date.now();
              var bodyText = ((document.body && document.body.textContent) || '').toLowerCase();
              var hostOverlay = document.getElementById('meta-ai-auto-task-overlay-host');

              var hasSaveLogin =
                bodyText.indexOf('save your login info') !== -1 ||
                bodyText.indexOf('save login info') !== -1;
              var hasLeavePage =
                bodyText.indexOf('leave page') !== -1 &&
                (bodyText.indexOf('your change may not be saved') !== -1 ||
                  bodyText.indexOf('stay on page') !== -1);

              if (!hasSaveLogin && !hasLeavePage) return;

              var getNormText = function(el) {
                return ((el && (el.innerText || el.textContent || (el.getAttribute && el.getAttribute('aria-label')) || '')) + '')
                  .replace(/\s+/g, ' ')
                  .trim()
                  .toLowerCase();
              };

              var findTargetButton = function(targetText, forbidText) {
                var primary = document.querySelectorAll('button, [role="button"], a, div[tabindex], span[tabindex]');
                for (var i = 0; i < primary.length; i++) {
                  var el = primary[i];
                  if (hostOverlay && hostOverlay.contains(el)) continue;
                  var txt = getNormText(el);
                  if (txt === targetText && isVisible(el)) return el;
                }
                var dialogNodes = document.querySelectorAll('[role="dialog"] *, [aria-modal="true"] *');
                for (var j = 0; j < dialogNodes.length; j++) {
                  var node = dialogNodes[j];
                  if (hostOverlay && hostOverlay.contains(node)) continue;
                  var nodeTxt = getNormText(node);
                  if (nodeTxt === targetText && isVisible(node)) {
                    var clickTarget = (node.closest && node.closest('[role="button"], button, a, div[tabindex], span[tabindex]')) || node;
                    var parentTxt = getNormText(clickTarget);
                    if (parentTxt === targetText && (!forbidText || parentTxt.indexOf(forbidText) === -1) && isVisible(clickTarget)) {
                      return clickTarget;
                    }
                    return node;
                  }
                }
                return null;
              };

              if (hasLeavePage && now - lastStayAt >= 800) {
                var stayBtn = findTargetButton('stay on page', 'leave page');
                if (stayBtn) {
                  lastStayAt = now;
                  clickElement(stayBtn);
                  return;
                }
              }
              if (hasSaveLogin && now - lastNotNowAt >= 1200) {
                var notNowBtn = findTargetButton('not now', 'save');
                if (notNowBtn) {
                  lastNotNowAt = now;
                  clickElement(notNowBtn);
                  return;
                }
              }
            } catch(_) {}
          };

          var debounceTimer = null;
          var observer = new MutationObserver(function() {
            if (debounceTimer) return;
            debounceTimer = setTimeout(function() {
              debounceTimer = null;
              window.__metaAutoDismissSaveLogin();
            }, 650);
          });
          var rootTarget = document.documentElement || document.body;
          if (rootTarget) {
            observer.observe(rootTarget, { childList: true, subtree: true });
          }
          setInterval(function() {
            window.__metaAutoDismissSaveLogin();
          }, 2200);
          setTimeout(function() {
            window.__metaAutoDismissSaveLogin();
          }, 180);
        } catch(_) {}
      })();
      """.trimIndent()
    view.post { view.evaluateJavascript(js, null) }
  }

  private fun updateSlotState(slotIndex: Int, transform: (TabSlotState) -> TabSlotState) {
    _tabStates.update { list ->
      list.mapIndexed { i, item -> if (i == slotIndex) transform(item) else item }
    }
  }

  private fun appendLog(slotIndex: Int, message: String) {
    val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
    val line = LogLine(logSeq.incrementAndGet(), slotIndex, ts, message)
    val cap = performanceProfileProvider().maxLogLines
    _logs.update { current -> (current + line).takeLast(cap) }
  }

  inner class PageScriptBridge {
    @JavascriptInterface
    fun onScriptResult(reqId: String, payloadJson: String) {
      pendingScriptCallbacks.remove(reqId)?.invoke(payloadJson)
    }
  }

  inner class WorkerJsBridge(private val slotIndex: Int) {

    @JavascriptInterface
    fun getSlotIndex(): Int = slotIndex

    @JavascriptInterface
    fun onWorkerReady(slot: Int) {
      workerReadyFlags[slot] = true
      updateSlotState(slot) { it.copy(isWorkerReady = true) }
      val queued =
        synchronized(pendingWorkerActions[slot]) {
          pendingWorkerActions[slot].toList().also { pendingWorkerActions[slot].clear() }
        }
      for (payload in queued) {
        sendActionToWorker(slot, payload)
      }
    }

    @JavascriptInterface
    fun onRuntimeMessage(slot: Int, messageJson: String) {
      val obj = runCatching { JSONObject(messageJson) }.getOrNull() ?: return
      when (obj.optString("type")) {
        "log" -> {
          val msg = obj.optString("msg", obj.optString("message"))
          if (msg.isNotBlank()) appendLog(slot, msg)
          obj.optJSONObject("state")?.let { st ->
            updateSlotState(slot) {
              it.copy(
                isRunning = st.optBoolean("isRunning", it.isRunning),
                currentStep = st.optString("currentStep", it.currentStep),
                completedCount = st.optInt("taskCount", it.completedCount),
              )
            }
          }
        }
        "stateUpdate" -> {
          obj.optJSONObject("state")?.let { st ->
            updateSlotState(slot) {
              it.copy(
                isRunning = st.optBoolean("isRunning", it.isRunning),
                currentStep = st.optString("currentStep", it.currentStep),
                completedCount = st.optInt("taskCount", it.completedCount),
              )
            }
          }
        }
        "step" -> {
          val name = obj.optString("name")
          if (name.isNotBlank()) updateSlotState(slot) { it.copy(currentStep = name) }
        }
        "count" -> {
          val count = obj.optInt("val", -1)
          if (count >= 0) updateSlotState(slot) { it.copy(completedCount = count) }
        }
      }
    }

    @JavascriptInterface
    fun onActionResponse(slot: Int, actionReqId: String, respJson: String) {
      pendingActionCallbacks.remove(actionReqId)?.invoke(respJson)
      val obj = runCatching { JSONObject(respJson) }.getOrNull() ?: return
      if (!obj.optBoolean("ok", true)) {
        val err = obj.optString("error")
        if (err.isNotBlank()) {
          updateSlotState(slot) { it.copy(lastError = err) }
          appendLog(slot, "Error: $err")
        }
      }
      obj.optJSONObject("state")?.let { st ->
        updateSlotState(slot) {
          it.copy(
            isRunning = st.optBoolean("isRunning", it.isRunning),
            currentStep = st.optString("currentStep", it.currentStep),
            completedCount = st.optInt("taskCount", it.completedCount),
          )
        }
      }
    }

    @JavascriptInterface
    fun nativeFetch(reqId: String, url: String, method: String, headersJson: String, body: String) {
      scope.launch(Dispatchers.IO) {
        try {
          val headersMap = mutableMapOf<String, String>()
          val hObj = runCatching { JSONObject(headersJson) }.getOrNull()
          if (hObj != null) {
            val it = hObj.keys()
            while (it.hasNext()) {
              val k = it.next()
              headersMap[k] = hObj.optString(k)
            }
          }
          val resp = NativeHttpClient.execute(url, method, headersMap, body)
          val payload =
            JSONObject().apply {
              put("status", resp.status)
              put("statusText", resp.statusText)
              put("bodyText", resp.bodyText)
              put("headers", JSONObject(resp.headers))
            }
          resolveWorkerAsync(slotIndex, reqId, true, payload.toString())
        } catch (t: Throwable) {
          val err = JSONObject().apply { put("error", t.message ?: "Network failure") }
          resolveWorkerAsync(slotIndex, reqId, false, err.toString())
        }
      }
    }

    @JavascriptInterface
    fun storageGet(slot: Int, keysJson: String): String = vaultRepo.storageGet(slot, keysJson)

    @JavascriptInterface
    fun storageSet(slot: Int, objJson: String) = vaultRepo.storageSet(slot, objJson)

    @JavascriptInterface
    fun storageRemove(slot: Int, keysJson: String) = vaultRepo.storageRemove(slot, keysJson)

    @JavascriptInterface
    fun tabsGet(slot: Int, tabId: Int): String {
      return JSONObject()
        .apply {
          put("id", activeTabIds[slot])
          put("url", tabUrls.get(slot))
          put("status", tabStatuses.get(slot))
          put("active", true)
        }
        .toString()
    }

    @JavascriptInterface
    fun tabsQuery(slot: Int, queryJson: String): String {
      return JSONArray()
        .apply {
          put(
            JSONObject().apply {
              put("id", activeTabIds[slot])
              put("url", tabUrls.get(slot))
              put("status", tabStatuses.get(slot))
              put("active", true)
            }
          )
        }
        .toString()
    }

    @JavascriptInterface
    fun tabsCreate(reqId: String, slot: Int, url: String) {
      scope.launch {
        val newId = tabIdSeq.incrementAndGet() + (slot + 1) * 1000
        activeTabIds[slot] = newId
        val targetUrl = url.trim().ifBlank { "about:blank" }
        val wv = pageWebViews[slot]
        if (wv != null) {
          if (targetUrl == "about:blank") {
            wv.stopLoading()
            wv.clearHistory()
            tabUrls.set(slot, "about:blank")
            tabStatuses.set(slot, "complete")
            wv.loadUrl("about:blank")
            updateSlotState(slot) {
              it.copy(currentUrl = "about:blank", isLoading = false, pageProgress = 100)
            }
            dispatchTabUpdated(slot, newId, "complete", "about:blank")
          } else {
            val currentCommitted = wv.url?.takeIf { it.isNotBlank() } ?: tabUrls.get(slot)
            tabUrls.set(slot, currentCommitted)
            tabStatuses.set(slot, "loading")
            updateSlotState(slot) { it.copy(isLoading = true) }
            dispatchTabUpdated(slot, newId, "loading", currentCommitted)
            wv.loadUrl(targetUrl)
          }
        }
        val tabJson =
          JSONObject()
            .apply {
              put("id", newId)
              put("url", tabUrls.get(slot))
              put("status", tabStatuses.get(slot))
              put("active", true)
            }
            .toString()
        resolveWorkerAsync(slot, reqId, true, tabJson)
      }
    }

    @JavascriptInterface
    fun tabsUpdate(reqId: String, slot: Int, tabId: Int, url: String) {
      scope.launch {
        val wv = pageWebViews[slot]
        val targetUrl = url.trim()
        if (wv != null && targetUrl.isNotBlank()) {
          if (targetUrl == "about:blank") {
            wv.stopLoading()
            tabUrls.set(slot, "about:blank")
            tabStatuses.set(slot, "complete")
            wv.loadUrl("about:blank")
            updateSlotState(slot) {
              it.copy(currentUrl = "about:blank", isLoading = false, pageProgress = 100)
            }
            dispatchTabUpdated(slot, activeTabIds[slot], "complete", "about:blank")
          } else {
            val currentCommitted = wv.url?.takeIf { it.isNotBlank() } ?: tabUrls.get(slot)
            tabUrls.set(slot, currentCommitted)
            tabStatuses.set(slot, "loading")
            updateSlotState(slot) { it.copy(isLoading = true) }
            dispatchTabUpdated(slot, activeTabIds[slot], "loading", currentCommitted)
            wv.loadUrl(targetUrl)
          }
        }
        val tabJson =
          JSONObject()
            .apply {
              put("id", activeTabIds[slot])
              put("url", tabUrls.get(slot))
              put("status", tabStatuses.get(slot))
              put("active", true)
            }
            .toString()
        resolveWorkerAsync(slot, reqId, true, tabJson)
      }
    }

    @JavascriptInterface
    fun tabsRemove(slot: Int, tabId: Int) {
      // Keep the attached WebView container intact so no black screen ever occurs
    }

    @JavascriptInterface
    fun tabsReload(reqId: String, slot: Int, tabId: Int) {
      scope.launch {
        pageWebViews[slot]?.reload()
        resolveWorkerAsync(slot, reqId, true, "{}")
      }
    }

    @JavascriptInterface
    fun executeScript(
      reqId: String,
      slot: Int,
      tabId: Int,
      allFrames: Boolean,
      frameIdsJson: String,
      funcStr: String,
      argsJson: String,
    ) {
      scope.launch {
        val wv = pageWebViews[slot]
        if (wv == null || funcStr.isBlank()) {
          resolveWorkerAsync(slot, reqId, true, "[]")
          return@launch
        }

        val internalReqId = "page_${slot}_${actionSeq.incrementAndGet()}"
        val escapedArgs = argsJson.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        val script =
          """
          (function(){
            var __id = ${JSONObject.quote(internalReqId)};
            var __reply = function(arr) {
              if (window.__ExtPageBridge && window.__ExtPageBridge.onScriptResult) {
                window.__ExtPageBridge.onScriptResult(__id, JSON.stringify(arr));
              }
            };
            try {
              var __fn = ($funcStr);
              var __args = $escapedArgs;
              Promise.resolve(__fn.apply(null, __args)).then(
                function(res) {
                  var out = [{ frameId: 0, result: res === undefined ? null : res }];
                  if ($allFrames && window.frames && window.frames.length > 0) {
                    for (var i = 0; i < window.frames.length; i++) {
                      try {
                        var fw = window.frames[i];
                        if (fw && fw.document) {
                          var subRes = __fn.apply(fw, __args);
                          if (subRes !== undefined && !(subRes && typeof subRes.then === 'function')) {
                            out.push({ frameId: i + 1, result: subRes });
                          }
                        }
                      } catch(e){}
                    }
                  }
                  __reply(out);
                },
                function() { __reply([{ frameId: 0, result: null }]); }
              );
            } catch(e) {
              __reply([{ frameId: 0, result: null }]);
            }
          })();
          """.trimIndent()

        val resultJson =
          withTimeoutOrNull(3500L) {
            suspendCancellableCoroutine<String> { cont ->
              pendingScriptCallbacks[internalReqId] = { payload ->
                if (cont.isActive) cont.resume(payload)
              }
              cont.invokeOnCancellation { pendingScriptCallbacks.remove(internalReqId) }
              wv.evaluateJavascript(script, null)
            }
          } ?: run {
            pendingScriptCallbacks.remove(internalReqId)
            "[{ \"frameId\": 0, \"result\": null }]"
          }

        resolveWorkerAsync(slot, reqId, true, resultJson)
      }
    }

    @JavascriptInterface
    fun cookiesGetAll(slot: Int, domain: String): String {
      val cm = getSlotCookieManager(slot)
      val host = domain.trim().trimStart('.')
      val url = if (host.isNotBlank()) "https://$host/" else "https://www.meta.ai/"
      val raw = cm.getCookie(url).orEmpty()
      val arr = JSONArray()
      if (raw.isNotBlank()) {
        raw.split(";").forEach { pair ->
          val eq = pair.indexOf('=')
          if (eq > 0) {
            val name = pair.substring(0, eq).trim()
            val value = pair.substring(eq + 1).trim()
            if (name.isNotBlank()) {
              arr.put(
                JSONObject().apply {
                  put("name", name)
                  put("value", value)
                  put("domain", host.ifBlank { "meta.ai" })
                  put("path", "/")
                  put("secure", true)
                }
              )
            }
          }
        }
      }
      return arr.toString()
    }

    @JavascriptInterface
    fun cookiesRemove(slot: Int, url: String, name: String): Boolean {
      if (url.isBlank() || name.isBlank()) return false
      val cm = getSlotCookieManager(slot)
      cm.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
      return true
    }

    @JavascriptInterface
    fun browsingDataRemove(reqId: String, slot: Int) {
      scope.launch {
        clearSlotSessionData(slot)
        resolveWorkerAsync(slot, reqId, true, "true")
      }
    }

    @JavascriptInterface
    fun downloadFile(slot: Int, url: String, filename: String): Int {
      return vaultRepo.saveDataUrlDownload(url, filename)
    }

    @JavascriptInterface
    fun updateSessionRules(slot: Int, optsJson: String) {
      val obj = runCatching { JSONObject(optsJson) }.getOrNull() ?: return
      val addRules = obj.optJSONArray("addRules")
      mediaBlockEnabled[slot] = addRules != null && addRules.length() > 0
    }

    @JavascriptInterface
    fun notifyAccountSaved(slot: Int) {
      ipRotationManager.onAccountSuccess()
    }

    @JavascriptInterface
    fun rotateDeviceIdentity(
      reqId: String,
      slot: Int,
      countryCode: String,
      recycleWebView: Boolean,
      reason: String,
    ) {
      scope.launch {
        val safeSlot = slot.coerceIn(0, TAB_COUNT - 1)
        val prevCycle = cyclesSinceRecycle[safeSlot]
        val (fp, ipOutcome) =
          applyFreshSlotFingerprint(
            slotIndex = safeSlot,
            countryCode = countryCode.ifBlank { vaultRepo.country.value.code },
            recycleWebView = recycleWebView,
            reason = reason.ifBlank { "next_cycle" },
          )
        val recycled = recycleWebView || (prevCycle + 1 >= 3)
        val proxyNote =
          when {
            ipOutcome.usedProxy && !ipOutcome.activeProxyLabel.isNullOrBlank() ->
              " | Proxy ${ipOutcome.activeProxyLabel}"
            ipOutcome.shouldPromptNetworkSwitch ->
              " | Same ${ipOutcome.transportHint} IP (${ipOutcome.consecutiveCardFlags}x card check) — toggle VPN/Mobile Data if it repeats"
            else -> ""
          }
        appendLog(safeSlot, "FP rotated: ${fp.summaryLabel()}$proxyNote")
        val reply =
          JSONObject().apply {
            put("ok", true)
            put("profileId", fp.profileId)
            put("userAgent", fp.userAgent)
            put("timeZone", fp.timeZoneId)
            put("screen", "${fp.screenWidth}x${fp.screenHeight}")
            put("webgl", fp.webglRenderer)
            put("recycled", recycled)
            put("usedProxy", ipOutcome.usedProxy)
            put("consecutiveCardFlags", ipOutcome.consecutiveCardFlags)
          }
        resolveWorkerAsync(safeSlot, reqId, true, reply.toString())
      }
    }
  }
}
