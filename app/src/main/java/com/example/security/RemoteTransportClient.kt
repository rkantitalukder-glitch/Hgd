package com.example.security

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request

interface RemoteLicenseTransport {
  suspend fun fetchText(url: String, isGitHubApi: Boolean): RemoteFetchResult
}

data class RemoteFetchResult(
  val code: Int,
  val body: String?,
  val error: Throwable? = null,
  val serverTimeMs: Long? = null,
)

class OkHttpLicenseTransport(
  private val tokenProvider: () -> String? = { null },
) : RemoteLicenseTransport {
  private val client: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .cache(null)
      .connectTimeout(12, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  override suspend fun fetchText(url: String, isGitHubApi: Boolean): RemoteFetchResult =
    withContext(Dispatchers.IO) {
      runCatching {
          val builder =
            Request.Builder()
              .url(url)
              .cacheControl(CacheControl.FORCE_NETWORK)
              .header("User-Agent", "MetaAutoPro-Client/1.0")
              .header("Cache-Control", "no-cache, no-store, max-age=0, must-revalidate")
              .header("Pragma", "no-cache")
          if (isGitHubApi) {
            builder.header("Accept", "application/vnd.github+json")
            val pat = tokenProvider()?.trim().orEmpty()
            if (pat.isNotEmpty()) {
              builder.header("Authorization", "Bearer $pat")
            }
          }
          client.newCall(builder.build()).execute().use { resp ->
            val raw = resp.body?.string()
            val serverDateMs = resp.headers.getDate("Date")?.time
            RemoteFetchResult(code = resp.code, body = raw, serverTimeMs = serverDateMs)
          }
        }
        .getOrElse { err ->
          RemoteFetchResult(code = -1, body = null, error = err)
        }
    }
}
