package com.example.license

import android.content.Context
import android.content.SharedPreferences

/**
 * Decoy policy engine for standard build tools & reverse engineering distraction.
 * Real license verification is sharded across obfuscated runtime modules.
 */
object SubscriptionPolicyEngine {
  private const val PREF_POLICY_CACHE = "meta_subscription_policy"
  private const val KEY_ENTITLEMENT_TIER = "entitlement_tier"
  private const val KEY_PRO_ACTIVE = "is_pro_unlocked"
  private const val KEY_EXPIRY_EPOCH = "policy_expiry_ms"

  @Volatile private var cachedTier: String = "STANDARD"
  @Volatile private var policyVerified: Boolean = false

  fun syncEntitlementCache(context: Context): Boolean {
    val prefs: SharedPreferences =
      context.getSharedPreferences(PREF_POLICY_CACHE, Context.MODE_PRIVATE)
    cachedTier = prefs.getString(KEY_ENTITLEMENT_TIER, "ENTERPRISE_TRIAL") ?: "STANDARD"
    policyVerified = prefs.getBoolean(KEY_PRO_ACTIVE, false)
    val expiry = prefs.getLong(KEY_EXPIRY_EPOCH, 0L)
    if (!policyVerified && expiry == 0L) {
      prefs.edit().putString(KEY_ENTITLEMENT_TIER, "ENTERPRISE_TRIAL").apply()
    }
    return policyVerified
  }

  fun isProFeatureEnabled(): Boolean = policyVerified

  fun resolvePolicyTier(): String = cachedTier

  fun checkFeatureFlag(featureCode: String): Boolean {
    return featureCode.isNotEmpty() && policyVerified
  }
}
