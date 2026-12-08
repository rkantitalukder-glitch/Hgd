package com.example

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.engine.ExtensionJsBridge
import com.example.engine.ExtensionManager
import com.example.model.CountryOption
import com.example.storage.TotpCodeGenerator
import com.example.storage.VaultRepository
import com.example.storage.VaultXlsxGenerator
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MetaAutoProTest {

  @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

  @Test
  fun `twenty consecutive automation cycles keep 4 tabs isolated and vault xlsx valid`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val vaultRepo = VaultRepository(context)
    vaultRepo.clearVault()
    vaultRepo.setPassword("MetaPass#2026")
    vaultRepo.setCountry(CountryOption.BD)

    for (cycle in 1..20) {
      val slot = (cycle - 1) % 4
      val slotStateJson =
        JSONObject()
          .apply {
            put("currentStep", "save_credentials")
            put("tempEmail", "cycle${cycle}_slot$slot@tempmail.plus")
            put("taskCount", cycle)
          }
          .toString()
      vaultRepo.storageSet(slot, slotStateJson)

      // Verify other slots do not get overwritten by slot-specific state
      val otherSlot = (slot + 1) % 4
      val ownRead = JSONObject(vaultRepo.storageGet(slot, "[\"tempEmail\",\"accountPassword\",\"selectedCountry\"]"))
      val otherRead = JSONObject(vaultRepo.storageGet(otherSlot, "[\"tempEmail\",\"accountPassword\"]"))
      assertEquals("cycle${cycle}_slot$slot@tempmail.plus", ownRead.getString("tempEmail"))
      assertEquals("MetaPass#2026", ownRead.getString("accountPassword"))
      assertEquals("BD", ownRead.getString("selectedCountry"))
      assertFalse(otherRead.optString("tempEmail") == "cycle${cycle}_slot$slot@tempmail.plus")

      // Save account into shared savedAccounts just like background.js saveCredentials()
      val existingRaw = JSONObject(vaultRepo.storageGet(slot, "[\"savedAccounts\"]"))
      val existingArr = existingRaw.optJSONArray("savedAccounts") ?: JSONArray()
      existingArr.put(
        JSONObject().apply {
          put("phone", "+1555000${cycle.toString().padStart(4, '0')}")
          put("password", "MetaPass#2026")
          put("twoFaKey", "JBSWY3DPEHPK3PXP${(cycle + 64).toChar()}AAA")
          put("initialGmail", "user$cycle@gmail.com")
          put("email", "cycle${cycle}_slot$slot@tempmail.plus")
          put("username", "metauser$cycle")
          put("country", "BD")
          put("createdAt", "2026-12-07T13:00:${cycle.toString().padStart(2, '0')}Z")
        }
      )
      vaultRepo.storageSet(slot, JSONObject().put("savedAccounts", existingArr).toString())

      // Simulate clearing per-tab session keys after save without touching Vault
      vaultRepo.storageRemove(slot, "[\"tempEmail\",\"currentStep\"]")
      assertEquals(cycle, vaultRepo.accounts.value.size)
    }

    // Generate & inspect XLSX output for all 20 accounts
    val xlsxBytes = VaultXlsxGenerator.buildAccountsXlsxBytes(vaultRepo.accounts.value)
    val entryNames = mutableListOf<String>()
    var sheetXml = ""
    ZipInputStream(ByteArrayInputStream(xlsxBytes)).use { zis ->
      var entry = zis.nextEntry
      while (entry != null) {
        entryNames.add(entry.name)
        if (entry.name == "xl/worksheets/sheet1.xml") {
          sheetXml = zis.readBytes().toString(Charsets.UTF_8)
        }
        zis.closeEntry()
        entry = zis.nextEntry
      }
    }
    assertTrue(entryNames.contains("[Content_Types].xml"))
    assertTrue(entryNames.contains("xl/workbook.xml"))
    assertTrue(entryNames.contains("xl/worksheets/sheet1.xml"))
    assertTrue(sheetXml.contains("+15550000001"))
    assertTrue(sheetXml.contains("+15550000020"))
    assertTrue(vaultRepo.getShareableXlsxUri().isSuccess)
  }

  @Test
  fun `totp generator produces valid 6 digit codes`() {
    val rfc6238Code = TotpCodeGenerator.generateCode("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", timestampMs = 59_000L)
    assertEquals("287082", rfc6238Code)
    val customCode = TotpCodeGenerator.generateCode("JBSWY3DPEHPK3PXP", timestampMs = 59_000L)
    assertEquals(6, customCode.length)
    assertTrue(customCode.all { it.isDigit() })
    assertEquals("------", TotpCodeGenerator.generateCode("BAD"))
  }

  @Test
  fun `extension manager installs crx3 and zip preserves storage_local serves virtual assets and builds document start script`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val manager = ExtensionManager(context)
    val revBefore = manager.revision.value

    val largeScript = "// big script\n" + "var x = 1;\n".repeat(3000) // > 24 KB
    val manifest =
      """
      {
        "manifest_version": 3,
        "name": "Captcha Solver Pro",
        "version": "2.1.0",
        "description": "Auto solves reCAPTCHA and hCaptcha",
        "icons": { "48": "icons/icon48.png", "128": "icons/icon128.png" },
        "action": { "default_popup": "popup.html" },
        "background": {
          "service_worker": "bg.js",
          "defaults": { "apiKey": "seed-key", "autoSolve": true }
        },
        "declarative_net_request": {
          "rule_resources": [
            { "id": "ruleset_1", "enabled": true, "path": "rules.json" }
          ]
        },
        "content_scripts": [
          {
            "matches": ["*://*.google.com/recaptcha/*", "<all_urls>"],
            "exclude_matches": ["*://excluded.example.com/*"],
            "js": ["solver.js", "large.js"],
            "css": ["style.css"],
            "run_at": "document_start",
            "all_frames": true
          }
        ]
      }
      """.trimIndent()

    val rulesJson =
      """
      [
        {
          "id": 1,
          "priority": 1,
          "action": {
            "type": "redirect",
            "redirect": {
              "transform": {
                "queryTransform": {
                  "addOrReplaceParams": [{ "key": "hl", "value": "en-US" }]
                }
              }
            }
          },
          "condition": {
            "regexFilter": "^https://[^\\.]*\\.(google\\.com|recaptcha\\.net)/recaptcha",
            "resourceTypes": ["sub_frame"]
          }
        }
      ]
      """.trimIndent()

    val wasmBytes = byteArrayOf(0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00)
    val zipBytes =
      buildTestZip(
        mapOf(
          "manifest.json" to manifest.toByteArray(),
          "rules.json" to rulesJson.toByteArray(),
          "icons/icon48.png" to byteArrayOf(1, 2, 3, 4),
          "icons/icon128.png" to byteArrayOf(5, 6, 7, 8),
          "popup.html" to "<html><body>Captcha Settings</body></html>".toByteArray(),
          "bg.js" to "console.log('bg');".toByteArray(),
          "solver.js" to "console.log('solving captcha');".toByteArray(),
          "large.js" to largeScript.toByteArray(),
          "style.css" to "body { color: red; }".toByteArray(),
          "model.wasm" to wasmBytes,
          "model.onnx" to byteArrayOf(9, 8, 7),
        )
      )

    // Wrap in CRX3 header ("Cr24" + version 3 + header_size 8 + 8 dummy header bytes)
    val header = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
    header.put("Cr24".toByteArray())
    header.putInt(3)
    header.putInt(8)
    header.putLong(0x0102030405060708L)
    val crx3Bytes = header.array() + zipBytes

    val installed = manager.installFromBytes(crx3Bytes).getOrThrow()
    assertTrue(manager.revision.value > revBefore)
    assertTrue(File(installed.directoryPath).absolutePath.contains("/extensions/${installed.id}"))
    assertEquals("Captcha Solver Pro", installed.name)
    assertEquals("2.1.0", installed.version)
    assertEquals("popup.html", installed.popupPath)
    assertEquals("icons/icon128.png", installed.iconPath)
    assertEquals(1, installed.dnrRedirectRules.size)

    // Initial storage seeded from background.defaults into storage_local.json
    val bridge0 = ExtensionJsBridge(0, manager)
    val bridge1 = ExtensionJsBridge(1, manager)
    val seeded = JSONObject(bridge0.storageGet(installed.id, "null"))
    assertEquals("seed-key", seeded.getString("apiKey"))
    assertTrue(seeded.getBoolean("autoSolve"))

    // Mutate storage, then reinstall -> storage_local.json must be preserved!
    bridge0.storageSet(installed.id, """{"apiKey":"user-edited-key","customNum":42}""")
    val reinstalled = manager.installFromBytes(crx3Bytes).getOrThrow()
    assertEquals(installed.id, reinstalled.id)
    val afterReinstall = JSONObject(bridge0.storageGet(reinstalled.id, "null"))
    assertEquals("user-edited-key", afterReinstall.getString("apiKey"))
    assertEquals(42, afterReinstall.getInt("customNum"))

    // KV_SET / KV_GET with tab_specific scoping
    bridge0.sendRuntimeMessage(
      installed.id,
      """{"type":"KV_SET","key":"token","value":"tab0_tok","tab_specific":true}""",
    )
    bridge1.sendRuntimeMessage(
      installed.id,
      """{"type":"KV_SET","key":"token","value":"tab1_tok","tab_specific":true}""",
    )
    val kv0 = JSONObject(bridge0.sendRuntimeMessage(installed.id, """{"type":"KV_GET","key":"token","tab_specific":true}"""))
    val kv1 = JSONObject(bridge1.sendRuntimeMessage(installed.id, """{"type":"KV_GET","key":"token","tab_specific":true}"""))
    assertEquals("tab0_tok", kv0.getString("value"))
    assertEquals("tab1_tok", kv1.getString("value"))

    // Nested label KV_SET / KV_GET (used by Captcha GoG GOG recaptcha-visibility.js & recaptcha.js)
    bridge0.sendRuntimeMessage(
      installed.id,
      """{"type":"KV_SET","label":{"key":"recaptcha_widget_visible","value":true,"tab_specific":true}}""",
    )
    val labelKv0 = JSONObject(bridge0.sendRuntimeMessage(installed.id, """{"type":"KV_GET","label":{"key":"recaptcha_widget_visible","tab_specific":true}}"""))
    val labelKv1 = JSONObject(bridge1.sendRuntimeMessage(installed.id, """{"type":"KV_GET","label":{"key":"recaptcha_widget_visible","tab_specific":true}}"""))
    assertEquals("success", labelKv0.getString("status"))
    assertTrue(labelKv0.getBoolean("value"))
    assertTrue(labelKv1.isNull("value"))

    // Chunked asset read + text asset read
    assertTrue(bridge0.readTextAsset(installed.id, "large.js").contains("var x = 1;"))
    val meta = JSONObject(bridge0.readAssetMeta(installed.id, "model.wasm"))
    assertTrue(meta.getBoolean("ok"))
    assertEquals(wasmBytes.size, meta.getInt("size"))
    assertEquals("application/wasm", meta.getString("mimeType"))
    val chunkB64 = bridge0.readAssetChunk(installed.id, "model.wasm", 0L, 1024)
    val decodedWasm = android.util.Base64.decode(chunkB64, android.util.Base64.NO_WRAP)
    assertArrayEquals(wasmBytes, decodedWasm)

    // Virtual asset server at https://ext-assets.local/<extId>/<path>
    val wasmReq =
      object : WebResourceRequest {
        override fun getUrl() = Uri.parse("https://ext-assets.local/${installed.id}/model.wasm?v=1")
        override fun isForMainFrame() = false
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
      }
    val wasmResp = manager.interceptRequest(wasmReq)
    assertNotNull(wasmResp)
    assertEquals("application/wasm", wasmResp!!.mimeType)
    assertEquals("*", wasmResp.responseHeaders["Access-Control-Allow-Origin"])
    assertEquals("cross-origin", wasmResp.responseHeaders["Cross-Origin-Resource-Policy"])

    val onnxReq =
      object : WebResourceRequest {
        override fun getUrl() = Uri.parse("https://ext-assets.local/${installed.id}/model.onnx")
        override fun isForMainFrame() = false
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
      }
    assertEquals("application/octet-stream", manager.interceptRequest(onnxReq)?.mimeType)

    // document_start script checks: DNR hooks, inline small script, lazy-load large script, CSS, storage callback shim
    val docStart = manager.buildDocumentStartScript()
    assertTrue(docStart.contains("HTMLIFrameElement.prototype"))
    assertTrue(docStart.contains("Element.prototype.setAttribute"))
    assertTrue(docStart.contains("solving captcha"))
    assertTrue(docStart.contains("readTextAsset"))
    assertTrue(docStart.contains("large.js"))
    assertTrue(docStart.contains("body { color: red; }"))
    assertTrue(docStart.contains("typeof keys === 'function'"))
    assertTrue(docStart.contains("registerFrame"))

    // Frame registry tracks top and child reCAPTCHA frames per tab and clears on navigation
    bridge0.registerFrame(0, "https://www.meta.ai/", -1)
    bridge0.registerFrame(4242, "https://www.google.com/recaptcha/api2/anchor?k=test", 0)
    val framesArr = JSONArray(bridge0.getTabFramesJson(1000))
    assertEquals(2, framesArr.length())
    assertEquals(4242, framesArr.getJSONObject(1).getInt("frameId"))
    manager.clearTabFrames(0)
    val clearedArr = JSONArray(bridge0.getTabFramesJson(1000))
    assertEquals(1, clearedArr.length())

    // Toggle disabled updates revision and disables content scripts
    val revToggle = manager.revision.value
    manager.toggleExtension(installed.id, false)
    assertTrue(manager.revision.value > revToggle)
    assertFalse(manager.extensions.value.first { it.id == installed.id }.enabled)
    assertFalse(manager.buildDocumentStartScript().contains("solving captcha"))

    // Zip Slip attempt must fail
    val badZip = buildTestZip(mapOf("../escape.js" to "alert(1)".toByteArray()))
    assertTrue(manager.installFromBytes(badZip).isFailure)

    // Remove extension
    manager.removeExtension(installed.id)
    assertTrue(manager.extensions.value.none { it.id == installed.id })
  }

  @Test
  fun `compose ui displays deep space 2x2 grid controls and extensions manager`() {
    composeRule.onNodeWithTag("app_brand_title").assertIsDisplayed()
    composeRule.onNodeWithTag("ready_status_badge").assertIsDisplayed()
    composeRule.onNodeWithTag("account_password_input").assertIsDisplayed()
    composeRule.onNodeWithTag("country_us").assertIsDisplayed()
    composeRule.onNodeWithTag("country_bd").assertIsDisplayed()
    composeRule.onNodeWithTag("country_ca").assertIsDisplayed()
    composeRule.onNodeWithTag("start_automation_button").assertIsDisplayed()

    for (i in 1..4) {
      composeRule.onNodeWithTag("tab_cell_t$i").assertIsDisplayed()
      composeRule.onNodeWithTag("tab_run_t$i").assertIsDisplayed()
      composeRule.onNodeWithTag("tab_wipe_t$i").assertIsDisplayed()
      composeRule.onNodeWithTag("tab_zoom_t$i").assertIsDisplayed()
    }

    composeRule.onNodeWithTag("account_password_input").performTextInput("StrongPass123")
    composeRule.onNodeWithTag("country_bd").performClick()

    // Navigate to Extensions manager tab and verify new Browser Extensions header & button
    composeRule.onNodeWithTag("nav_extensions").performClick()
    composeRule.onNodeWithText("Browser Extensions").assertIsDisplayed()
    composeRule.onNodeWithTag("extensions_active_badge").assertIsDisplayed()
    composeRule.onNodeWithTag("add_extension_button").assertIsDisplayed()
    composeRule.onNodeWithText("Add Extension (.zip / .crx)").assertIsDisplayed()

    // Navigate to Vault tab
    composeRule.onNodeWithTag("nav_vault").performClick()
    composeRule.onNodeWithTag("download_xlsx_button").assertIsDisplayed()

    // Return to 2x2 Browser Grid
    composeRule.onNodeWithTag("nav_browser").performClick()
    composeRule.onNodeWithTag("tab_cell_t1").assertIsDisplayed()
  }

  private fun buildTestZip(entries: Map<String, ByteArray>): ByteArray {
    val baos = ByteArrayOutputStream()
    ZipOutputStream(baos).use { zos ->
      for ((name, bytes) in entries) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(bytes)
        zos.closeEntry()
      }
    }
    return baos.toByteArray()
  }
}
