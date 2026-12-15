package com.example.security

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class LicenseGateRepository(
  private val identityProvider: DeviceIdentityProvider,
  private val integrityChecker: IntegrityChecker,
  private val transport: RemoteLicenseTransport = OkHttpLicenseTransport(),
  @Suppress("unused") private val secretVault: KeystoreSecretVault? = null,
) {

  private val updateVerifier = UpdatePolicyVerifier(transport)

  fun currentDeviceHwid(): String = identityProvider.getPermanentHwid()

  suspend fun verifyLiveAccess(forceFresh: Boolean = true): GateUiState {
    val hwid = identityProvider.getPermanentHwid()

    // 1. Force Update Check (takes precedence over license unlock)
    when (val updateOutcome = updateVerifier.checkLive(forceFresh = forceFresh)) {
      is UpdateFetchOutcome.Required -> {
        return GateUiState.ForceUpdate(hwid = hwid, updateInfo = updateOutcome.info)
      }
      is UpdateFetchOutcome.NotRequired -> Unit
      is UpdateFetchOutcome.Error -> {
        return GateUiState.Locked(
          hwid = hwid,
          reason = LockReason.OFFLINE_OR_ERROR,
          detailMessage = "Unable to verify service status online. Connect to the internet and retry.",
        )
      }
    }

    // 2. Runtime Integrity & Anti-Tamper Check (off main thread for proc/socket checks)
    val integrity = withContext(Dispatchers.IO) { integrityChecker.verifyEnvironment() }
    if (!integrity.isClean) {
      return GateUiState.Locked(
        hwid = hwid,
        reason = LockReason.TAMPERED,
        detailMessage = integrity.failureReason ?: "Security verification failed on this device.",
      )
    }

    // 3. Live Dual-Source Fail-Closed Check (API + cache-busted Raw CDN)
    val nowMs = System.currentTimeMillis()
    val apiCandidate = fetchApiCandidate(nowMs, hwid)
    if (apiCandidate is GateUiState.Unlocked) {
      return apiCandidate
    }

    val rawCandidate = fetchRawCandidate(nowMs, hwid)
    if (rawCandidate is GateUiState.Unlocked) {
      return rawCandidate
    }

    return selectBestLockState(hwid, apiCandidate, rawCandidate)
  }

  private fun resolveEffectiveNowMs(serverTimeMs: Long?, fallbackNowMs: Long): Long {
    val prevMax = identityProvider.getMaxSeenServerTimeMs()
    return if (serverTimeMs != null && serverTimeMs > 0L) {
      identityProvider.recordServerTimeMs(serverTimeMs)
      maxOf(serverTimeMs, prevMax)
    } else {
      maxOf(fallbackNowMs, prevMax)
    }
  }

  private suspend fun fetchApiCandidate(nowMs: Long, hwid: String): GateUiState? {
    val apiUrl = RuntimeEndpointAssembler.buildKeyApiUrl(nowMs)
    val res = transport.fetchText(apiUrl, isGitHubApi = true)
    if (res.code != 200 || res.body.isNullOrBlank()) return null
    val content = KeyMatchEvaluator.decodeGitHubContentPayload(res.body) ?: res.body
    val effectiveNow = resolveEffectiveNowMs(res.serverTimeMs, nowMs)
    return KeyMatchEvaluator.evaluate(content, hwid, effectiveNow)
  }

  private suspend fun fetchRawCandidate(nowMs: Long, hwid: String): GateUiState? {
    val rawUrl = RuntimeEndpointAssembler.buildKeyRawUrl(nowMs)
    val res = transport.fetchText(rawUrl, isGitHubApi = false)
    if (res.code != 200 || res.body == null) return null
    val effectiveNow = resolveEffectiveNowMs(res.serverTimeMs, nowMs)
    return KeyMatchEvaluator.evaluate(res.body, hwid, effectiveNow)
  }

  private fun selectBestLockState(
    hwid: String,
    apiCandidate: GateUiState?,
    rawCandidate: GateUiState?,
  ): GateUiState {
    val states = listOfNotNull(rawCandidate as? GateUiState.Locked, apiCandidate as? GateUiState.Locked)
    if (states.isEmpty()) {
      return GateUiState.Locked(
        hwid = hwid,
        reason = LockReason.OFFLINE_OR_ERROR,
        detailMessage = "Unable to verify license online. Connect to the internet and retry.",
      )
    }
    return states.firstOrNull { it.reason == LockReason.EXPIRED }
      ?: states.firstOrNull { it.reason == LockReason.DEVICE_MISMATCH }
      ?: states.first()
  }
}
