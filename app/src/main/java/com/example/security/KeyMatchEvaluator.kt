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
    val cleanTarget = hwid.trim()
    val normTarget = normalizeAlphaNum(cleanTarget)
    var hasLifetime = false
    var bestExpiryMs: Long? = null
    var sawExpired = false

    val sanitizedText = keyText.replace("\uFEFF", "")
    val trimmedAll = sanitizedText.trim()

    if (trimmedAll.startsWith("[")) {
      runCatching { JSONArray(trimmedAll) }.getOrNull()?.let { arr ->
        for (i in 0 until arr.length()) {
          val elem = arr.opt(i) ?: continue
          if (elem is JSONObject) {
            val outcome = evaluateJsonObject(elem, cleanTarget, normTarget, effectiveNowMs)
            when (outcome) {
              is EntryMatch.Lifetime -> hasLifetime = true
              is EntryMatch.TimedValid -> {
                if (bestExpiryMs == null || outcome.expiresAtMs > bestExpiryMs) {
                  bestExpiryMs = outcome.expiresAtMs
                }
              }
              is EntryMatch.ExpiredOrRevoked -> sawExpired = true
              is EntryMatch.NoMatch -> Unit
            }
            if (hasLifetime) break
          } else if (elem is String) {
            val outcome = evaluateLine(elem, cleanTarget, normTarget, effectiveNowMs)
            when (outcome) {
              is EntryMatch.Lifetime -> hasLifetime = true
              is EntryMatch.TimedValid -> {
                if (bestExpiryMs == null || outcome.expiresAtMs > bestExpiryMs) {
                  bestExpiryMs = outcome.expiresAtMs
                }
              }
              is EntryMatch.ExpiredOrRevoked -> sawExpired = true
              is EntryMatch.NoMatch -> Unit
            }
            if (hasLifetime) break
          }
        }
        return buildState(cleanTarget, effectiveNowMs, hasLifetime, bestExpiryMs, sawExpired)
      }
    }

    for (rawLine in sanitizedText.lineSequence()) {
      val cleanLine = rawLine.substringBefore('#').substringBefore("//").trim()
      if (cleanLine.isEmpty()) continue

      val outcome =
        if (cleanLine.startsWith("{") && cleanLine.endsWith("}")) {
          val obj = runCatching { JSONObject(cleanLine) }.getOrNull()
          if (obj != null) {
            evaluateJsonObject(obj, cleanTarget, normTarget, effectiveNowMs)
          } else {
            evaluateLine(cleanLine, cleanTarget, normTarget, effectiveNowMs)
          }
        } else {
          evaluateLine(cleanLine, cleanTarget, normTarget, effectiveNowMs)
        }

      when (outcome) {
        is EntryMatch.Lifetime -> {
          hasLifetime = true
          break
        }
        is EntryMatch.TimedValid -> {
          if (bestExpiryMs == null || outcome.expiresAtMs > bestExpiryMs) {
            bestExpiryMs = outcome.expiresAtMs
          }
        }
        is EntryMatch.ExpiredOrRevoked -> sawExpired = true
        is EntryMatch.NoMatch -> Unit
      }
    }

    return buildState(cleanTarget, effectiveNowMs, hasLifetime, bestExpiryMs, sawExpired)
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
    cleanTarget: String,
    normTarget: String,
    effectiveNowMs: Long,
  ): EntryMatch {
    val rawCandidate =
      obj.optString("hwid")
        .ifBlank { obj.optString("deviceId") }
        .ifBlank { obj.optString("key") }
        .ifBlank { obj.optString("id") }
        .trim()
    if (!matchesHwid(rawCandidate, cleanTarget, normTarget)) return EntryMatch.NoMatch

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
    cleanTarget: String,
    normTarget: String,
    effectiveNowMs: Long,
  ): EntryMatch {
    val tokens = splitTokens(line)
    if (tokens.isEmpty()) return EntryMatch.NoMatch

    val candidateToken = stripKeyPrefix(tokens[0])
    if (!matchesHwid(candidateToken, cleanTarget, normTarget)) return EntryMatch.NoMatch

    val tailTokens = tokens.drop(1)
    if (tailTokens.isEmpty()) return EntryMatch.Lifetime

    var explicitLifetime = false
    var bestValidMs: Long? = null
    var sawExpired = false

    for (rawTail in tailTokens) {
      val cleanTail = stripKeyPrefix(rawTail).trim().trim('"', '\'')
      if (cleanTail.isEmpty()) continue
      val upper = cleanTail.uppercase(Locale.US)
      if (upper in REVOKED_TOKENS) {
        return EntryMatch.ExpiredOrRevoked
      }
      if (upper in LIFETIME_TOKENS) {
        explicitLifetime = true
        continue
      }
      val parsedMs = parseExpiryTimestampMs(cleanTail)
      if (parsedMs != null) {
        if (effectiveNowMs <= parsedMs) {
          if (bestValidMs == null || parsedMs > bestValidMs) {
            bestValidMs = parsedMs
          }
        } else {
          sawExpired = true
        }
      }
    }

    return when {
      explicitLifetime -> EntryMatch.Lifetime
      bestValidMs != null -> EntryMatch.TimedValid(bestValidMs)
      sawExpired -> EntryMatch.ExpiredOrRevoked
      // Registered line with user label/note only (e.g. "HWID|rh") counts as active unless banned/expired
      else -> EntryMatch.Lifetime
    }
  }

  private fun splitTokens(line: String): List<String> {
    if (line.contains('|') || line.contains(',') || line.contains(';') || line.contains('\t')) {
      return line.split('|', ',', ';', '\t').map { it.trim() }.filter { it.isNotEmpty() }
    }
    // Check colon only when first segment looks like a HWID or key prefix (avoid breaking HH:mm:ss alone)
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
      if (key in setOf("hwid", "key", "id", "device", "deviceid", "exp", "expires", "expiry", "expiresat")) {
        return t.substring(eqIdx + 1).trim().trim('"', '\'')
      }
    }
    return t
  }

  private fun matchesHwid(candidate: String, cleanTarget: String, normTarget: String): Boolean {
    if (candidate.isBlank()) return false
    if (candidate.equals(cleanTarget, ignoreCase = true)) return true
    val normCand = normalizeAlphaNum(candidate)
    return normTarget.length >= 12 && normCand == normTarget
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
