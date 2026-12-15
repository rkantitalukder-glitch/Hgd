package com.example.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates per-account proxy rotation (when a proxy pool is supplied via ProxyController)
 * and tracks consecutive same-IP card/risk flags on Android.
 *
 * Note: Android apps without root/VpnService cannot programmatically toggle airplane mode
 * or force the cellular carrier to assign a fresh IPv4/IPv6 exit address. When no proxy pool
 * is configured, this manager logs honest guidance when consecutive card checks occur on the same
 * active network transport so the operator can toggle VPN/mobile data cleanly.
 */
class IpRotationManager(private val context: Context) {

  data class RotationOutcome(
    val usedProxy: Boolean,
    val activeProxyLabel: String?,
    val consecutiveCardFlags: Int,
    val transportHint: String,
    val shouldPromptNetworkSwitch: Boolean,
  )

  private val proxyPool = mutableListOf<String>()
  private val proxyIndex = AtomicInteger(0)
  private val consecutiveCardChecks = AtomicInteger(0)
  private val lock = Any()
  private val mainExecutor = Executor { runnable -> runnable.run() }

  @Volatile
  private var lastActiveProxy: String? = null

  fun setProxyPool(proxies: List<String>) {
    val cleaned =
      proxies
        .map { it.trim() }
        .filter { it.contains(":") && !it.contains(" ") }
        .distinct()
    synchronized(lock) {
      proxyPool.clear()
      proxyPool.addAll(cleaned)
      proxyIndex.set(0)
    }
    if (cleaned.isEmpty()) {
      clearProxyOverride()
    }
  }

  fun hasConfiguredProxies(): Boolean = synchronized(lock) { proxyPool.isNotEmpty() }

  fun currentProxyLabel(): String? = lastActiveProxy

  fun onAccountSuccess() {
    consecutiveCardChecks.set(0)
  }

  fun rotateForReason(reason: String): RotationOutcome {
    val isCardTrigger = reason.contains("card", ignoreCase = true)
    val streak = if (isCardTrigger) consecutiveCardChecks.incrementAndGet() else consecutiveCardChecks.get()
    val transport = describeActiveTransport()

    val nextProxy: String? =
      synchronized(lock) {
        if (proxyPool.isEmpty()) null
        else proxyPool[proxyIndex.getAndIncrement() % proxyPool.size]
      }

    if (nextProxy != null && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
      val applied = applyProxyRule(nextProxy)
      if (applied) {
        lastActiveProxy = nextProxy
        return RotationOutcome(
          usedProxy = true,
          activeProxyLabel = maskProxyLabel(nextProxy),
          consecutiveCardFlags = streak,
          transportHint = transport,
          shouldPromptNetworkSwitch = false,
        )
      }
    }

    lastActiveProxy = null
    return RotationOutcome(
      usedProxy = false,
      activeProxyLabel = null,
      consecutiveCardFlags = streak,
      transportHint = transport,
      shouldPromptNetworkSwitch = isCardTrigger && streak >= 1,
    )
  }

  private fun applyProxyRule(proxyUrl: String): Boolean {
    return runCatching {
      val normalized =
        if ("://" in proxyUrl) proxyUrl
        else "http://$proxyUrl"
      val config =
        ProxyConfig.Builder()
          .addProxyRule(normalized)
          .addDirect("127.0.0.1")
          .addDirect("localhost")
          .addDirect("appassets.androidplatform.net")
          .build()
      ProxyController.getInstance().setProxyOverride(config, mainExecutor) {}
      true
    }.getOrDefault(false)
  }

  fun clearProxyOverride() {
    lastActiveProxy = null
    if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
      runCatching {
        ProxyController.getInstance().clearProxyOverride(mainExecutor) {}
      }
    }
  }

  fun describeActiveTransport(): String {
    return runCatching {
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return "network"
      val net = cm.activeNetwork ?: return "offline"
      val caps = cm.getNetworkCapabilities(net) ?: return "network"
      when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        else -> "Network"
      }
    }.getOrDefault("Network")
  }

  private fun maskProxyLabel(raw: String): String {
    val hostPort = raw.substringAfter("://").substringAfter("@")
    val host = hostPort.substringBefore(":")
    val port = hostPort.substringAfter(":", "")
    val maskedHost = if (host.length > 6) "${host.take(3)}***${host.takeLast(3)}" else host
    return if (port.isNotBlank()) "$maskedHost:$port" else maskedHost
  }
}
