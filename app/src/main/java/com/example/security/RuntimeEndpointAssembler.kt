package com.example.security

import com.example.engine.RuntimeAssetSegments
import com.example.model.NetProtocolTokens
import com.example.storage.RemoteStorageNodes
import com.example.ui.theme.DisplayChannelTokens
import java.util.Arrays

internal object RuntimeEndpointAssembler {

  fun buildKeyApiUrl(timestampMs: Long? = null): String {
    return buildGitHubApiUrl(RuntimeAssetSegments.keyDocSegment(), timestampMs)
  }

  fun buildKeyRawUrl(timestampMs: Long): String {
    return buildGitHubRawUrl(RuntimeAssetSegments.keyDocSegment(), timestampMs)
  }

  fun buildUpdateApiUrl(timestampMs: Long? = null): String {
    return buildGitHubApiUrl(RemoteStorageNodes.updateDocSegment(), timestampMs)
  }

  fun buildUpdateRawUrl(timestampMs: Long): String {
    return buildGitHubRawUrl(RemoteStorageNodes.updateDocSegment(), timestampMs)
  }

  fun buildTelegramFallbackUrl(): String {
    val bytes = DisplayChannelTokens.updateChannelSegment()
    return try {
      String(bytes, Charsets.UTF_8)
    } finally {
      Arrays.fill(bytes, 0.toByte())
    }
  }

  fun decodeExpectedCertHex(): String {
    val bytes = RuntimeAssetSegments.certFingerprintBytes()
    return try {
      String(bytes, Charsets.UTF_8)
    } finally {
      Arrays.fill(bytes, 0.toByte())
    }
  }

  fun decodeProbeTokens(): List<String> {
    val rawList =
      listOf(
        RuntimeAssetSegments.probeF1(),
        RuntimeAssetSegments.probeF2(),
        RuntimeAssetSegments.probeF3(),
        RuntimeAssetSegments.probeX1(),
        RuntimeAssetSegments.probeX2(),
        RuntimeAssetSegments.probeX3(),
        RuntimeAssetSegments.probeT1(),
        RuntimeAssetSegments.probeF4(),
        RuntimeAssetSegments.probeF5(),
        RuntimeAssetSegments.probeF6(),
        RuntimeAssetSegments.probeX4(),
      )
    return try {
      rawList.map { String(it, Charsets.UTF_8) }
    } finally {
      rawList.forEach { Arrays.fill(it, 0.toByte()) }
    }
  }

  fun assembleSessionSaltBytes(): ByteArray {
    val parts =
      listOf(
        NetProtocolTokens.sealShardA(),
        RemoteStorageNodes.sealShardB(),
        DisplayChannelTokens.sealShardC(),
        RuntimeAssetSegments.sealShardD(),
      )
    var totalLen = 0
    for (p in parts) totalLen += p.size
    val out = ByteArray(totalLen)
    return try {
      var cursor = 0
      for (p in parts) {
        System.arraycopy(p, 0, out, cursor, p.size)
        cursor += p.size
      }
      out
    } finally {
      parts.forEach { Arrays.fill(it, 0.toByte()) }
    }
  }

  private fun buildGitHubApiUrl(fileSegment: ByteArray, timestampMs: Long?): String {
    val parts =
      mutableListOf(
        NetProtocolTokens.schemeSegment(),
        RemoteStorageNodes.apiHostSegment(),
        RemoteStorageNodes.reposBaseSegment(),
        RemoteStorageNodes.ownerSegment(),
        NetProtocolTokens.dividerSegment(),
        RuntimeAssetSegments.repoNameSegment(),
        NetProtocolTokens.contentPrefixSegment(),
        fileSegment,
        NetProtocolTokens.refQuerySegment(),
        NetProtocolTokens.branchSegment(),
      )
    if (timestampMs != null) {
      parts.add(NetProtocolTokens.tsQueryParamSegment())
      parts.add(timestampMs.toString().toByteArray(Charsets.UTF_8))
    }
    return joinAndWipe(parts)
  }

  private fun buildGitHubRawUrl(fileSegment: ByteArray, timestampMs: Long): String {
    val querySuffix = "?t=$timestampMs".toByteArray(Charsets.UTF_8)
    val parts =
      listOf(
        NetProtocolTokens.schemeSegment(),
        DisplayChannelTokens.rawHostSegment(),
        NetProtocolTokens.dividerSegment(),
        RemoteStorageNodes.ownerSegment(),
        NetProtocolTokens.dividerSegment(),
        RuntimeAssetSegments.repoNameSegment(),
        NetProtocolTokens.dividerSegment(),
        NetProtocolTokens.branchSegment(),
        NetProtocolTokens.dividerSegment(),
        fileSegment,
        querySuffix,
      )
    return joinAndWipe(parts)
  }

  private fun joinAndWipe(parts: List<ByteArray>): String {
    var totalLen = 0
    for (p in parts) totalLen += p.size
    val chars = CharArray(totalLen)
    var cursor = 0
    return try {
      for (p in parts) {
        for (b in p) {
          chars[cursor++] = (b.toInt() and 0xFF).toChar()
        }
      }
      String(chars)
    } finally {
      for (p in parts) Arrays.fill(p, 0.toByte())
      Arrays.fill(chars, '\u0000')
    }
  }
}
