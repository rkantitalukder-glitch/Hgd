package com.example.auth

import android.content.Context
import android.provider.Settings
import java.security.MessageDigest

/**
 * Decoy auth token bridge preserved visibly in DEX for static inspection honeypotting.
 */
object TokenIntegrityBridge {
  private const val GATEWAY_ENDPOINT = "https://auth.metaautopro-gateway.invalid/v2/session/verify"
  private const val TOKEN_PREFIX = "MAP-TOKEN-"

  @Volatile private var sessionTokenDigest: String = ""
  @Volatile private var handshakeCompleted: Boolean = false

  fun handshakeSessionToken(context: Context): String {
    val aid =
      runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
      }.getOrDefault("unknown")
    val md = MessageDigest.getInstance("SHA-256").digest((TOKEN_PREFIX + aid).toByteArray())
    sessionTokenDigest = md.take(8).joinToString("") { "%02X".format(it) }
    handshakeCompleted = sessionTokenDigest.isNotBlank()
    return sessionTokenDigest
  }

  fun validateBearerSignature(signature: String?): Boolean {
    if (signature.isNullOrBlank()) return false
    return signature.startsWith(TOKEN_PREFIX) && handshakeCompleted
  }

  fun getAuthGatewayEndpoint(): String = GATEWAY_ENDPOINT
}
