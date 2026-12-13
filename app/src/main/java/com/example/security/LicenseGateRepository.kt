package com.example.security

import android.util.Base64
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

interface RemoteLicenseTransport {
  suspend fun fetchText(url: String, isGitHubApi: Boolean): RemoteFetchResult
}

data class RemoteFetchResult(
  val code: Int,
  val body: String?,
  val error: Throwable? = null,
  val serverTimeMs: Long? = null,
)

class OkHttpLicenseTransport : RemoteLicenseTransport {
  private val client: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .cache(null)
      .connectTimeout(12, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  override suspend fun fetchText(url: String, isGitHubApi: Boolean): RemoteFetchResult =
    withContext(Dispatchers.IO) {
      runCatching {
          val builder =
            Request.Builder()
              .url(url)
              .cacheControl(CacheControl.FORCE_NETWORK)
              .header("Cache-Control", "no-cache, no-store, max-age=0")
              .header("Pragma", "no-cache")
          if (isGitHubApi) {
            builder.header("Accept", "application/json")
          }
          client.newCall(builder.build()).execute().use { resp ->
            val raw = resp.body?.string()
            val serverDateMs = resp.headers.getDate("Date")?.time
            RemoteFetchResult(code = resp.code, body = raw, serverTimeMs = serverDateMs)
          }
        }
        .getOrElse { err ->
          RemoteFetchResult(code = -1, body = null, error = err)
        }
    }
}

class LicenseGateRepository(
  private val identityProvider: DeviceIdentityProvider,
  private val integrityChecker: IntegrityChecker,
  private val transport: RemoteLicenseTransport = OkHttpLicenseTransport(),
) {

  fun currentDeviceHwid(): String = identityProvider.getPermanentHwid()

  suspend fun verifyLiveAccess(): GateUiState {
    val hwid = identityProvider.getPermanentHwid()

    // 1. Force Update Check (takes precedence over license unlock)
    when (val updateOutcome = checkForceUpdateLive()) {
      is UpdateFetchOutcome.Required -> {
        return GateUiState.ForceUpdate(hwid = hwid, updateInfo = updateOutcome.info)
      }
      is UpdateFetchOutcome.NotRequired -> {
        // Proceed to integrity & license check
      }
      is UpdateFetchOutcome.Error -> {
        return GateUiState.Locked(
          hwid = hwid,
          reason = LockReason.OFFLINE_OR_ERROR,
          detailMessage = "Unable to verify service status online. Connect to the internet and retry.",
        )
      }
    }

    // 2. Runtime Integrity & Anti-Tamper Check (off main thread for socket/maps checks)
    val integrity = kotlinx.coroutines.withContext(Dispatchers.IO) { integrityChecker.verifyEnvironment() }
    if (!integrity.isClean) {
      return GateUiState.Locked(
        hwid = hwid,
        reason = LockReason.TAMPERED,
        detailMessage = integrity.failureReason ?: "Security verification failed on this device.",
      )
    }

    // 3. Live Fail-Closed HWID Check against Userkey.txt (no local approval flag ever saved)
    val keyPayload =
      fetchUserKeysLive()
        ?: return GateUiState.Locked(
          hwid = hwid,
          reason = LockReason.OFFLINE_OR_ERROR,
          detailMessage = "Unable to verify license online. Connect to the internet and retry.",
        )

    val effectiveNowMs = keyPayload.serverTimeMs ?: System.currentTimeMillis()
    return evaluateUserKeyMatch(keyPayload.content, hwid, effectiveNowMs)
  }

  private data class UserKeysPayload(
    val content: String,
    val serverTimeMs: Long?,
  )

  internal fun evaluateUserKeyMatch(
    keyText: String,
    hwid: String,
    effectiveNowMs: Long,
  ): GateUiState {
    var hasLifetime = false
    var bestExpiryMs: Long? = null
    var sawExpired = false

    for (rawLine in keyText.lineSequence()) {
      val cleanLine = rawLine.substringBefore('#').trim()
      if (cleanLine.isEmpty() || cleanLine.startsWith("//")) continue
      val parts = cleanLine.split('|')
      val candidateHwid = parts[0].trim()
      if (!candidateHwid.equals(hwid, ignoreCase = true)) continue

      val expirySpec = parts.getOrNull(1)?.trim().orEmpty()
      if (
        expirySpec.isEmpty() ||
          expirySpec.equals("LIFETIME", ignoreCase = true) ||
          expirySpec.equals("PERMANENT", ignoreCase = true) ||
          expirySpec.equals("PERM", ignoreCase = true) ||
          expirySpec.equals("NEVER", ignoreCase = true) ||
          expirySpec == "0"
      ) {
        hasLifetime = true
        break
      }

      val parsedExpiryMs = parseExpiryTimestampMs(expirySpec) ?: continue
      if (effectiveNowMs <= parsedExpiryMs) {
        if (bestExpiryMs == null || parsedExpiryMs > bestExpiryMs) {
          bestExpiryMs = parsedExpiryMs
        }
      } else {
        sawExpired = true
      }
    }

    return when {
      hasLifetime ->
        GateUiState.Unlocked(
          hwid = hwid,
          verifiedAtMs = effectiveNowMs,
          expiresAtMs = null,
        )
      bestExpiryMs != null ->
        GateUiState.Unlocked(
          hwid = hwid,
          verifiedAtMs = effectiveNowMs,
          expiresAtMs = bestExpiryMs,
        )
      sawExpired ->
        GateUiState.Locked(
          hwid = hwid,
          reason = LockReason.EXPIRED,
          detailMessage = "Your timed license has expired. Request a renewal to continue.",
        )
      else ->
        GateUiState.Locked(
          hwid = hwid,
          reason = LockReason.UNREGISTERED,
          detailMessage = "This device is not registered in the license list yet.",
        )
    }
  }

  private fun parseExpiryTimestampMs(raw: String): Long? {
    val numeric = raw.toLongOrNull()
    if (numeric != null && numeric > 0L) {
      return if (numeric < 100_000_000_000L) numeric * 1000L else numeric
    }

    val patterns =
      listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd",
      )
    val utc = TimeZone.getTimeZone("UTC")
    for (pattern in patterns) {
      val parsed =
        runCatching {
            SimpleDateFormat(pattern, Locale.US).apply {
              timeZone = utc
              isLenient = false
            }.parse(raw)?.time
          }
          .getOrNull()
      if (parsed != null) return parsed
    }
    return null
  }

