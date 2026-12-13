package com.example.security

import org.json.JSONObject

internal sealed class UpdateFetchOutcome {
  data class Required(val info: ForceUpdateInfo) : UpdateFetchOutcome()
  data object NotRequired : UpdateFetchOutcome()
  data object Error : UpdateFetchOutcome()
}

internal class UpdatePolicyVerifier(
  private val transport: RemoteLicenseTransport,
) {

  suspend fun checkLive(): UpdateFetchOutcome {
    val now = System.currentTimeMillis()
    val fallbackTelegram = RuntimeEndpointAssembler.buildTelegramFallbackUrl()
    val apiUrl = RuntimeEndpointAssembler.buildUpdateApiUrl(now)
    val apiRes = transport.fetchText(apiUrl, isGitHubApi = true)

    val rawJson: String? =
      when {
        apiRes.code == 200 && !apiRes.body.isNullOrBlank() ->
          KeyMatchEvaluator.decodeGitHubContentPayload(apiRes.body) ?: apiRes.body
        apiRes.code == 404 -> {
          val rawUrl = RuntimeEndpointAssembler.buildUpdateRawUrl(now)
          val rawRes = transport.fetchText(rawUrl, isGitHubApi = false)
          when {
            rawRes.code == 404 -> return UpdateFetchOutcome.NotRequired
            rawRes.code == 200 && !rawRes.body.isNullOrBlank() -> rawRes.body
            else -> return UpdateFetchOutcome.NotRequired
          }
        }
        else -> {
          val rawUrl = RuntimeEndpointAssembler.buildUpdateRawUrl(now)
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
    if (!parsed.optBoolean("updateEnabled", false)) return UpdateFetchOutcome.NotRequired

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
}
