package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.engine.TabRuntimeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `app name and bundled extension assets are present and served by WebViewAssetLoader`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("Meta Auto Pro", context.getString(R.string.app_name))

    val dexScripts =
      listOf(
        "ext/background.js",
        "ext/helpers.js",
        "ext/mail.js",
        "ext/totp.js",
        "ext/xlsx.js",
        "ext/overlay.js",
        "ext/manifest.json",
        "ext/chrome_shim.js",
        "ext/worker.html",
      )
    val loader = TabRuntimeBridge.buildAssetLoader(context)
    for (assetPath in dexScripts) {
      // Confirm plain JS/HTML/JSON are NOT exposed inside assets/
      val openResult = runCatching { context.assets.open(assetPath).close() }
      assertTrue("Expected plain asset $assetPath to be removed from assets/", openResult.isFailure)

      val url = Uri.parse("https://appassets.androidplatform.net/$assetPath")
      // Locked state must refuse DEX script delivery (403)
      val lockedResp = TabRuntimeBridge.interceptRuntimeAsset(loader, url) { false }
      assertNotNull(lockedResp)
      assertEquals(403, lockedResp?.statusCode)

      // Unlocked state reassembles sharded DEX payload cleanly
      val response = TabRuntimeBridge.interceptRuntimeAsset(loader, url) { true }
      assertNotNull("Expected DEX runtime response for $url", response)
      assertEquals(200, response?.statusCode)
      assertNotNull("Expected non-null stream for $url", response?.data)
      response?.data?.use { stream ->
        assertTrue("Expected non-empty DEX runtime stream for $url", stream.readBytes().isNotEmpty())
      }
    }

    // Binary selfie image remains accessible via WebViewAssetLoader fallback
    val selfieUrl = Uri.parse("https://appassets.androidplatform.net/ext/assets/selfie.jpg")
    val selfieResp = TabRuntimeBridge.interceptRuntimeAsset(loader, selfieUrl) { true }
    assertNotNull("Expected selfie image response", selfieResp)
    selfieResp?.data?.use { stream ->
      assertTrue("Expected non-empty selfie.jpg stream", stream.readBytes().isNotEmpty())
    }
  }

  @Test
  fun `github gate enforces keystore hwid persistence anti clock rollback and hmac session seal`() =
    kotlinx.coroutines.runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()

      // 1. KeystoreSecretVault round-trip & clear
      val vault = com.example.security.KeystoreSecretVault(context)
      vault.saveGitHubPat("ghp_test_token_12345")
      assertEquals("ghp_test_token_12345", vault.getGitHubPat())
      vault.saveGitHubPat("")
      assertEquals(null, vault.getGitHubPat())

      // 2. Uninstall-proof HWID persists across prefs clear when stored in KeystoreSecretVault
      val idProvider = com.example.security.DeviceIdentityProvider(context)
      val initialHwid = idProvider.getPermanentHwid()
      context.getSharedPreferences("device_identity_cache", Context.MODE_PRIVATE).edit().clear().commit()
      val recoveredHwid = com.example.security.DeviceIdentityProvider(context).getPermanentHwid()
      assertEquals(initialHwid, recoveredHwid)

      // 3. Monotonic server timestamp prevents clock-rollback bypass on timed licenses
      idProvider.recordServerTimeMs(1_800_000_000_000L)
      assertTrue(idProvider.getMaxSeenServerTimeMs() >= 1_800_000_000_000L)

      val cleanIntegrity =
        object : com.example.security.IntegrityChecker {
          override fun verifyEnvironment() = com.example.security.IntegrityReport(true, null)
        }
      var currentServerTimeMs: Long? = 1_800_000_000_000L
      val expiryTimeMs = 1_800_000_600_000L
      var rawKeyBody = "$initialHwid|$expiryTimeMs\n"
      val transport =
        object : com.example.security.RemoteLicenseTransport {
          override suspend fun fetchText(
            url: String,
            isGitHubApi: Boolean,
          ): com.example.security.RemoteFetchResult {
            if (url.contains("Update.json")) {
              return com.example.security.RemoteFetchResult(404, null, serverTimeMs = currentServerTimeMs)
            }
            return com.example.security.RemoteFetchResult(200, rawKeyBody, serverTimeMs = currentServerTimeMs)
          }
        }

      val repo =
        com.example.security.LicenseGateRepository(
          identityProvider = idProvider,
          integrityChecker = cleanIntegrity,
          transport = transport,
        )

      // Active license at t=1_800_000_000_000 unlocks with valid SessionSeal
      val unlocked = repo.verifyLiveAccess()
      assertTrue(unlocked is com.example.security.GateUiState.Unlocked)
      val u = unlocked as com.example.security.GateUiState.Unlocked
      assertTrue(
        com.example.security.SessionSealVerifier.verifySeal(
          u.hwid,
          u.verifiedAtMs,
          u.expiresAtMs,
          u.sessionToken,
        )
      )
      assertFalse(
        com.example.security.SessionSealVerifier.verifySeal(
          u.hwid,
          u.verifiedAtMs,
          u.expiresAtMs,
          "forged_token",
        )
      )

      // Server clock advances past expiry -> maxSeenServerTime advances too
      currentServerTimeMs = expiryTimeMs + 10_000L
      val expired = repo.verifyLiveAccess() as com.example.security.GateUiState.Locked
      assertEquals(com.example.security.LockReason.EXPIRED, expired.reason)

      // Attempting to roll back device/server clock cannot re-unlock expired license
      currentServerTimeMs = expiryTimeMs - 300_000L
      val rolledBack = repo.verifyLiveAccess() as com.example.security.GateUiState.Locked
      assertEquals(com.example.security.LockReason.EXPIRED, rolledBack.reason)
    }
}
