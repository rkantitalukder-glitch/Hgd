package com.example.engine

import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

object NativeHttpClient {
  val client: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(25, TimeUnit.SECONDS)
      .writeTimeout(15, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  data class FetchResponse(
    val status: Int,
    val statusText: String,
    val headers: Map<String, String>,
    val bodyText: String,
    val bodyBytes: ByteArray = ByteArray(0),
  )

  fun execute(
    url: String,
    method: String,
    headers: Map<String, String>,
    body: String,
    bodyIsBase64: Boolean = false,
  ): FetchResponse {
    val builder = Request.Builder().url(url)
    for ((k, v) in headers) {
      if (k.isNotBlank() && !k.equals("Accept-Encoding", ignoreCase = true) && !k.equals("Host", ignoreCase = true) && !k.equals("Content-Length", ignoreCase = true)) {
        builder.header(k, v)
      }
    }

    val upper = method.uppercase()
    if (upper == "GET" || upper == "HEAD") {
      builder.method(upper, null)
    } else {
      val contentType =
        (headers["Content-Type"] ?: headers["content-type"] ?: if (bodyIsBase64) "application/octet-stream" else "application/json")
          .toMediaTypeOrNull()
      val reqBody =
        if (bodyIsBase64) {
          val decoded = android.util.Base64.decode(body, android.util.Base64.DEFAULT)
          decoded.toRequestBody(contentType)
        } else {
          body.toRequestBody(contentType)
        }
      builder.method(upper, reqBody)
    }

    client.newCall(builder.build()).execute().use { resp ->
      val respHeaders = LinkedHashMap<String, String>()
      for (name in resp.headers.names()) {
        respHeaders[name.lowercase()] = resp.header(name).orEmpty()
      }
      val maxBytes = 16 * 1024 * 1024
      val rawBytes =
        resp.body?.byteStream()?.use { input ->
          val out = java.io.ByteArrayOutputStream()
          val buf = ByteArray(16 * 1024)
          var total = 0
          while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            val allowed = minOf(read, maxBytes - total)
            if (allowed > 0) {
              out.write(buf, 0, allowed)
              total += allowed
            }
            if (total >= maxBytes) break
          }
          out.toByteArray()
        } ?: ByteArray(0)
      val ct = resp.header("Content-Type").orEmpty().lowercase()
      val isBinary =
        ct.contains("image/") ||
          ct.contains("audio/") ||
          ct.contains("video/") ||
          ct.contains("wasm") ||
          ct.contains("octet-stream")
      val text = if (isBinary) "" else rawBytes.toString(Charsets.UTF_8)
      return FetchResponse(
        status = resp.code,
        statusText = resp.message,
        headers = respHeaders,
        bodyText = text,
        bodyBytes = rawBytes,
      )
    }
  }
}
