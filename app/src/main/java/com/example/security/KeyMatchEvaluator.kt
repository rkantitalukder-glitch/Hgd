package com.example.security

import android.util.Base64
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

internal object KeyMatchEvaluator {

  private val REVOKED_TOKENS = setOf("BANNED", "REVOKED", "DISABLED", "BLOCKED", "SUSPENDED")
  private val LIFETIME_TOKENS = setOf("LIFETIME", "PERMANENT", "PERM", "NEVER", "0", "INF", "INFINITE", "UNLIMITED")
  private val ISO_TZ_PATTERNS =
    listOf(
      "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
      "yyyy-MM-dd'T'HH:mm:ssXXX",
      "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
      "yyyy-MM-dd'T'HH:mm:ss'Z'",
      "yyyy-MM-dd HH:mm:ss",
      "yyyy-MM-dd",
    )

  fun decodeGitHubContentPayload(apiJson: String): String? {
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

  fun evaluate(
    keyText: String,
    hwid: String,
    effectiveNowMs: Long,
  ): GateUiState {
    val cleanHwid = hwid.trim()
    val normHwid = normalizeAlphaNum(cleanHwid)

    var hasLifetime = false
    var bestExpiryMs: Long? = null
    var sawExpired = false

    val sanitizedText = keyText.replace("\uFEFF", "")
    val trimmedAll = sanitizedText.trim()

    fun accumulateOutcome(outcome: EntryMatch) {
      when (outcome) {
        is EntryMatch.Lifetime -> hasLifetime = true
        is EntryMatch.TimedValid -> {
          if (bestExpiryMs == null || outcome.expiresAtMs > bestExpiryMs!!) {
            bestExpiryMs = outcome.expiresAtMs
          }
        }
        is EntryMatch.ExpiredOrRevoked -> sawExpired = true
        is EntryMatch.NoMatch -> Unit
      }
    }

    if (trimmedAll.startsWith("[")) {
      runCatching { JSONArray(trimmedAll) }.getOrNull()?.let { arr ->
        for (i in 0 until arr.length()) {
          val elem = arr.opt(i) ?: continue
          if (elem is JSONObject) {
            accumulateOutcome(evaluateJsonObject(elem, cleanHwid, normHwid, effectiveNowMs))
            if (hasLifetime) break
          } else if (elem is String) {
            accumulateOutcome(evaluateLine(elem, cleanHwid, normHwid, effectiveNowMs))
            if (hasLifetime) break
          }
        }
        return buildState(
          hwid = cleanHwid,
          effectiveNowMs = effectiveNowMs,
          hasLifetime = hasLifetime,
          bestExpiryMs = bestExpiryMs,
          sawExpired = sawExpired,
        )
      }
    }

    for (rawLine in sanitizedText.lineSequence()) {
      val cleanLine = rawLine.substringBefore('#').substringBefore("//").trim()
      if (cleanLine.isEmpty()) continue

      val outcome =
        if (cleanLine.startsWith("{") && cleanLine.endsWith("}")) {
          val obj = runCatching { JSONObject(cleanLine) }.getOrNull()
          if (obj != null) {
            evaluateJsonObject(obj, cleanHwid, normHwid, effectiveNowMs)
          } else {
            evaluateLine(cleanLine, cleanHwid, normHwid, effectiveNowMs)
          }
        } else {
          evaluateLine(cleanLine, cleanHwid, normHwid, effectiveNowMs)
        }

      accumulateOutcome(outcome)
      if (hasLifetime) break
    }

    return buildState(
      hwid = cleanHwid,
      effectiveNowMs = effectiveNowMs,
      hasLifetime = hasLifetime,
      bestExpiryMs = bestExpiryMs,
      sawExpired = sawExpired,
    )
  }

  private fun buildState(
    hwid: String,
    effectiveNowMs: Long,
    hasLifetime: Boolean,
    bestExpiryMs: Long?,
    sawExpired: Boolean,
  ): GateUiState {
    return when {
      hasLifetime ->
        GateUiState.Unlocked(
          hwid = hwid,
          verifiedAtMs = effectiveNowMs,
          expiresAtMs = null,
          sessionToken = SessionSealVerifier.mintSeal(hwid, effectiveNowMs, null),
        )
      bestExpiryMs != null ->
        GateUiState.Unlocked(
          hwid = hwid,
          verifiedAtMs = effectiveNowMs,
          expiresAtMs = bestExpiryMs,
          sessionToken = SessionSealVerifier.mintSeal(hwid, effectiveNowMs, bestExpiryMs),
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

  private sealed class EntryMatch {
    data object NoMatch : EntryMatch()
    data object Lifetime : EntryMatch()
    data class TimedValid(val expiresAtMs: Long) : EntryMatch()
    data object ExpiredOrRevoked : EntryMatch()
  }

  private fun evaluateJsonObject(
    obj: JSONObject,
    cleanHwid: String,
    normHwid: String,
    effectiveNowMs: Long,
  ): EntryMatch {
    val rawId = obj.optString("id").trim()
    val hwidField =
      obj.optString("hwid")
        .ifBlank { obj.optString("deviceId") }
        .ifBlank { obj.optString("device") }
        .ifBlank { obj.optString("boundHwid") }
        .ifBlank { obj.optString("boundDevice") }
        .ifBlank { obj.optString("key") }
        .ifBlank { obj.optString("licenseKey") }
        .ifBlank { rawId }
        .trim()

    if (!matchesCredential(hwidField, cleanHwid, normHwid)) {
      return EntryMatch.NoMatch
    }

    if (obj.optBoolean("banned", false) || obj.optBoolean("revoked", false)) {
      return EntryMatch.ExpiredOrRevoked
    }
    val statusStr = obj.optString("status").trim().uppercase(Locale.US)
    if (statusStr in REVOKED_TOKENS) {
      return EntryMatch.ExpiredOrRevoked
    }

    val expAny =
      when {
        obj.has("expiresAt") && !obj.isNull("expiresAt") -> obj.opt("expiresAt")?.toString()
        obj.has("expiry") && !obj.isNull("expiry") -> obj.opt("expiry")?.toString()
        obj.has("expiresAtMs") && !obj.isNull("expiresAtMs") -> obj.opt("expiresAtMs")?.toString()
        obj.has("expires") && !obj.isNull("expires") -> obj.opt("expires")?.toString()
        else -> null
      }?.trim()

    if (expAny.isNullOrBlank() || expAny.uppercase(Locale.US) in LIFETIME_TOKENS) {
      return EntryMatch.Lifetime
    }
    val parsedMs = parseExpiryTimestampMs(expAny) ?: return EntryMatch.Lifetime
    return if (effectiveNowMs <= parsedMs) {
      EntryMatch.TimedValid(parsedMs)
    } else {
      EntryMatch.ExpiredOrRevoked
    }
  }

  private fun evaluateLine(
    line: String,
    cleanHwid: String,
    normHwid: String,
    effectiveNowMs: Long,
  ): EntryMatch {
    val tokens = splitTokens(line)
    if (tokens.isEmpty()) return EntryMatch.NoMatch

    val idCandidates = mutableListOf<String>()
    var revoked = false
    var explicitLifetime = false
    var bestValidMs: Long? = null
    var sawExpired = false

    for (rawToken in tokens) {
      val trimmed = rawToken.trim().trim('"', '\'')
      if (trimmed.isEmpty()) continue

      val eqIdx = trimmed.indexOf('=')
      if (eqIdx > 0) {
        val prefix = trimmed.substring(0, eqIdx).trim().lowercase(Locale.US)
        val value = trimmed.substring(eqIdx + 1).trim().trim('"', '\'')
        when (prefix) {
          "hwid", "device", "deviceid", "bound", "boundhwid", "bounddevice", "key", "id" -> {
            if (value.isNotEmpty()) idCandidates.add(value)
            continue
          }
          "exp", "expires", "expiry", "expiresat" -> {
            val upper = value.uppercase(Locale.US)
            when {
              upper in REVOKED_TOKENS -> revoked = true
              upper in LIFETIME_TOKENS -> explicitLifetime = true
              else -> {
                val parsedMs = parseExpiryTimestampMs(value)
                if (parsedMs != null) {
                  if (effectiveNowMs <= parsedMs) {
                    if (bestValidMs == null || parsedMs > bestValidMs) bestValidMs = parsedMs
                  } else {
                    sawExpired = true
                  }
                }
              }
            }
            continue
          }
        }
      }

      val cleanTok = stripKeyPrefix(trimmed)
      if (cleanTok.isEmpty()) continue
      val upper = cleanTok.uppercase(Locale.US)

      if (upper in REVOKED_TOKENS) {
        revoked = true
        continue
      }
      if (upper in LIFETIME_TOKENS) {
        explicitLifetime = true
        continue
      }

      val parsedMs = parseExpiryTimestampMs(cleanTok)
      if (parsedMs != null) {
        if (effectiveNowMs <= parsedMs) {
          if (bestValidMs == null || parsedMs > bestValidMs) bestValidMs = parsedMs
        } else {
          sawExpired = true
        }
        continue
      }

      idCandidates.add(cleanTok)
    }

    if (!idCandidates.any { matchesCredential(it, cleanHwid, normHwid) }) {
      return EntryMatch.NoMatch
    }

    return when {
      revoked -> EntryMatch.ExpiredOrRevoked
      explicitLifetime -> EntryMatch.Lifetime
      bestValidMs != null -> EntryMatch.TimedValid(bestValidMs)
      sawExpired -> EntryMatch.ExpiredOrRevoked
      else -> EntryMatch.Lifetime
    }
  }

  private fun splitTokens(line: String): List<String> {
    if (line.contains('|') || line.contains(',') || line.contains(';') || line.contains('\t')) {
      return line.split('|', ',', ';', '\t').map { it.trim() }.filter { it.isNotEmpty() }
    }
    val colonIdx = line.indexOf(':')
    if (colonIdx > 0) {
      val left = line.substring(0, colonIdx).trim()
      if (normalizeAlphaNum(stripKeyPrefix(left)).length >= 12) {
        return listOf(left, line.substring(colonIdx + 1).trim()).filter { it.isNotEmpty() }
      }
    }
    return line.split(Regex("\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
  }

  private fun stripKeyPrefix(token: String): String {
    val t = token.trim().trim('"', '\'')
    val eqIdx = t.indexOf('=')
    if (eqIdx > 0) {
      val key = t.substring(0, eqIdx).trim().lowercase(Locale.US)
      if (
        key in
          setOf(
            "hwid",
            "key",
            "license",
            "licensekey",
            "code",
            "id",
            "device",
            "deviceid",
            "bound",
            "boundhwid",
            "bounddevice",
            "exp",
            "expires",
            "expiry",
            "expiresat",
          )
      ) {
        return t.substring(eqIdx + 1).trim().trim('"', '\'')
      }
    }
    return t
  }

  private fun matchesCredential(candidate: String, cleanTarget: String, normTarget: String): Boolean {
    if (candidate.isBlank()) return false
    if (candidate.equals(cleanTarget, ignoreCase = true)) return true
    val normCand = normalizeAlphaNum(candidate)
    return normTarget.length >= 6 && normCand == normTarget
  }

  private fun normalizeAlphaNum(value: String): String {
    val sb = StringBuilder(value.length)
    for (ch in value) {
      if (ch.isLetterOrDigit()) sb.append(ch.uppercaseChar())
    }
    return sb.toString()
  }

  internal fun parseExpiryTimestampMs(raw: String): Long? {
    val trimmed = raw.trim().trim('"', '\'')
    if (trimmed.isEmpty()) return null

    val numeric = trimmed.toLongOrNull()
    if (numeric != null) {
      if (numeric >= 100_000_000_000L) return numeric
      if (numeric >= 1_000_000_000L) return numeric * 1000L
      return null
    }

    val utc = TimeZone.getTimeZone("UTC")
    for (pattern in ISO_TZ_PATTERNS) {
      val parsed =
        runCatching {
            SimpleDateFormat(pattern, Locale.US).apply {
              timeZone = utc
              isLenient = false
            }.parse(trimmed)?.time
          }
          .getOrNull()
      if (parsed != null) return parsed
    }
    return null
  }
}
