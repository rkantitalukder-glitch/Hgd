package com.example.security

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import java.security.MessageDigest
import java.util.Locale

class DeviceIdentityProvider(private val context: Context) {
  companion object {
    private const val IDENTITY_PREFS = "device_identity_cache"
    private const val KEY_DEVICE_HWID = "cached_hwid_v1"
  }

  private val appContext = context.applicationContext
  private val secretVault by lazy { KeystoreSecretVault(appContext) }

  @Volatile private var inMemoryHwid: String? = null

  @SuppressLint("HardwareIds")
  fun getPermanentHwid(): String {
    inMemoryHwid?.let { return it }
    synchronized(this) {
      inMemoryHwid?.let { return it }
      val prefs = appContext.getSharedPreferences(IDENTITY_PREFS, Context.MODE_PRIVATE)
      val vaultPersisted = secretVault.getPersistedHwid()?.trim().orEmpty()
      if (isFormattedHwid(vaultPersisted)) {
        if (prefs.getString(KEY_DEVICE_HWID, null) != vaultPersisted) {
          prefs.edit().putString(KEY_DEVICE_HWID, vaultPersisted).apply()
        }
        inMemoryHwid = vaultPersisted
        return vaultPersisted
      }

      val persisted = prefs.getString(KEY_DEVICE_HWID, null)?.trim().orEmpty()
      if (isFormattedHwid(persisted)) {
        secretVault.savePersistedHwid(persisted)
        inMemoryHwid = persisted
        return persisted
      }

      val androidId =
        runCatching {
            Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
          }
          .getOrNull()
          .orEmpty()
          .trim()

      val computed =
        computeDeterministicHwid(
          androidId = androidId,
          board = Build.BOARD.orEmpty(),
          brand = Build.BRAND.orEmpty(),
          device = Build.DEVICE.orEmpty(),
          hardware = Build.HARDWARE.orEmpty(),
          manufacturer = Build.MANUFACTURER.orEmpty(),
          model = Build.MODEL.orEmpty(),
          product = Build.PRODUCT.orEmpty(),
        )
      prefs.edit().putString(KEY_DEVICE_HWID, computed).apply()
      secretVault.savePersistedHwid(computed)
      inMemoryHwid = computed
      return computed
    }
  }

  internal fun getMaxSeenServerTimeMs(): Long = secretVault.getMaxSeenServerTimeMs()

  internal fun recordServerTimeMs(serverTimeMs: Long) {
    secretVault.updateMaxSeenServerTimeMs(serverTimeMs)
  }

  internal fun computeDeterministicHwid(
    androidId: String,
    board: String,
    brand: String,
    device: String,
    hardware: String,
    manufacturer: String,
    model: String,
    product: String,
  ): String {
    val fingerprintMaterial =
      listOf(
          androidId.lowercase(Locale.US),
          board.trim().lowercase(Locale.US),
          brand.trim().lowercase(Locale.US),
          device.trim().lowercase(Locale.US),
          hardware.trim().lowercase(Locale.US),
          manufacturer.trim().lowercase(Locale.US),
          model.trim().lowercase(Locale.US),
          product.trim().lowercase(Locale.US),
        )
        .joinToString("|")

    val digest = MessageDigest.getInstance("SHA-256").digest(fingerprintMaterial.toByteArray(Charsets.UTF_8))
    val hex20 =
      digest
        .take(10)
        .joinToString("") { b -> "%02X".format(b) }
    return hex20.chunked(4).joinToString("-")
  }

  private fun isFormattedHwid(value: String): Boolean {
    return value.matches(Regex("^[0-9A-F]{4}(?:-[0-9A-F]{4}){4}$"))
  }
}
