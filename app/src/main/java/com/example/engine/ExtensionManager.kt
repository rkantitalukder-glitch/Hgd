package com.example.engine

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.model.ContentScriptRule
import com.example.model.DnrQueryRedirectRule
import com.example.model.InstalledExtension
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class ExtensionManager(private val context: Context) {

  companion object {
    const val VIRTUAL_ASSET_HOST = "ext-assets.local"
    const val VIRTUAL_ASSET_ORIGIN = "https://ext-assets.local"
    const val INLINE_SCRIPT_MAX_BYTES = 24 * 1024
    const val DEFAULT_CHUNK_SIZE = 262_144

    fun findZipOffset(bytes: ByteArray): Int {
      require(bytes.size >= 4) { "File too small to be a valid .zip or .crx extension" }
      if (isPkZipHeader(bytes, 0)) return 0

      // Chrome CRX2 / CRX3 header ("Cr24")
      if (
        bytes[0] == 0x43.toByte() &&
          bytes[1] == 0x72.toByte() &&
          bytes[2] == 0x32.toByte() &&
          bytes[3] == 0x34.toByte() &&
          bytes.size >= 16
      ) {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.getInt(4)
        if (version == 3) {
          val headerSize = bb.getInt(8)
          val offset = 12 + headerSize
          if (offset in 12 until bytes.size - 4 && isPkZipHeader(bytes, offset)) return offset
        } else if (version == 2) {
          val pubKeyLen = bb.getInt(8)
          val sigLen = bb.getInt(12)
          val offset = 16 + pubKeyLen + sigLen
          if (offset in 16 until bytes.size - 4 && isPkZipHeader(bytes, offset)) return offset
        }
      }

      // Scan for PK\x03\x04 ZIP local file header signature
      val limit = minOf(bytes.size - 4, 262_144)
      for (i in 0..limit) {
        if (isPkZipHeader(bytes, i)) {
          return i
        }
      }
      error("Unsupported file format: expected .zip or .crx extension")
    }

    private fun isPkZipHeader(bytes: ByteArray, index: Int): Boolean {
      return index >= 0 &&
        index + 3 < bytes.size &&
        bytes[index] == 0x50.toByte() &&
        bytes[index + 1] == 0x4B.toByte() &&
        bytes[index + 2] == 0x03.toByte() &&
        bytes[index + 3] == 0x04.toByte()
    }

    fun matchGlobPattern(pattern: String, url: String): Boolean {
      val p = pattern.trim()
      if (p == "<all_urls>" || p == "*") return true
      val parsed = parseMatchPattern(p) ?: return false
      return parsed.matches(url)
    }

    private fun parseMatchPattern(pattern: String): Regex? {
      val schemeSep = pattern.indexOf("://")
      if (schemeSep <= 0) return null
      val scheme = pattern.substring(0, schemeSep)
      val rest = pattern.substring(schemeSep + 3)
      val slashIdx = rest.indexOf('/')
      val host = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
      val path = if (slashIdx >= 0) rest.substring(slashIdx) else "/*"

      val schemeRegex =
        when (scheme) {
          "*" -> "https?"
          "http" -> "http"
          "https" -> "https"
          else -> Regex.escape(scheme)
        }

      val hostRegex =
        when {
          host == "*" -> "[^/]+"
          host.startsWith("*.") -> "(?:[^/]+\\.)?${Regex.escape(host.removePrefix("*."))}"
          else -> Regex.escape(host)
        }

      val pathRegex =
        buildString {
          for (ch in path) {
            if (ch == '*') append(".*") else append(Regex.escape(ch.toString()))
          }
        }

      return Regex("^$schemeRegex://$hostRegex$pathRegex$", RegexOption.IGNORE_CASE)
    }
  }

  private val baseDir = File(context.filesDir, "extensions").apply { mkdirs() }
  private val registryFile = File(baseDir, "registry.json")
  private val storageLocks = ConcurrentHashMap<String, Any>()
  private val storageCaches = ConcurrentHashMap<String, ConcurrentHashMap<String, Any>>()
  private val runtimeKvGlobal = ConcurrentHashMap<String, ConcurrentHashMap<String, Any>>()
  private val runtimeKvTabScoped = ConcurrentHashMap<String, ConcurrentHashMap<String, Any>>()

  private val _extensions = MutableStateFlow<List<InstalledExtension>>(emptyList())
  val extensions: StateFlow<List<InstalledExtension>> = _extensions.asStateFlow()

  private val revisionCounter = AtomicLong(1L)
  private val _revision = MutableStateFlow(1L)
  val revision: StateFlow<Long> = _revision.asStateFlow()

  @Volatile private var cachedDocStartRevision: Long = -1L
  @Volatile private var cachedDocStartScript: String = ""

  var onExtensionLog: ((slotIndex: Int, level: String, message: String) -> Unit)? = null
  var onStorageChanged: ((extId: String, changesJson: String) -> Unit)? = null

  init {
    loadRegistry()
  }

  fun emitLog(slotIndex: Int, level: String, message: String) {
    onExtensionLog?.invoke(if (slotIndex in 0..3) slotIndex else 0, level, message)
  }

  private fun bumpRevision() {
    cachedDocStartRevision = -1L
    val next = revisionCounter.incrementAndGet()
    _revision.value = next
  }

  private fun getStorageLock(extId: String): Any =
    storageLocks.getOrPut(extId) { Any() }

  private fun storageFileFor(extId: String): File =
    File(File(baseDir, extId), "storage_local.json")

  private fun loadRegistry() {
    if (!registryFile.exists()) return
    runCatching {
      val arr = JSONArray(registryFile.readText(Charsets.UTF_8))
      val list = mutableListOf<InstalledExtension>()
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val dirPath = obj.optString("directoryPath")
        if (dirPath.isBlank() || !File(dirPath).exists()) continue
        val rootDir = File(dirPath)
        val manifestFile = findManifestFile(rootDir)
        val manifestText =
          obj.optString("manifestJson").takeIf { it.isNotBlank() }
            ?: manifestFile?.takeIf { it.exists() }?.readText(Charsets.UTF_8)
            ?: "{}"
        val dnrRules =
          if (obj.has("dnrRedirectRules")) {
            parseDnrRules(obj.optJSONArray("dnrRedirectRules"))
          } else {
            runCatching { parseDnrRulesFromManifest(rootDir, JSONObject(manifestText)) }
              .getOrDefault(emptyList())
          }
        list.add(
          InstalledExtension(
            id = obj.optString("id"),
            name = obj.optString("name", "Extension"),
            version = obj.optString("version", "1.0"),
            description = obj.optString("description", ""),
            enabled = obj.optBoolean("enabled", true),
            directoryPath = dirPath,
            popupPath = obj.optString("popupPath").takeIf { it.isNotBlank() },
            backgroundScripts = jsonToList(obj.optJSONArray("backgroundScripts")),
            contentScripts = parseRules(obj.optJSONArray("contentScripts")),
            iconPath = obj.optString("iconPath").takeIf { it.isNotBlank() },
            optionsPath = obj.optString("optionsPath").takeIf { it.isNotBlank() },
            fileCount = obj.optInt("fileCount", computeDirStats(rootDir).first),
            totalSizeBytes = obj.optLong("totalSizeBytes", computeDirStats(rootDir).second),
            backgroundModule = obj.optBoolean("backgroundModule", false),
            backgroundPage = obj.optString("backgroundPage").takeIf { it.isNotBlank() },
            dnrRedirectRules = dnrRules,
            manifestJson = manifestText,
          )
        )
      }
      _extensions.value = list
      bumpRevision()
    }
  }

  @Synchronized
  private fun saveRegistry(list: List<InstalledExtension>) {
    val arr = JSONArray()
    for (ext in list) {
      arr.put(
        JSONObject().apply {
          put("id", ext.id)
          put("name", ext.name)
          put("version", ext.version)
          put("description", ext.description)
          put("enabled", ext.enabled)
          put("directoryPath", ext.directoryPath)
          put("popupPath", ext.popupPath.orEmpty())
          put("iconPath", ext.iconPath.orEmpty())
          put("optionsPath", ext.optionsPath.orEmpty())
          put("fileCount", ext.fileCount)
          put("totalSizeBytes", ext.totalSizeBytes)
          put("backgroundModule", ext.backgroundModule)
          put("backgroundPage", ext.backgroundPage.orEmpty())
          put("backgroundScripts", JSONArray(ext.backgroundScripts))
          put("manifestJson", ext.manifestJson)
          val csArr = JSONArray()
          for (cs in ext.contentScripts) {
            csArr.put(
              JSONObject().apply {
                put("matches", JSONArray(cs.matches))
                put("excludeMatches", JSONArray(cs.excludeMatches))
                put("jsFiles", JSONArray(cs.jsFiles))
                put("cssFiles", JSONArray(cs.cssFiles))
                put("runAt", cs.runAt)
                put("allFrames", cs.allFrames)
              }
            )
          }
          put("contentScripts", csArr)
          val dnrArr = JSONArray()
          for (dnr in ext.dnrRedirectRules) {
            dnrArr.put(
              JSONObject().apply {
                put("regexFilter", dnr.regexFilter)
                put("resourceTypes", JSONArray(dnr.resourceTypes))
                put("queryParams", JSONObject(dnr.queryParams))
              }
            )
          }
          put("dnrRedirectRules", dnrArr)
        }
      )
    }
    registryFile.writeText(arr.toString(), Charsets.UTF_8)
  }

  suspend fun installFromUri(uri: Uri): Result<InstalledExtension> =
    withContext(Dispatchers.IO) {
      runCatching {
        val rawBytes =
          context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Unable to read selected extension file")
        installFromBytes(rawBytes).getOrThrow()
      }
    }

  fun installFromBytes(rawBytes: ByteArray): Result<InstalledExtension> = runCatching {
    val zipOffset = findZipOffset(rawBytes)
    val stagingDir = File(baseDir, "_staging_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }

    try {
      unzipSafely(rawBytes, zipOffset, stagingDir)

      val manifestFile = findManifestFile(stagingDir) ?: error("manifest.json not found in archive")
      val extractedRoot = manifestFile.parentFile ?: stagingDir
      val manifestText = manifestFile.readText(Charsets.UTF_8)
      val manifest = JSONObject(manifestText)

      val name = manifest.optString("name", "Custom Extension").ifBlank { "Custom Extension" }
      val version = manifest.optString("version", "1.0.0").ifBlank { "1.0.0" }
      val description = manifest.optString("description", "")
      val extId = deriveExtensionId(manifest, name)

      val targetDir = File(baseDir, extId)
      val existingStorageFile = File(targetDir, "storage_local.json")
      val preservedStorageBytes =
        if (existingStorageFile.exists() && existingStorageFile.isFile) {
          runCatching { existingStorageFile.readBytes() }.getOrNull()
        } else {
          null
        }

      if (targetDir.exists()) {
        targetDir.deleteRecursively()
      }
      targetDir.mkdirs()

      copyDirectoryContents(extractedRoot, targetDir)

      // Preserve existing storage_local.json on reinstall
      val targetStorageFile = File(targetDir, "storage_local.json")
      if (preservedStorageBytes != null) {
        targetStorageFile.writeBytes(preservedStorageBytes)
      }
      storageCaches.remove(extId)

      val popupPath =
        manifest.optJSONObject("action")?.optString("default_popup")?.takeIf { it.isNotBlank() }
          ?: manifest.optJSONObject("browser_action")?.optString("default_popup")?.takeIf { it.isNotBlank() }
          ?: manifest.optJSONObject("page_action")?.optString("default_popup")?.takeIf { it.isNotBlank() }

      val optionsPath =
        manifest.optJSONObject("options_ui")?.optString("page")?.takeIf { it.isNotBlank() }
          ?: manifest.optString("options_page").takeIf { it.isNotBlank() }

      val iconsObj = manifest.optJSONObject("icons")
      val iconPath =
        if (iconsObj != null) {
          iconsObj
            .keys()
            .asSequence()
            .mapNotNull { key ->
              val path = iconsObj.optString(key)
              if (path.isNotBlank()) (key.toIntOrNull() ?: 0) to path else null
            }
            .maxByOrNull { it.first }
            ?.second
        } else {
          null
        }

      val bgScripts = mutableListOf<String>()
      var bgModule = false
      var bgPage: String? = null
      var bgDefaults: JSONObject? = null
      val bgObj = manifest.optJSONObject("background")
      if (bgObj != null) {
        val sw = bgObj.optString("service_worker")
        if (sw.isNotBlank()) bgScripts.add(cleanRelativePath(sw))
        bgModule = bgObj.optString("type").equals("module", ignoreCase = true)
        bgPage = bgObj.optString("page").takeIf { it.isNotBlank() }?.let(::cleanRelativePath)
        bgDefaults = bgObj.optJSONObject("defaults")
        val scriptsArr = bgObj.optJSONArray("scripts")
        if (scriptsArr != null) {
          for (i in 0 until scriptsArr.length()) {
            val s = scriptsArr.optString(i)
            if (s.isNotBlank()) bgScripts.add(cleanRelativePath(s))
          }
        }
      } else {
        val bgPageStr = manifest.optString("background_page")
        if (bgPageStr.isNotBlank()) bgPage = cleanRelativePath(bgPageStr)
      }

      val rules = mutableListOf<ContentScriptRule>()
      val csArray = manifest.optJSONArray("content_scripts")
      if (csArray != null) {
        for (i in 0 until csArray.length()) {
          val cs = csArray.optJSONObject(i) ?: continue
          rules.add(
            ContentScriptRule(
              matches = jsonToList(cs.optJSONArray("matches")),
              excludeMatches = jsonToList(cs.optJSONArray("exclude_matches")),
              jsFiles = jsonToList(cs.optJSONArray("js")).map(::cleanRelativePath),
              cssFiles = jsonToList(cs.optJSONArray("css")).map(::cleanRelativePath),
              runAt = cs.optString("run_at", "document_idle"),
              allFrames = cs.optBoolean("all_frames", false),
            )
          )
        }
      }

      val dnrRules = parseDnrRulesFromManifest(targetDir, manifest)
      val (fileCount, totalSizeBytes) = computeDirStats(targetDir)

      val existingEntry = _extensions.value.firstOrNull { it.id == extId }
      val installed =
        InstalledExtension(
          id = extId,
          name = name,
          version = version,
          description = description,
          enabled = existingEntry?.enabled ?: true,
          directoryPath = targetDir.absolutePath,
          popupPath = (popupPath ?: optionsPath)?.let(::cleanRelativePath),
          backgroundScripts = bgScripts,
          contentScripts = rules,
          iconPath = iconPath?.let(::cleanRelativePath),
          optionsPath = optionsPath?.let(::cleanRelativePath),
          fileCount = fileCount,
          totalSizeBytes = totalSizeBytes,
          backgroundModule = bgModule,
          backgroundPage = bgPage,
          dnrRedirectRules = dnrRules,
          manifestJson = manifestText,
        )

      val updated = _extensions.value.filterNot { it.id == extId } + installed
      _extensions.value = updated
      saveRegistry(updated)

      seedInitialStorageIfEmpty(installed, bgDefaults)

      bumpRevision()
      installed
    } finally {
      stagingDir.deleteRecursively()
    }
  }

  private fun seedInitialStorageIfEmpty(ext: InstalledExtension, bgDefaults: JSONObject?) {
    val existing = loadStorageMap(ext.id)
    if (existing.isNotEmpty()) return

    if (bgDefaults != null && bgDefaults.length() > 0) {
      storageSet(ext.id, bgDefaults.toString())
      emitLog(0, "INFO", "[Ext:${ext.name}] Seeded initial storage from manifest defaults")
      return
    }

    if (ext.backgroundScripts.isEmpty() && ext.backgroundPage.isNullOrBlank()) return

    runCatching {
      val mainHandler = Handler(Looper.getMainLooper())
      mainHandler.post {
        runCatching { runBackgroundOnInstalledSeedWebView(ext) }
      }
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun runBackgroundOnInstalledSeedWebView(ext: InstalledExtension) {
    val wv = WebView(context)
    wv.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    wv.settings.apply {
      javaScriptEnabled = true
      domStorageEnabled = true
      cacheMode = WebSettings.LOAD_NO_CACHE
      mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
    }
    wv.addJavascriptInterface(ExtensionJsBridge(-1, this), "__AT_EXT_BRIDGE__")

    val shimScript = buildExtensionRuntimeShimJs(ext, isBackground = true)
    val shimTag = "<script>${safeInlineScript(shimScript)}</script>"
    val bgHtml =
      if (!ext.backgroundPage.isNullOrBlank()) {
        val rawPage = readTextAsset(ext.id, ext.backgroundPage).orEmpty()
        injectHeadTag(rawPage, shimTag)
      } else {
        val scriptsHtml =
          ext.backgroundScripts.joinToString("\n") { rel ->
            val clean = cleanRelativePath(rel)
            val js = readTextAsset(ext.id, clean).orEmpty()
            val looksModule =
              ext.backgroundModule ||
                Regex("(?m)^\\s*(?:import\\s+(?:[\\w*{]|['\"])|export\\s+(?:default|const|let|var|function|class|\\{|\\*))")
                  .containsMatchIn(js)
            val typeAttr = if (looksModule) " type=\"module\"" else ""
            "<script$typeAttr src=\"$VIRTUAL_ASSET_ORIGIN/${ext.id}/$clean\"></script>"
          }
        """
        <!DOCTYPE html><html><head><meta charset="utf-8">$shimTag</head>
        <body>$scriptsHtml</body></html>
        """.trimIndent()
      }

    val fireInstalledJs =
      """
      (function(){
        try {
          if (window.__atFireOnInstalled) window.__atFireOnInstalled('install');
        } catch(e){}
      })();
      """.trimIndent()

    wv.webChromeClient =
      object : WebChromeClient() {
        override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean = true
      }

    wv.webViewClient =
      object : WebViewClient() {
        override fun shouldInterceptRequest(
          view: WebView,
          request: WebResourceRequest,
        ): WebResourceResponse? = interceptRequest(request)

        override fun onPageFinished(view: WebView, url: String?) {
          view.postDelayed({ view.evaluateJavascript(fireInstalledJs, null) }, 150L)
          view.postDelayed(
            {
              runCatching {
                view.stopLoading()
                view.destroy()
              }
            },
            1800L,
          )
        }
      }

    val basePage = ext.backgroundPage?.let(::cleanRelativePath) ?: "_bg_seed.html"
    wv.loadDataWithBaseURL(
      "$VIRTUAL_ASSET_ORIGIN/${ext.id}/$basePage",
      bgHtml,
      "text/html",
      "UTF-8",
      null,
    )
  }

  fun toggleExtension(extId: String, enabled: Boolean) {
    val updated =
      _extensions.value.map { if (it.id == extId) it.copy(enabled = enabled) else it }
    _extensions.value = updated
    saveRegistry(updated)
    bumpRevision()
  }

  fun removeExtension(extId: String) {
    val target = _extensions.value.firstOrNull { it.id == extId }
    val updated = _extensions.value.filterNot { it.id == extId }
    _extensions.value = updated
    saveRegistry(updated)
    storageCaches.remove(extId)
    storageLocks.remove(extId)
    runtimeKvGlobal.remove(extId)
    runtimeKvTabScoped.keys.filter { it.startsWith("${extId}:") }.forEach { runtimeKvTabScoped.remove(it) }
    if (target != null) {
      runCatching { File(target.directoryPath).deleteRecursively() }
    }
    bumpRevision()
  }

  fun listExtensionFiles(ext: InstalledExtension): List<Pair<String, Long>> {
    val root = File(ext.directoryPath)
    if (!root.exists()) return emptyList()
    val prefix = root.absolutePath.trimEnd(File.separatorChar) + File.separator
    return root
      .walkTopDown()
      .filter { it.isFile }
      .map { f -> f.absolutePath.removePrefix(prefix).replace('\\', '/') to f.length() }
      .sortedBy { it.first }
      .toList()
  }

  fun readTextAsset(extId: String, relPath: String): String? {
    return readBytesAsset(extId, relPath)?.toString(Charsets.UTF_8)
  }

  fun readBytesAsset(extId: String, relPath: String): ByteArray? {
    val file = resolveAssetFile(extId, relPath) ?: return null
    return runCatching { file.readBytes() }.getOrNull()
  }

  fun readAssetMeta(extId: String, relPath: String): String {
    val file = resolveAssetFile(extId, relPath)
      ?: return JSONObject().apply {
        put("ok", false)
        put("error", "Asset not found: $relPath")
      }.toString()
    val size = file.length()
    val chunks = ((size + DEFAULT_CHUNK_SIZE - 1) / DEFAULT_CHUNK_SIZE).coerceAtLeast(1L)
    return JSONObject()
      .apply {
        put("ok", true)
        put("size", size)
        put("mimeType", guessMimeType(relPath))
        put("chunkSize", DEFAULT_CHUNK_SIZE)
        put("chunks", chunks)
      }
      .toString()
  }

  fun readAssetChunkBase64(extId: String, relPath: String, offset: Long, length: Int): String {
    val file = resolveAssetFile(extId, relPath) ?: return ""
    val safeOffset = offset.coerceAtLeast(0L)
    val safeLen = length.coerceIn(1, 2 * 1024 * 1024)
    return runCatching {
      RandomAccessFile(file, "r").use { raf ->
        val total = raf.length()
        if (safeOffset >= total) return ""
        val toRead = minOf(safeLen.toLong(), total - safeOffset).toInt()
        val buf = ByteArray(toRead)
        raf.seek(safeOffset)
        raf.readFully(buf)
        Base64.encodeToString(buf, Base64.NO_WRAP)
      }
    }.getOrDefault("")
  }

  private fun resolveAssetFile(extId: String, relPath: String): File? {
    val ext = _extensions.value.firstOrNull { it.id.equals(extId, ignoreCase = true) } ?: return null
    val decoded = Uri.decode(relPath.substringBefore('?').substringBefore('#'))
    val clean = cleanRelativePath(decoded)
    if (clean.isBlank()) return null
    val root = File(ext.directoryPath)
    val file = File(root, clean)
    if (!file.exists() || !file.isFile) return null
    val canonicalRoot = root.canonicalPath + File.separator
    if (!file.canonicalPath.startsWith(canonicalRoot)) return null
    return file
  }

  fun interceptRequest(request: WebResourceRequest): WebResourceResponse? {
    val uri = request.url ?: return null
    val host = uri.host?.lowercase(Locale.US) ?: return null
    if (host != VIRTUAL_ASSET_HOST) return null

    val corsHeaders =
      mapOf(
        "Access-Control-Allow-Origin" to "*",
        "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
        "Access-Control-Allow-Headers" to "*",
        "Cross-Origin-Resource-Policy" to "cross-origin",
      )
    if (request.method.equals("OPTIONS", ignoreCase = true)) {
      return WebResourceResponse(
        "text/plain",
        "utf-8",
        204,
        "No Content",
        corsHeaders,
        ByteArrayInputStream(ByteArray(0)),
      )
    }

    val rawPath = uri.path?.trimStart('/').orEmpty()
    if (rawPath.isBlank()) return null
    val slashIdx = rawPath.indexOf('/')
    if (slashIdx <= 0 || slashIdx >= rawPath.length - 1) return null
    val extId = rawPath.substring(0, slashIdx)
    val relPath = rawPath.substring(slashIdx + 1)

    val bytes = readBytesAsset(extId, relPath) ?: return null
    val mime = guessMimeType(relPath)
    val encoding =
      if (
        mime.startsWith("text/") ||
          mime == "application/javascript" ||
          mime == "application/json" ||
          mime == "image/svg+xml"
      ) {
        "UTF-8"
      } else {
        null
      }
    return WebResourceResponse(mime, encoding, 200, "OK", corsHeaders, ByteArrayInputStream(bytes))
  }

  private fun loadStorageMap(extId: String): ConcurrentHashMap<String, Any> {
    return storageCaches.getOrPut(extId) {
      val map = ConcurrentHashMap<String, Any>()
      val file = storageFileFor(extId)
      if (file.exists() && file.isFile) {
        runCatching {
          val obj = JSONObject(file.readText(Charsets.UTF_8))
          val it = obj.keys()
          while (it.hasNext()) {
            val k = it.next()
            val v = obj.get(k)
            if (v != JSONObject.NULL) {
              map[k] = v
            }
          }
        }
      }
      map
    }
  }

  private fun persistStorageMap(extId: String, map: ConcurrentHashMap<String, Any>) {
    val dir = File(baseDir, extId)
    if (!dir.exists()) return
    val obj = JSONObject()
    for ((k, v) in map) {
      obj.put(k, v)
    }
    storageFileFor(extId).writeText(obj.toString(), Charsets.UTF_8)
  }

  fun storageGet(extId: String, keysJson: String): String {
    synchronized(getStorageLock(extId)) {
      val map = loadStorageMap(extId)
      val out = JSONObject()
      val trimmed = keysJson.trim()
      if (trimmed.isEmpty() || trimmed == "null") {
        for ((k, v) in map) {
          out.put(k, v)
        }
        return out.toString()
      }
      if (trimmed.startsWith("[")) {
        val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return "{}"
        for (i in 0 until arr.length()) {
          val k = arr.optString(i)
          if (k.isNotEmpty() && map.containsKey(k)) {
            out.put(k, map[k])
          }
        }
        return out.toString()
      }
      if (trimmed.startsWith("{")) {
        val defaults = runCatching { JSONObject(trimmed) }.getOrNull() ?: return "{}"
        val it = defaults.keys()
        while (it.hasNext()) {
          val k = it.next()
          out.put(k, map[k] ?: defaults.get(k))
        }
        return out.toString()
      }
      val singleKey = trimmed.trim('"')
      if (singleKey.isNotEmpty() && map.containsKey(singleKey)) {
        out.put(singleKey, map[singleKey])
      }
      return out.toString()
    }
  }

  fun storageSet(extId: String, itemsJson: String): String {
    val incoming = runCatching { JSONObject(itemsJson) }.getOrNull() ?: return "{}"
    val changes = JSONObject()
    synchronized(getStorageLock(extId)) {
      val map = loadStorageMap(extId)
      val it = incoming.keys()
      while (it.hasNext()) {
        val k = it.next()
        val newVal = incoming.get(k)
        val oldVal = map[k]
        val entry = JSONObject()
        if (oldVal != null) entry.put("oldValue", oldVal)
        if (newVal == JSONObject.NULL) {
          map.remove(k)
        } else {
          map[k] = newVal
          entry.put("newValue", newVal)
        }
        changes.put(k, entry)
      }
      persistStorageMap(extId, map)
    }
    val changesStr = changes.toString()
    if (changes.length() > 0) {
      onStorageChanged?.invoke(extId, changesStr)
    }
    return changesStr
  }

  fun storageRemove(extId: String, keysJson: String): String {
    val trimmed = keysJson.trim()
    val keys = mutableListOf<String>()
    if (trimmed.startsWith("[")) {
      val arr = runCatching { JSONArray(trimmed) }.getOrNull()
      if (arr != null) {
        for (i in 0 until arr.length()) {
          val k = arr.optString(i)
          if (k.isNotEmpty()) keys.add(k)
        }
      }
    } else {
      val single = trimmed.trim('"')
      if (single.isNotEmpty()) keys.add(single)
    }
    if (keys.isEmpty()) return "{}"

    val changes = JSONObject()
    synchronized(getStorageLock(extId)) {
      val map = loadStorageMap(extId)
      for (k in keys) {
        val oldVal = map.remove(k)
        if (oldVal != null) {
          changes.put(k, JSONObject().apply { put("oldValue", oldVal) })
        }
      }
      persistStorageMap(extId, map)
    }
    val changesStr = changes.toString()
    if (changes.length() > 0) {
      onStorageChanged?.invoke(extId, changesStr)
    }
    return changesStr
  }

  fun storageClear(extId: String): String {
    val changes = JSONObject()
    synchronized(getStorageLock(extId)) {
      val map = loadStorageMap(extId)
      for ((k, oldVal) in map) {
        changes.put(k, JSONObject().apply { put("oldValue", oldVal) })
      }
      map.clear()
      persistStorageMap(extId, map)
    }
    val changesStr = changes.toString()
    if (changes.length() > 0) {
      onStorageChanged?.invoke(extId, changesStr)
    }
    return changesStr
  }

  fun handleRuntimeMessage(extId: String, tabIndex: Int, messageJson: String): String {
    val msg = runCatching { JSONObject(messageJson) }.getOrNull()
      ?: return JSONObject().put("ok", false).put("error", "Invalid message JSON").toString()

    val op =
      msg.optString("type").ifBlank { msg.optString("action").ifBlank { msg.optString("cmd") } }
        .uppercase(Locale.US)
    val tabSpecific = msg.optBoolean("tab_specific", false)
    val key = msg.optString("key")

    return when (op) {
      "KV_SET" -> {
        if (key.isBlank()) {
          JSONObject().put("ok", false).put("error", "Missing key").toString()
        } else {
          val value = if (msg.has("value")) msg.get("value") else JSONObject.NULL
          val store =
            if (tabSpecific) {
              runtimeKvTabScoped.getOrPut("$extId:$tabIndex") { ConcurrentHashMap() }
            } else {
              runtimeKvGlobal.getOrPut(extId) { ConcurrentHashMap() }
            }
          if (value == JSONObject.NULL) {
            store.remove(key)
          } else {
            store[key] = value
          }
          JSONObject().apply {
            put("ok", true)
            put("key", key)
            put("value", value)
            put("tab_specific", tabSpecific)
          }.toString()
        }
      }
      "KV_GET" -> {
        if (key.isBlank()) {
          JSONObject().put("ok", false).put("error", "Missing key").toString()
        } else {
          val store =
            if (tabSpecific) {
              runtimeKvTabScoped["$extId:$tabIndex"]
            } else {
              runtimeKvGlobal[extId]
            }
          var found = store?.get(key)
          if (found == null && !tabSpecific) {
            found = loadStorageMap(extId)[key]
          }
          JSONObject().apply {
            put("ok", true)
            put("key", key)
            put("value", found ?: JSONObject.NULL)
            put("tab_specific", tabSpecific)
          }.toString()
        }
      }
      else -> JSONObject().apply {
        put("ok", true)
        put("received", true)
      }.toString()
    }
  }

  fun buildDocumentStartScript(): String {
    val currentRev = _revision.value
    if (cachedDocStartRevision == currentRev && cachedDocStartScript.isNotEmpty()) {
      return cachedDocStartScript
    }
    val enabledExts = _extensions.value.filter { it.enabled }
    val script = compileDocumentStartScript(enabledExts)
    cachedDocStartScript = script
    cachedDocStartRevision = currentRev
    return script
  }

  fun buildPopupInitScript(extId: String): String {
    val ext = _extensions.value.firstOrNull { it.id == extId } ?: return ""
    return buildExtensionRuntimeShimJs(ext, isBackground = false)
  }

  private fun compileDocumentStartScript(enabledExts: List<InstalledExtension>): String {
    if (enabledExts.isEmpty()) {
      return "/* No active user extensions */"
    }

    val allDnrRules =
      enabledExts.flatMap { ext ->
        ext.dnrRedirectRules.map { rule ->
          JSONObject().apply {
            put("regexFilter", rule.regexFilter)
            put("resourceTypes", JSONArray(rule.resourceTypes))
            put("queryParams", JSONObject(rule.queryParams))
          }
        }
      }

    val sb = StringBuilder()
    sb.append("(function(){\n")
    sb.append("'use strict';\n")
    sb.append("var __B = window.__AT_EXT_BRIDGE__;\n")
    sb.append("if (!__B) return;\n")

    // 1. DeclarativeNetRequest queryTransform hooks (HTMLIFrameElement.src, Element.setAttribute, sub-frame location)
    if (allDnrRules.isNotEmpty()) {
      val dnrJson = JSONArray(allDnrRules).toString()
      sb.append(buildDnrHookJs(dnrJson)).append("\n")
    }

    // 2. Resilient window.fetch fallback for https://ext-assets.local/<extId>/<path> via __AT_EXT_BRIDGE__ chunked reads
    sb.append(buildFetchFallbackJs()).append("\n")

    // 3. Shared chrome.* shim factory + storage.onChanged relay
    sb.append(buildSharedShimFactoryJs()).append("\n")

    // 4. Register each enabled extension's matching content scripts
    for (ext in enabledExts) {
      if (ext.contentScripts.isEmpty()) continue
      val manifestObj = runCatching { JSONObject(ext.manifestJson) }.getOrNull()
        ?: JSONObject().apply {
          put("manifest_version", 3)
          put("name", ext.name)
          put("version", ext.version)
          put("description", ext.description)
        }
      val i18nMap = loadI18nMessages(ext)

      sb.append("(function(){\n")
      sb.append("  var EXT_ID = ").append(JSONObject.quote(ext.id)).append(";\n")
      sb.append("  var EXT_MANIFEST = ").append(manifestObj.toString()).append(";\n")
      sb.append("  var EXT_I18N = ").append(i18nMap.toString()).append(";\n")
      sb.append("  var __extChrome = window.__atBuildChromeShim(EXT_ID, EXT_MANIFEST, EXT_I18N, false);\n")
      sb.append("  var __href = String(window.location.href || '');\n")
      sb.append("  var __isTop = (window === window.top);\n")

      for ((ruleIdx, rule) in ext.contentScripts.withIndex()) {
        if (rule.matches.isEmpty()) continue
        val matchesJson = JSONArray(rule.matches).toString()
        val excludesJson = JSONArray(rule.excludeMatches).toString()

        sb.append("  (function(){\n")
        sb.append("    if (!").append(rule.allFrames).append(" && !__isTop) return;\n")
        sb.append("    if (!window.__atMatchesRule(__href, ").append(matchesJson).append(", ").append(excludesJson).append(")) return;\n")

        val cssBlock = StringBuilder()
        for (cssRel in rule.cssFiles) {
          val cssText = readTextAsset(ext.id, cssRel) ?: continue
          val safeId = "__atCss_${ext.id}_${ruleIdx}_${cssRel}".replace(Regex("[^a-zA-Z0-9_]"), "_")
          cssBlock.append(
            """
            (function(){
              var injectCss = function(){
                try {
                  if (document.getElementById('$safeId')) return;
                  var host = document.head || document.documentElement;
                  if (!host) return;
                  var st = document.createElement('style');
                  st.id = '$safeId';
                  st.textContent = ${JSONObject.quote(cssText)};
                  host.appendChild(st);
                } catch(e){}
              };
              if (document.head || document.documentElement) injectCss();
              else document.addEventListener('DOMContentLoaded', injectCss, { once: true });
            })();
            """.trimIndent()
          ).append("\n")
        }

        val jsRunner = StringBuilder()
        jsRunner.append(cssBlock)
        for (jsRel in rule.jsFiles) {
          val jsBytes = readBytesAsset(ext.id, jsRel) ?: continue
          val safeKey = "__atRan_${ext.id}_${jsRel}".replace(Regex("[^a-zA-Z0-9_]"), "_")
          jsRunner.append("if (!window['$safeKey']) { window['$safeKey'] = true;\n")
          if (jsBytes.size <= INLINE_SCRIPT_MAX_BYTES) {
            val rawJs = sanitizeJsLineSeparators(jsBytes.toString(Charsets.UTF_8))
            jsRunner.append("try {\n")
            jsRunner.append("(function(chrome, browser){\n")
            jsRunner.append(rawJs).append("\n")
            jsRunner.append("})(__extChrome, __extChrome);\n")
            jsRunner.append("} catch(e) { try { __B.logEvent(EXT_ID, 'ERROR', 'CS error ($jsRel): ' + (e && e.message || e)); } catch(_){} }\n")
          } else {
            // Lazy-load large scripts (> 24 KB) via __AT_EXT_BRIDGE__
            jsRunner.append("try {\n")
            jsRunner.append("  var __code = __B.readTextAsset(EXT_ID, ").append(JSONObject.quote(jsRel)).append(");\n")
            jsRunner.append("  if (__code) {\n")
            jsRunner.append("    var __fn = new Function('chrome', 'browser', __code);\n")
            jsRunner.append("    __fn(__extChrome, __extChrome);\n")
            jsRunner.append("  }\n")
            jsRunner.append("} catch(e) { try { __B.logEvent(EXT_ID, 'ERROR', 'Lazy CS error ($jsRel): ' + (e && e.message || e)); } catch(_){} }\n")
          }
          jsRunner.append("}\n")
        }

        if (rule.runAt == "document_start") {
          sb.append(jsRunner)
        } else {
          sb.append("    var __runDeferred = function(){\n")
          sb.append(jsRunner)
          sb.append("    };\n")
          sb.append("    if (document.readyState === 'loading') {\n")
          sb.append("      document.addEventListener('DOMContentLoaded', __runDeferred, { once: true });\n")
          sb.append("    } else {\n")
          sb.append("      __runDeferred();\n")
          sb.append("    }\n")
        }
        sb.append("  })();\n")
      }

      sb.append("})();\n")
    }

    sb.append("})();\n")
    return sb.toString()
  }

  private fun buildExtensionRuntimeShimJs(ext: InstalledExtension, isBackground: Boolean): String {
    val manifestObj = runCatching { JSONObject(ext.manifestJson) }.getOrNull()
      ?: JSONObject().apply {
        put("manifest_version", 3)
        put("name", ext.name)
        put("version", ext.version)
        put("description", ext.description)
      }
    val i18nMap = loadI18nMessages(ext)
    return buildString {
      append("(function(){\n")
      append("'use strict';\n")
      append(buildFetchFallbackJs()).append("\n")
      append(buildSharedShimFactoryJs()).append("\n")
      append("var __c = window.__atBuildChromeShim(")
      append(JSONObject.quote(ext.id)).append(", ")
      append(manifestObj.toString()).append(", ")
      append(i18nMap.toString()).append(", ")
      append(if (isBackground) "true" else "false")
      append(");\n")
      if (isBackground) {
        append(
          """
          if (typeof window.importScripts !== 'function') {
            window.importScripts = function() {
              for (var i = 0; i < arguments.length; i++) {
                var p = String(arguments[i] || '').replace(/^\/+/, '');
                var u = p.indexOf('://') >= 0 ? p : ('$VIRTUAL_ASSET_ORIGIN/' + ${JSONObject.quote(ext.id)} + '/' + p);
                var xhr = new XMLHttpRequest();
                xhr.open('GET', u, false);
                xhr.send(null);
                if (xhr.status >= 200 && xhr.status < 400 && xhr.responseText) {
                  (0, eval)(xhr.responseText);
                }
              }
            };
          }
          """.trimIndent()
        ).append("\n")
      }
      append("window.chrome = __c;\n")
      append("if (typeof window.browser === 'undefined') window.browser = __c;\n")
      append("})();\n")
    }
  }

  private fun buildDnrHookJs(dnrRulesJson: String): String {
    return """
      if (!window.__atDnrHooksInstalled) {
        window.__atDnrHooksInstalled = true;
        var __dnrRules = $dnrRulesJson;
        var __applyDnr = function(rawUrl, resType) {
          try {
            if (!rawUrl || typeof rawUrl !== 'string') return rawUrl;
            if (!/^https?:\/\//i.test(rawUrl)) return rawUrl;
            var cur = rawUrl;
            for (var i = 0; i < __dnrRules.length; i++) {
              var r = __dnrRules[i];
              if (r.resourceTypes && r.resourceTypes.length > 0 && r.resourceTypes.indexOf(resType) === -1) continue;
              var re = new RegExp(r.regexFilter, 'i');
              if (!re.test(cur)) continue;
              var u = new URL(cur);
              var qp = r.queryParams || {};
              var keys = Object.keys(qp);
              for (var j = 0; j < keys.length; j++) {
                u.searchParams.set(keys[j], qp[keys[j]]);
              }
              cur = u.toString();
            }
            return cur;
          } catch(e) { return rawUrl; }
        };

        if (window !== window.top) {
          var rewrittenSelf = __applyDnr(String(window.location.href || ''), 'sub_frame');
          if (rewrittenSelf && rewrittenSelf !== window.location.href) {
            try { window.location.replace(rewrittenSelf); return; } catch(e){}
          }
        }

        try {
          var srcDesc = Object.getOwnPropertyDescriptor(HTMLIFrameElement.prototype, 'src');
          if (srcDesc && srcDesc.set) {
            var origSet = srcDesc.set;
            Object.defineProperty(HTMLIFrameElement.prototype, 'src', {
              configurable: true,
              enumerable: srcDesc.enumerable,
              get: srcDesc.get,
              set: function(val) {
                return origSet.call(this, __applyDnr(String(val || ''), 'sub_frame'));
              }
            });
          }
        } catch(e){}

        try {
          var origSetAttr = Element.prototype.setAttribute;
          Element.prototype.setAttribute = function(name, value) {
            if (this instanceof HTMLIFrameElement && String(name).toLowerCase() === 'src') {
              value = __applyDnr(String(value || ''), 'sub_frame');
            }
            return origSetAttr.call(this, name, value);
          };
        } catch(e){}
      }
    """.trimIndent()
  }

  private fun buildFetchFallbackJs(): String {
    return """
      if (!window.__atFetchWrapped && typeof window.fetch === 'function') {
        window.__atFetchWrapped = true;
        var __origFetch = window.fetch.bind(window);
        var __readViaBridge = function(urlStr) {
          var B = window.__AT_EXT_BRIDGE__;
          if (!B || !B.readAssetMeta || !B.readAssetChunk) return null;
          var m = /^https:\/\/ext-assets\.local\/([^\/]+)\/(.+)$/i.exec(urlStr);
          if (!m) return null;
          var extId = m[1];
          var relPath = m[2].split('?')[0].split('#')[0];
          var meta = JSON.parse(B.readAssetMeta(extId, relPath) || '{}');
          if (!meta.ok) return null;
          var total = Number(meta.size || 0);
          var chunkSize = Number(meta.chunkSize || 262144);
          var out = new Uint8Array(total);
          var offset = 0;
          while (offset < total) {
            var b64 = B.readAssetChunk(extId, relPath, offset, chunkSize);
            if (!b64) break;
            var bin = atob(b64);
            for (var i = 0; i < bin.length && (offset + i) < total; i++) {
              out[offset + i] = bin.charCodeAt(i);
            }
            offset += bin.length;
            if (bin.length === 0) break;
          }
          var mime = meta.mimeType || 'application/octet-stream';
          return new Response(out.buffer, {
            status: 200,
            statusText: 'OK',
            headers: {
              'Content-Type': mime,
              'Access-Control-Allow-Origin': '*',
              'Cross-Origin-Resource-Policy': 'cross-origin'
            }
          });
        };
        window.fetch = function(input, init) {
          var urlStr = typeof input === 'string' ? input : (input && input.url) || '';
          if (/^https:\/\/ext-assets\.local\//i.test(urlStr)) {
            return __origFetch(input, init).then(function(resp) {
              if (resp && resp.ok) return resp;
              var fb = __readViaBridge(urlStr);
              return fb || resp;
            }).catch(function(err) {
              var fb = __readViaBridge(urlStr);
              if (fb) return fb;
              throw err;
            });
          }
          return __origFetch(input, init);
        };
      }
    """.trimIndent()
  }

  private fun buildSharedShimFactoryJs(): String {
    return """
      if (!window.__atMatchesRule) {
        var __patternToRegex = function(pat) {
          pat = String(pat || '').trim();
          if (pat === '<all_urls>' || pat === '*') return /^https?:\/\/.+$/i;
          var sep = pat.indexOf('://');
          if (sep <= 0) return null;
          var scheme = pat.slice(0, sep);
          var rest = pat.slice(sep + 3);
          var slash = rest.indexOf('/');
          var host = slash >= 0 ? rest.slice(0, slash) : rest;
          var path = slash >= 0 ? rest.slice(slash) : '/*';
          var esc = function(s) { return s.replace(/[.*+?^${'$'}{}()|[\]\\]/g, '\\${'$'}&'); };
          var sRx = scheme === '*' ? 'https?' : esc(scheme);
          var hRx = host === '*' ? '[^/]+' : (host.indexOf('*.') === 0 ? '(?:[^/]+\\.)?' + esc(host.slice(2)) : esc(host));
          var pRx = '';
          for (var i = 0; i < path.length; i++) {
            pRx += (path[i] === '*') ? '.*' : esc(path[i]);
          }
          try { return new RegExp('^' + sRx + '://' + hRx + pRx + '${'$'}', 'i'); } catch(e) { return null; }
        };
        window.__atMatchesRule = function(url, matches, excludes) {
          if (!/^https?:\/\//i.test(url)) return false;
          var ok = false;
          for (var i = 0; i < matches.length; i++) {
            var rx = __patternToRegex(matches[i]);
            if (rx && rx.test(url)) { ok = true; break; }
          }
          if (!ok) return false;
          for (var j = 0; j < excludes.length; j++) {
            var ex = __patternToRegex(excludes[j]);
            if (ex && ex.test(url)) return false;
          }
          return true;
        };
      }

      if (!window.__atStorageListenersByExt) {
        window.__atStorageListenersByExt = {};
        window.__atNotifyStorageChanged = function(extId, changesJson) {
          var list = window.__atStorageListenersByExt[extId];
          if (!list || !list.length) return;
          try {
            var ch = JSON.parse(changesJson || '{}');
            for (var i = 0; i < list.length; i++) {
              try { list[i](ch, 'local'); } catch(e){}
            }
          } catch(e){}
        };
      }

      if (!window.__atBuildChromeShim) {
        window.__atBuildChromeShim = function(extId, manifestObj, i18nMap, isBg) {
          var B = window.__AT_EXT_BRIDGE__;
          var msgListeners = [];
          var installedListeners = [];
          var storageListeners = window.__atStorageListenersByExt[extId] || (window.__atStorageListenersByExt[extId] = []);

          var makeStorageArea = function() {
            return {
              get: function(keys, cb) {
                var r = {};
                try {
                  var kArg = keys == null ? 'null' : JSON.stringify(keys);
                  r = JSON.parse((B && B.storageGet) ? B.storageGet(extId, kArg) : '{}');
                } catch(e){}
                if (typeof cb === 'function') setTimeout(function(){ cb(r); }, 0);
                return Promise.resolve(r);
              },
              set: function(items, cb) {
                try {
                  if (B && B.storageSet) B.storageSet(extId, JSON.stringify(items || {}));
                } catch(e){}
                if (typeof cb === 'function') setTimeout(function(){ cb(); }, 0);
                return Promise.resolve();
              },
              remove: function(keys, cb) {
                try {
                  var arr = Array.isArray(keys) ? keys : [keys];
                  if (B && B.storageRemove) B.storageRemove(extId, JSON.stringify(arr));
                } catch(e){}
                if (typeof cb === 'function') setTimeout(function(){ cb(); }, 0);
                return Promise.resolve();
              },
              clear: function(cb) {
                try {
                  if (B && B.storageClear) B.storageClear(extId);
                } catch(e){}
                if (typeof cb === 'function') setTimeout(function(){ cb(); }, 0);
                return Promise.resolve();
              }
            };
          };

          var localArea = makeStorageArea();
          var syncArea = makeStorageArea();

          var sendMsg = function(a, b, c) {
            var msg = a;
            var cb = typeof b === 'function' ? b : (typeof c === 'function' ? c : undefined);
            if (typeof a === 'string' && arguments.length >= 2 && typeof b !== 'function') {
              msg = b;
              cb = typeof c === 'function' ? c : undefined;
            }
            var res = undefined;
            try {
              var raw = (B && B.sendRuntimeMessage) ? B.sendRuntimeMessage(extId, JSON.stringify(msg === undefined ? {} : msg)) : '{}';
              res = JSON.parse(raw || '{}');
            } catch(e){}
            if (typeof cb === 'function') setTimeout(function(){ cb(res); }, 0);
            return Promise.resolve(res);
          };

          if (isBg) {
            window.__atFireOnInstalled = function(reason) {
              for (var i = 0; i < installedListeners.length; i++) {
                try { installedListeners[i]({ reason: reason || 'install' }); } catch(e){}
              }
            };
          }

          var noopEv = function() {
            return { addListener: function(){}, removeListener: function(){}, hasListener: function(){ return false; } };
          };

          var shim = {
            runtime: {
              id: extId,
              lastError: null,
              getURL: function(p) {
                return '$VIRTUAL_ASSET_ORIGIN/' + extId + '/' + String(p || '').replace(/^\/+/, '');
              },
              getManifest: function() { return manifestObj; },
              sendMessage: sendMsg,
              onMessage: {
                addListener: function(fn) { if (typeof fn === 'function' && msgListeners.indexOf(fn) === -1) msgListeners.push(fn); },
                removeListener: function(fn) { var i = msgListeners.indexOf(fn); if (i >= 0) msgListeners.splice(i, 1); },
                hasListener: function(fn) { return msgListeners.indexOf(fn) >= 0; }
              },
              onInstalled: {
                addListener: function(fn) { if (typeof fn === 'function' && installedListeners.indexOf(fn) === -1) installedListeners.push(fn); },
                removeListener: function(fn) { var i = installedListeners.indexOf(fn); if (i >= 0) installedListeners.splice(i, 1); },
                hasListener: function(fn) { return installedListeners.indexOf(fn) >= 0; }
              },
              onStartup: noopEv()
            },
            storage: {
              local: localArea,
              sync: syncArea,
              managed: localArea,
              onChanged: {
                addListener: function(fn) { if (typeof fn === 'function' && storageListeners.indexOf(fn) === -1) storageListeners.push(fn); },
                removeListener: function(fn) { var i = storageListeners.indexOf(fn); if (i >= 0) storageListeners.splice(i, 1); },
                hasListener: function(fn) { return storageListeners.indexOf(fn) >= 0; }
              }
            },
            permissions: {
              contains: function(p, cb) { if (typeof cb === 'function') cb(true); return Promise.resolve(true); },
              request: function(p, cb) { if (typeof cb === 'function') cb(true); return Promise.resolve(true); },
              getAll: function(cb) { var r = { origins: ['<all_urls>'], permissions: ['storage'] }; if (typeof cb === 'function') cb(r); return Promise.resolve(r); },
              remove: function(p, cb) { if (typeof cb === 'function') cb(true); return Promise.resolve(true); }
            },
            i18n: {
              getMessage: function(k, subs) {
                var val = (i18nMap && i18nMap[k]) || k;
                if (Array.isArray(subs)) {
                  for (var i = 0; i < subs.length; i++) {
                    val = val.replace('${'$'}' + (i + 1), String(subs[i]));
                  }
                }
                return val;
              },
              getUILanguage: function() { return (navigator.language || 'en-US'); }
            },
            action: {
              setBadgeText: function(o, cb){ if (cb) cb(); return Promise.resolve(); },
              setBadgeBackgroundColor: function(o, cb){ if (cb) cb(); return Promise.resolve(); },
              setTitle: function(o, cb){ if (cb) cb(); return Promise.resolve(); },
              onClicked: noopEv()
            },
            tabs: {
              query: function(q, cb){ var r = [{ id: 1, active: true, url: location.href }]; if (cb) cb(r); return Promise.resolve(r); },
              sendMessage: function(id, m, o, cb){ var fn = typeof o === 'function' ? o : cb; if (fn) fn({}); return Promise.resolve({}); },
              onUpdated: noopEv()
            }
          };
          shim.browserAction = shim.action;
          if (!window.chrome) window.chrome = shim;
          if (!window.browser) window.browser = shim;
          return shim;
        };
      }
    """.trimIndent()
  }

  private fun loadI18nMessages(ext: InstalledExtension): JSONObject {
    val out = JSONObject()
    val locale = ext.manifestJson.let { raw ->
      runCatching { JSONObject(raw).optString("default_locale") }.getOrDefault("")
    }.ifBlank { "en" }
    val candidates = listOf("_locales/$locale/messages.json", "_locales/en/messages.json")
    for (rel in candidates) {
      val txt = readTextAsset(ext.id, rel) ?: continue
      val parsed = runCatching { JSONObject(txt) }.getOrNull() ?: continue
      val it = parsed.keys()
      while (it.hasNext()) {
        val k = it.next()
        val msg = parsed.optJSONObject(k)?.optString("message").orEmpty()
        if (msg.isNotEmpty()) out.put(k, msg)
      }
      if (out.length() > 0) break
    }
    return out
  }

  private fun unzipSafely(rawBytes: ByteArray, zipOffset: Int, targetDir: File) {
    val canonicalTarget = targetDir.canonicalPath + File.separator
    ZipInputStream(ByteArrayInputStream(rawBytes, zipOffset, rawBytes.size - zipOffset)).use { zis ->
      var entry = zis.nextEntry
      while (entry != null) {
        val cleanName = entry.name.replace('\\', '/').trimStart('/')
        if (cleanName.isNotEmpty()) {
          val outFile = File(targetDir, cleanName)
          val canonicalOut = outFile.canonicalPath
          if (!canonicalOut.startsWith(canonicalTarget) && canonicalOut != targetDir.canonicalPath) {
            error("Unsafe path inside extension archive: $cleanName")
          }
          if (entry.isDirectory) {
            outFile.mkdirs()
          } else {
            outFile.parentFile?.mkdirs()
            outFile.outputStream().use { zis.copyTo(it) }
          }
        }
        zis.closeEntry()
        entry = zis.nextEntry
      }
    }
  }

  private fun copyDirectoryContents(srcDir: File, destDir: File) {
    val canonicalSrc = srcDir.canonicalPath + File.separator
    srcDir.walkTopDown().forEach { item ->
      if (item == srcDir) return@forEach
      val rel = item.canonicalPath.removePrefix(canonicalSrc)
      val out = File(destDir, rel)
      if (item.isDirectory) {
        out.mkdirs()
      } else {
        out.parentFile?.mkdirs()
        item.inputStream().use { inp -> out.outputStream().use { outp -> inp.copyTo(outp) } }
      }
    }
  }

  private fun deriveExtensionId(manifest: JSONObject, name: String): String {
    val keySeed = manifest.optString("key").ifBlank { name.trim().lowercase(Locale.US) }
    val digest = MessageDigest.getInstance("SHA-256").digest(keySeed.toByteArray(Charsets.UTF_8))
    val hex = digest.take(6).joinToString("") { "%02x".format(it) }
    val slug =
      name
        .lowercase(Locale.US)
        .replace(Regex("[^a-z0-9]+"), "_")
        .trim('_')
        .take(14)
        .ifBlank { "ext" }
    return "${slug}_${hex}"
  }

  private fun findManifestFile(dir: File): File? {
    val direct = File(dir, "manifest.json")
    if (direct.exists()) return direct
    return dir.walkTopDown().maxDepth(3).firstOrNull { it.isFile && it.name == "manifest.json" }
  }

  private fun cleanRelativePath(raw: String): String =
    raw.trim().replace('\\', '/').trimStart('/').removePrefix("./")

  private fun sanitizeJsLineSeparators(js: String): String =
    js.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

  private fun safeInlineScript(js: String): String =
    js.replace("</script", "<\\/script", ignoreCase = true)

  private fun injectHeadTag(html: String, tag: String): String {
    val headMatch = Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE).find(html)
    return if (headMatch != null) {
      html.replaceRange(headMatch.range, "${headMatch.value}$tag")
    } else {
      "$tag$html"
    }
  }

  private fun computeDirStats(dir: File): Pair<Int, Long> {
    if (!dir.exists()) return 0 to 0L
    var count = 0
    var bytes = 0L
    dir.walkTopDown().filter { it.isFile && it.name != "storage_local.json" }.forEach {
      count++
      bytes += it.length()
    }
    return count to bytes
  }

  private fun guessMimeType(path: String): String {
    val clean = path.substringBefore('?').substringBefore('#').lowercase(Locale.US)
    return when {
      clean.endsWith(".js") || clean.endsWith(".mjs") -> "application/javascript"
      clean.endsWith(".css") -> "text/css"
      clean.endsWith(".html") || clean.endsWith(".htm") -> "text/html"
      clean.endsWith(".json") -> "application/json"
      clean.endsWith(".wasm") -> "application/wasm"
      clean.endsWith(".onnx") || clean.endsWith(".ort") || clean.endsWith(".tflite") ->
        "application/octet-stream"
      clean.endsWith(".png") -> "image/png"
      clean.endsWith(".jpg") || clean.endsWith(".jpeg") -> "image/jpeg"
      clean.endsWith(".svg") -> "image/svg+xml"
      clean.endsWith(".woff2") -> "font/woff2"
      clean.endsWith(".woff") -> "font/woff"
      clean.endsWith(".ttf") -> "font/ttf"
      clean.endsWith(".gif") -> "image/gif"
      clean.endsWith(".webp") -> "image/webp"
      clean.endsWith(".txt") -> "text/plain"
      else -> "application/octet-stream"
    }
  }

  private fun jsonToList(arr: JSONArray?): List<String> {
    if (arr == null) return emptyList()
    val out = mutableListOf<String>()
    for (i in 0 until arr.length()) {
      val s = arr.optString(i)
      if (s.isNotBlank()) out.add(s)
    }
    return out
  }

  private fun parseRules(arr: JSONArray?): List<ContentScriptRule> {
    if (arr == null) return emptyList()
    val out = mutableListOf<ContentScriptRule>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      out.add(
        ContentScriptRule(
          matches = jsonToList(obj.optJSONArray("matches")),
          excludeMatches = jsonToList(obj.optJSONArray("excludeMatches")),
          jsFiles = jsonToList(obj.optJSONArray("jsFiles")),
          cssFiles = jsonToList(obj.optJSONArray("cssFiles")),
          runAt = obj.optString("runAt", "document_idle"),
          allFrames = obj.optBoolean("allFrames", false),
        )
      )
    }
    return out
  }

  private fun parseDnrRulesFromManifest(rootDir: File, manifest: JSONObject): List<DnrQueryRedirectRule> {
    val dnrObj = manifest.optJSONObject("declarative_net_request") ?: return emptyList()
    val resources = dnrObj.optJSONArray("rule_resources") ?: return emptyList()
    val out = mutableListOf<DnrQueryRedirectRule>()
    val canonicalRoot = rootDir.canonicalPath + File.separator
    for (i in 0 until resources.length()) {
      val resObj = resources.optJSONObject(i) ?: continue
      if (!resObj.optBoolean("enabled", true)) continue
      val relPath = cleanRelativePath(resObj.optString("path"))
      if (relPath.isBlank()) continue
      val rulesFile = File(rootDir, relPath)
      if (!rulesFile.exists() || !rulesFile.isFile) continue
      if (!rulesFile.canonicalPath.startsWith(canonicalRoot)) continue
      val rulesArr = runCatching { JSONArray(rulesFile.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
      for (j in 0 until rulesArr.length()) {
        val rule = rulesArr.optJSONObject(j) ?: continue
        val action = rule.optJSONObject("action") ?: continue
        if (!action.optString("type").equals("redirect", ignoreCase = true)) continue
        val paramsArr =
          action.optJSONObject("redirect")
            ?.optJSONObject("transform")
            ?.optJSONObject("queryTransform")
            ?.optJSONArray("addOrReplaceParams")
            ?: continue
        val qParams = LinkedHashMap<String, String>()
        for (k in 0 until paramsArr.length()) {
          val pObj = paramsArr.optJSONObject(k) ?: continue
          val pKey = pObj.optString("key")
          val pVal = pObj.optString("value")
          if (pKey.isNotBlank()) qParams[pKey] = pVal
        }
        if (qParams.isEmpty()) continue
        val cond = rule.optJSONObject("condition") ?: continue
        val regexFilter =
          cond.optString("regexFilter").ifBlank {
            val urlFilter = cond.optString("urlFilter")
            if (urlFilter.isNotBlank()) Regex.escape(urlFilter).replace("\\*", ".*") else ""
          }
        if (regexFilter.isBlank()) continue
        val resourceTypes = jsonToList(cond.optJSONArray("resourceTypes"))
        out.add(DnrQueryRedirectRule(regexFilter, resourceTypes, qParams))
      }
    }
    return out
  }

  private fun parseDnrRules(arr: JSONArray?): List<DnrQueryRedirectRule> {
    if (arr == null) return emptyList()
    val out = mutableListOf<DnrQueryRedirectRule>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val regexFilter = obj.optString("regexFilter")
      if (regexFilter.isBlank()) continue
      val resourceTypes = jsonToList(obj.optJSONArray("resourceTypes"))
      val qpObj = obj.optJSONObject("queryParams")
      val qParams = LinkedHashMap<String, String>()
      if (qpObj != null) {
        val keys = qpObj.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          qParams[k] = qpObj.optString(k)
        }
      }
      if (qParams.isNotEmpty()) {
        out.add(DnrQueryRedirectRule(regexFilter, resourceTypes, qParams))
      }
    }
    return out
  }
}
