package com.example.engine

import android.webkit.JavascriptInterface
import org.json.JSONObject

class ExtensionJsBridge(
  private val tabIndex: Int,
  private val extensionManager: ExtensionManager,
) {
  @JavascriptInterface
  fun storageGet(extId: String, keysJson: String): String {
    return runCatching { extensionManager.storageGet(extId, keysJson) }.getOrDefault("{}")
  }

  @JavascriptInterface
  fun storageSet(extId: String, itemsJson: String) {
    runCatching { extensionManager.storageSet(extId, itemsJson) }
  }

  @JavascriptInterface
  fun storageRemove(extId: String, keysJson: String) {
    runCatching { extensionManager.storageRemove(extId, keysJson) }
  }

  @JavascriptInterface
  fun storageClear(extId: String) {
    runCatching { extensionManager.storageClear(extId) }
  }

  @JavascriptInterface
  fun sendRuntimeMessage(extId: String, messageJson: String): String {
    return runCatching { extensionManager.handleRuntimeMessage(extId, tabIndex, messageJson) }.getOrDefault("null")
  }

  @JavascriptInterface
  fun dispatchRuntimeMessageAsync(extId: String, reqId: String, messageJson: String) {
    runCatching {
      extensionManager.dispatchRuntimeMessageToBackground(extId, tabIndex, reqId, messageJson, 0, "")
    }
  }

  @JavascriptInterface
  fun dispatchRuntimeMessageFromFrame(
    extId: String,
    reqId: String,
    frameId: Int,
    frameUrl: String,
    messageJson: String,
  ) {
    runCatching {
      extensionManager.dispatchRuntimeMessageToBackground(extId, tabIndex, reqId, messageJson, frameId, frameUrl)
    }
  }

  @JavascriptInterface
  fun replyRuntimeMessage(extId: String, targetTabIndex: Int, reqId: String, replyJson: String) {
    runCatching {
      extensionManager.onBackgroundRuntimeReply(extId, targetTabIndex, reqId, replyJson)
    }
  }

  @JavascriptInterface
  fun takeRuntimeReply(reqId: String): String? {
    return runCatching { extensionManager.takeRuntimeReply(reqId) }.getOrNull()
  }

  @JavascriptInterface
  fun sendTabMessage(extId: String, targetTabIndex: Int, messageJson: String) {
    runCatching {
      extensionManager.dispatchMessageToTab(extId, targetTabIndex, "", messageJson, -1)
    }
  }

  @JavascriptInterface
  fun sendTabMessageAsync(extId: String, targetTabIndex: Int, reqId: String, messageJson: String) {
    runCatching {
      extensionManager.dispatchMessageToTab(extId, targetTabIndex, reqId, messageJson, -1)
    }
  }

  @JavascriptInterface
  fun sendTabMessageToFrameAsync(
    extId: String,
    targetTabIndex: Int,
    targetFrameId: Int,
    reqId: String,
    messageJson: String,
  ) {
    runCatching {
      extensionManager.dispatchMessageToTab(extId, targetTabIndex, reqId, messageJson, targetFrameId)
    }
  }

  @JavascriptInterface
  fun queryTabsJson(): String {
    return runCatching { extensionManager.queryTabsJson() }.getOrDefault("[]")
  }

  @JavascriptInterface
  fun captureVisibleTab(extId: String, reqId: String, tabId: Int, format: String, quality: Int) {
    runCatching {
      extensionManager.captureVisibleTabAsync(extId, reqId, tabId, format, quality)
    }
  }

  @JavascriptInterface
  fun getContextsJson(extId: String, filterJson: String): String {
    return runCatching { extensionManager.getContextsJson(extId, filterJson) }.getOrDefault("[]")
  }

  @JavascriptInterface
  fun nativeFetchAsync(
    extId: String,
    reqId: String,
    url: String,
    method: String,
    headersJson: String,
    body: String,
  ) {
    runCatching {
      extensionManager.executeNativeFetchAsync(extId, reqId, url, method, headersJson, body, bodyIsBase64 = false)
    }
  }

  @JavascriptInterface
  fun nativeFetchBinaryAsync(
    extId: String,
    reqId: String,
    url: String,
    method: String,
    headersJson: String,
    bodyBase64: String,
  ) {
    runCatching {
      extensionManager.executeNativeFetchAsync(extId, reqId, url, method, headersJson, bodyBase64, bodyIsBase64 = true)
    }
  }

  @JavascriptInterface
  fun takeFetchReply(reqId: String): String? {
    return runCatching { extensionManager.takeFetchReply(reqId) }.getOrNull()
  }

  @JavascriptInterface
  fun createOffscreen(extId: String, relUrl: String) {
    runCatching { extensionManager.openOffscreenWebView(extId, relUrl) }
  }

  @JavascriptInterface
  fun closeOffscreen(extId: String) {
    runCatching { extensionManager.closeOffscreenWebView(extId) }
  }

  @JavascriptInterface
  fun hasOffscreen(extId: String): Boolean {
    return runCatching { extensionManager.hasOffscreenWebView(extId) }.getOrDefault(false)
  }

  @JavascriptInterface
  fun requestMainFrameEval(extId: String, relPath: String) {
    runCatching { extensionManager.evalAssetInMainFrame(tabIndex, extId, relPath) }
  }

  @JavascriptInterface
  fun requestMainFrameEvalFiles(extId: String, filesJson: String) {
    runCatching { extensionManager.evalRuleInMainFrame(tabIndex, extId, filesJson) }
  }

  @JavascriptInterface
  fun executeScripting(
    extId: String,
    reqId: String,
    targetTabId: Int,
    allFrames: Boolean,
    funcStr: String,
    argsJson: String,
    filesJson: String,
  ) {
    runCatching {
      extensionManager.executeScriptingInTab(
        extId = extId,
        reqId = reqId,
        targetTabId = targetTabId,
        allFrames = allFrames,
        frameIdsJson = "[]",
        funcStr = funcStr,
        argsJson = argsJson,
        filesJson = filesJson,
      )
    }
  }

  @JavascriptInterface
  fun executeScriptingTargeted(
    extId: String,
    reqId: String,
    targetTabId: Int,
    allFrames: Boolean,
    frameIdsJson: String,
    funcStr: String,
    argsJson: String,
    filesJson: String,
  ) {
    runCatching {
      extensionManager.executeScriptingInTab(
        extId = extId,
        reqId = reqId,
        targetTabId = targetTabId,
        allFrames = allFrames,
        frameIdsJson = frameIdsJson,
        funcStr = funcStr,
        argsJson = argsJson,
        filesJson = filesJson,
      )
    }
  }

  @JavascriptInterface
  fun scriptingManageContentScripts(extId: String, action: String, payloadJson: String): String {
    return runCatching {
      extensionManager.manageDynamicContentScripts(extId, action, payloadJson)
    }.getOrDefault("[]")
  }

  @JavascriptInterface
  fun scriptingInsertCss(
    extId: String,
    targetTabId: Int,
    allFrames: Boolean,
    frameIdsJson: String,
    cssText: String,
    filesJson: String,
  ) {
    runCatching {
      extensionManager.insertCssInTab(extId, targetTabId, allFrames, frameIdsJson, cssText, filesJson)
    }
  }

  @JavascriptInterface
  fun registerFrame(frameId: Int, frameUrl: String, parentFrameId: Int) {
    runCatching { extensionManager.registerTabFrame(tabIndex, frameId, frameUrl, parentFrameId) }
  }

  @JavascriptInterface
  fun getTabFramesJson(tabId: Int): String {
    return runCatching { extensionManager.getTabFramesJson(tabId) }.getOrDefault("[]")
  }

  @JavascriptInterface
  fun dnrManageRules(extId: String, scopeType: String, action: String, payloadJson: String): String {
    return runCatching {
      extensionManager.manageDnrRules(extId, scopeType, action, payloadJson)
    }.getOrDefault("[]")
  }

  @JavascriptInterface
  fun readTextAsset(extId: String, relPath: String): String {
    return runCatching { extensionManager.readTextAsset(extId, relPath).orEmpty() }.getOrDefault("")
  }

  @JavascriptInterface
  fun readAssetMeta(extId: String, relPath: String): String {
    return runCatching { extensionManager.readAssetMeta(extId, relPath) }.getOrDefault("{\"ok\":false}")
  }

  @JavascriptInterface
  fun readAssetChunk(extId: String, relPath: String, offset: Long, length: Int): String {
    return runCatching { extensionManager.readAssetChunkBase64(extId, relPath, offset, length) }.getOrDefault("")
  }

  @JavascriptInterface
  fun logEvent(extId: String, level: String, message: String) {
    runCatching {
      val cleanMsg = message.trim()
      if (cleanMsg.isBlank()) return
      val safeLevel = level.trim().ifBlank { "info" }.uppercase()
      val extName = extensionManager.extensions.value.firstOrNull { it.id == extId }?.name ?: extId
      val formatted =
        JSONObject()
          .apply {
            put("extId", extId)
            put("level", safeLevel)
            put("message", cleanMsg)
          }
          .toString()
      extensionManager.emitLog(tabIndex, safeLevel, "[Ext:$extName] $cleanMsg ($formatted)")
    }
  }
}
