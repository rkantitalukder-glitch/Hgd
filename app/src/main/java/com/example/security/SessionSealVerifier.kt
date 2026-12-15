package com.example.security

import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal object SessionSealVerifier {

  private val processNonce: ByteArray by lazy {
    ByteArray(24).also { SecureRandom().nextBytes(it) }
  }

  fun mintSeal(
    hwid: String,
    verifiedAtMs: Long,
    expiresAtMs: Long?,
  ): String {
    val keyBytes = deriveSessionMacKey()
    return try {
      computeHmacHex(keyBytes, canonicalPayload(hwid, verifiedAtMs, expiresAtMs))
    } finally {
      Arrays.fill(keyBytes, 0.toByte())
    }
  }

  fun verifySeal(
    hwid: String,
    verifiedAtMs: Long,
    expiresAtMs: Long?,
    sessionToken: String,
  ): Boolean {
    if (sessionToken.length != 64 || hwid.isBlank() || verifiedAtMs <= 0L) return false
    val keyBytes = deriveSessionMacKey()
    return try {
      val expected = computeHmacHex(keyBytes, canonicalPayload(hwid, verifiedAtMs, expiresAtMs))
      constantTimeEquals(expected, sessionToken)
    } finally {
      Arrays.fill(keyBytes, 0.toByte())
    }
  }

  private fun deriveSessionMacKey(): ByteArray {
    val staticSalt = RuntimeEndpointAssembler.assembleSessionSaltBytes()
    val nativeMix = NativeSecurityBridge.normalizeSeed("SealAnchor::2026").toByteArray(Charsets.UTF_8)
    return try {
      val combined = ByteArray(staticSalt.size + processNonce.size + nativeMix.size)
      System.arraycopy(staticSalt, 0, combined, 0, staticSalt.size)
      System.arraycopy(processNonce, 0, combined, staticSalt.size, processNonce.size)
      System.arraycopy(nativeMix, 0, combined, staticSalt.size + processNonce.size, nativeMix.size)
      combined
    } finally {
      Arrays.fill(staticSalt, 0.toByte())
      Arrays.fill(nativeMix, 0.toByte())
    }
  }

  private fun canonicalPayload(
    hwid: String,
    verifiedAtMs: Long,
    expiresAtMs: Long?,
  ): ByteArray {
    return "${hwid.trim().uppercase()}:$verifiedAtMs:${expiresAtMs ?: -1L}".toByteArray(Charsets.UTF_8)
  }

  private fun computeHmacHex(keyBytes: ByteArray, message: ByteArray): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
    val digest = mac.doFinal(message)
    return digest.joinToString("") { b -> "%02x".format(b) }
  }

  private fun constantTimeEquals(a: String, b: String): Boolean {
    if (a.length != b.length) return false
    var diff = 0
    for (i in a.indices) {
      diff = diff or (a[i].code xor b[i].code)
    }
    return diff == 0
  }
}
