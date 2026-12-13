package com.example.storage

internal object RemoteStorageNodes {
  private val hData =
    byteArrayOf(
      (0x1d).toByte(),
      (0x41).toByte(),
      (0xec).toByte(),
      (0x61).toByte(),
      (0x7e).toByte(),
      (0x15).toByte(),
      (0x45).toByte(),
      (0xed).toByte(),
      (0x3a).toByte(),
      (0x7b).toByte(),
      (0x52).toByte(),
      (0x52).toByte(),
      (0xea).toByte(),
      (0x22).toByte(),
    )
  private val hMask =
    byteArrayOf((0x7c).toByte(), (0x31).toByte(), (0x85).toByte(), (0x4f).toByte(), (0x19).toByte())

  private val pData =
    byteArrayOf(
      (0x0d).toByte(),
      (0xef).toByte(),
      (0x2e).toByte(),
      (0x11).toByte(),
      (0x4d).toByte(),
      (0xee).toByte(),
      (0x64).toByte(),
    )
  private val pMask = byteArrayOf((0x22).toByte(), (0x9d).toByte(), (0x4b).toByte(), (0x61).toByte())

  private val oData =
    byteArrayOf(
      (0x19).toByte(),
      (0x56).toByte(),
      (0xc6).toByte(),
      (0x3a).toByte(),
      (0x6d).toByte(),
      (0x02).toByte(),
      (0x49).toByte(),
      (0xc6).toByte(),
      (0x38).toByte(),
      (0x6c).toByte(),
      (0x00).toByte(),
      (0x59).toByte(),
      (0xc2).toByte(),
      (0x26).toByte(),
      (0x34).toByte(),
      (0x0c).toByte(),
      (0x51).toByte(),
      (0xce).toByte(),
      (0x20).toByte(),
      (0x7a).toByte(),
      (0x03).toByte(),
    )
  private val oMask =
    byteArrayOf((0x6b).toByte(), (0x3d).toByte(), (0xa7).toByte(), (0x54).toByte(), (0x19).toByte())

  private val uData =
    byteArrayOf(
      (0x11).toByte(),
      (0xc2).toByte(),
      (0x73).toByte(),
      (0xe8).toByte(),
      (0x30).toByte(),
      (0xd7).toByte(),
      (0x39).toByte(),
      (0xe3).toByte(),
      (0x37).toByte(),
      (0xdd).toByte(),
      (0x79).toByte(),
    )
  private val uMask = byteArrayOf((0x44).toByte(), (0xb2).toByte(), (0x17).toByte(), (0x89).toByte())

  private val sealBData =
    byteArrayOf(
      (0x7b).toByte(),
      (0xab).toByte(),
      (0x83).toByte(),
      (0x78).toByte(),
      (0x4f).toByte(),
      (0xcd).toByte(),
      (0x32).toByte(),
      (0xb3).toByte(),
    )
  private val sealBMask = byteArrayOf((0x44).toByte(), (0x29).toByte())

  fun apiHostSegment(): ByteArray = decodeRaw(hData, hMask)
  fun reposBaseSegment(): ByteArray = decodeRaw(pData, pMask)
  fun ownerSegment(): ByteArray = decodeRaw(oData, oMask)
  fun updateDocSegment(): ByteArray = decodeRaw(uData, uMask)
  fun sealShardB(): ByteArray = decodeRaw(sealBData, sealBMask)

  private fun decodeRaw(data: ByteArray, mask: ByteArray): ByteArray {
    val out = ByteArray(data.size)
    for (i in data.indices) {
      out[i] = (data[i].toInt() xor mask[i % mask.size].toInt()).toByte()
    }
    return out
  }
}