  private sealed class UpdateFetchOutcome {
    data class Required(val info: ForceUpdateInfo) : UpdateFetchOutcome()
    data object NotRequired : UpdateFetchOutcome()
    data object Error : UpdateFetchOutcome()
  }

  private suspend fun checkForceUpdateLive(): UpdateFetchOutcome {
    val fallbackTelegram = RuntimeEndpointAssembler.buildTelegramFallbackUrl()
    val apiUrl = RuntimeEndpointAssembler.buildUpdateApiUrl()
    val apiRes = transport.fetchText(apiUrl, isGitHubApi = true)

    val rawJson: String? =
      when {
        apiRes.code == 200 && !apiRes.body.isNullOrBlank() -> decodeGitHubContentPayload(apiRes.body)
        apiRes.code == 404 -> {
          // Confirm on raw URL in case API cache lags, or treat 404 as absent update
          val rawUrl = RuntimeEndpointAssembler.buildUpdateRawUrl(System.currentTimeMillis())
          val rawRes = transport.fetchText(rawUrl, isGitHubApi = false)
          when {
            rawRes.code == 404 -> return UpdateFetchOutcome.NotRequired
            rawRes.code == 200 && !rawRes.body.isNullOrBlank() -> rawRes.body
            else -> return UpdateFetchOutcome.NotRequired
          }
        }
        else -> {
          val rawUrl = RuntimeEndpointAssembler.buildUpdateRawUrl(System.currentTimeMillis())
          val rawRes = transport.fetchText(rawUrl, isGitHubApi = false)
          when {
            rawRes.code == 404 -> return UpdateFetchOutcome.NotRequired
            rawRes.code == 200 && !rawRes.body.isNullOrBlank() -> rawRes.body
            else -> return UpdateFetchOutcome.Error
          }
        }
      }

    if (rawJson.isNullOrBlank()) return UpdateFetchOutcome.NotRequired
    val parsed = runCatching { JSONObject(rawJson) }.getOrNull() ?: return UpdateFetchOutcome.NotRequired
    val enabled = parsed.optBoolean("updateEnabled", false)
    if (!enabled) return UpdateFetchOutcome.NotRequired

    val telegramUrl =
      parsed.optString("telegramChannelUrl").trim().ifBlank { fallbackTelegram }
    val info =
      ForceUpdateInfo(
        updateEnabled = true,
        version = parsed.optString("version").trim().ifBlank { "Latest" },
        title = parsed.optString("title").trim().ifBlank { "Update Required" },
        message =
          parsed
            .optString("message")
            .trim()
            .ifBlank { "A mandatory update has been published. Join our Telegram channel for the latest release." },
        telegramChannelUrl = telegramUrl,
        forceJoinTelegram = parsed.optBoolean("forceJoinTelegram", true),
        updatedAt = parsed.optString("updatedAt").trim(),
      )
    return UpdateFetchOutcome.Required(info)
  }

  private suspend fun fetchUserKeysLive(): UserKeysPayload? {
    val apiUrl = RuntimeEndpointAssembler.buildKeyApiUrl()
    val apiRes = transport.fetchText(apiUrl, isGitHubApi = true)
    if (apiRes.code == 200 && !apiRes.body.isNullOrBlank()) {
      decodeGitHubContentPayload(apiRes.body)?.let { decoded ->
        return UserKeysPayload(decoded, apiRes.serverTimeMs)
      }
    }

    val rawUrl = RuntimeEndpointAssembler.buildKeyRawUrl(System.currentTimeMillis())
    val rawRes = transport.fetchText(rawUrl, isGitHubApi = false)
    if (rawRes.code == 200 && rawRes.body != null) {
      return UserKeysPayload(rawRes.body, rawRes.serverTimeMs)
    }
    return null
  }

  internal fun decodeGitHubContentPayload(apiJson: String): String? {
    val obj = runCatching { JSONObject(apiJson) }.getOrNull() ?: return null
    val contentB64 = obj.optString("content").replace("\n", "").replace("\r", "").trim()
    if (contentB64.isEmpty()) return null
    val encoding = obj.optString("encoding", "base64")
    if (!encoding.equals("base64", ignoreCase = true)) return contentB64
    return runCatching {
        String(Base64.decode(contentB64, Base64.DEFAULT), Charsets.UTF_8)
      }
      .getOrNull()
  }
}
