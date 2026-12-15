package com.example.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore (AES-256-GCM) vault for sensitive device anchors and monotonic time.
 */
class KeystoreSecretVault(context: Context) {

  companion object {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "meta_auto_pro_vault_key_v1"
    private const val PREFS_NAME = "meta_keystore_vault_prefs"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val IV_LENGTH_BYTES = 12

    private const val KEY_PERSISTED_HWID = "ks_device_hwid_v1"
    private const val KEY_MAX_SERVER_TIME = "ks_max_srv_time_v1"
    private const val KEY_GITHUB_PAT = "ks_github_pat_v1"
  }

  private val appContext = context.applicationContext
  private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  fun saveSecret(key: String, plainValue: String) {
    val clean = plainValue.trim()
    if (clean.isEmpty()) {
      prefs.edit().remove(key).apply()
      return
    }
    val encoded =
      encryptWithKeystore(clean) ?: obfuscateFallback(clean)
    prefs.edit().putString(key, encoded).apply()
  }

  fun readSecret(key: String): String? {
    val raw = prefs.getString(key, null)?.trim().orEmpty()
    if (raw.isEmpty()) return null
    return if (raw.startsWith("ks1:")) {
      decryptWithKeystore(raw)
    } else if (raw.startsWith("fb1:")) {
      deobfuscateFallback(raw)
    } else {
      null
    }
  }

  fun removeSecret(key: String) {
    prefs.edit().remove(key).apply()
  }

  fun getPersistedHwid(): String? = readSecret(KEY_PERSISTED_HWID)

  fun savePersistedHwid(hwid: String) = saveSecret(KEY_PERSISTED_HWID, hwid)

  fun getMaxSeenServerTimeMs(): Long =
    readSecret(KEY_MAX_SERVER_TIME)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

  fun updateMaxSeenServerTimeMs(serverTimeMs: Long) {
    if (serverTimeMs <= 0L) return
    val prev = getMaxSeenServerTimeMs()
    if (serverTimeMs > prev) {
      saveSecret(KEY_MAX_SERVER_TIME, serverTimeMs.toString())
    }
  }

  fun getGitHubPat(): String? = readSecret(KEY_GITHUB_PAT)

  fun saveGitHubPat(pat: String) = saveSecret(KEY_GITHUB_PAT, pat)

  private fun getOrCreateKeystoreSecretKey(): SecretKey {
    val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = (ks.getKey(KEY_ALIAS, null) as? SecretKey)
    if (existing != null) return existing
    val keyGenerator =
      KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
    val spec =
      KeyGenParameterSpec.Builder(
          KEY_ALIAS,
          KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .setRandomizedEncryptionRequired(true)
        .build()
    keyGenerator.init(spec)
    return keyGenerator.generateKey()
  }

  private fun encryptWithKeystore(plainText: String): String? =
    runCatching {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKeystoreSecretKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
        "ks1:" + Base64.encodeToString(combined, Base64.NO_WRAP)
      }
      .getOrNull()

  private fun decryptWithKeystore(encoded: String): String? =
    runCatching {
        val raw = Base64.decode(encoded.removePrefix("ks1:"), Base64.NO_WRAP)
        if (raw.size <= IV_LENGTH_BYTES) return@runCatching null
        val iv = raw.copyOfRange(0, IV_LENGTH_BYTES)
        val payload = raw.copyOfRange(IV_LENGTH_BYTES, raw.size)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKeystoreSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        String(cipher.doFinal(payload), Charsets.UTF_8)
      }
      .getOrNull()

  private fun obfuscateFallback(plainText: String): String {
    val mask = fallbackMaskKey()
    val data = plainText.toByteArray(Charsets.UTF_8)
    val out = ByteArray(data.size) { i -> (data[i].toInt() xor mask[i % mask.size].toInt()).toByte() }
    return "fb1:" + Base64.encodeToString(out, Base64.NO_WRAP)
  }

  private fun deobfuscateFallback(encoded: String): String? =
    runCatching {
        val mask = fallbackMaskKey()
        val raw = Base64.decode(encoded.removePrefix("fb1:"), Base64.NO_WRAP)
        val out = ByteArray(raw.size) { i -> (raw[i].toInt() xor mask[i % mask.size].toInt()).toByte() }
        String(out, Charsets.UTF_8)
      }
      .getOrNull()

  private fun fallbackMaskKey(): ByteArray {
    val material = "${appContext.packageName}::${KEY_ALIAS}::VaultFallback"
    return MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
  }
}
