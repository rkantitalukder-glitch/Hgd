package com.example.engine

import android.util.Base64
import android.webkit.JavascriptInterface
import org.json.JSONObject

class ExtensionJsBridge(
  private val tabIndex: Int,
  private val extensionManager: ExtensionManager,
) {
  @JavascriptInterface
  fun storageGet(extId: String, keysJson: String): String {
    return extensionManager.storageGet(extId, keysJson)
  }

  @JavascriptInterface
  fun storageSet(extId: String, itemsJson: String) {
    extensionManager.storageSet(extId, itemsJson)
  }

  @JavascriptInterface
  fun storageRemove(extId: String, keysJson: String) {
    extensionManager.storageRemove(extId, keysJson)
  }

  @JavascriptInterface
  fun storageClear(extId: String) {
    extensionManager.storageClear(extId)
  }

  @JavascriptInterface
  fun sendRuntimeMessage(extId: String, messageJson: String): String {
    return extensionManager.handleRuntimeMessage(extId, tabIndex, messageJson)
  }

  @JavascriptInterface
  fun readTextAsset(extId: String, relPath: String): String {
    return extensionManager.readTextAsset(extId, relPath).orEmpty()
  }

  @JavascriptInterface
  fun readAssetMeta(extId: String, relPath: String): String {
    return extensionManager.readAssetMeta(extId, relPath)
  }

  @JavascriptInterface
  fun readAssetChunk(extId: String, relPath: String, offset: Long, length: Int): String {
    return extensionManager.readAssetChunkBase64(extId, relPath, offset, length)
  }

  @JavascriptInterface
  fun logEvent(extId: String, level: String, message: String) {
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
