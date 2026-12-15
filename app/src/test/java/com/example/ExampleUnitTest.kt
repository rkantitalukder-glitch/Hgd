package com.example

import com.example.engine.BrowserFingerprintManager
import com.example.security.GateUiState
import com.example.security.KeyMatchEvaluator
import com.example.security.LockReason
import org.junit.Assert.*
import org.junit.Test

/**
 * Local JVM unit tests verifying GitHub HWID license matching and per-account device fingerprints.
 */
class ExampleUnitTest {

  private val deviceA = "CB13-E00C-AEEC-1ACB-B896"
  private val deviceB = "7AA9-82F0-C7A6-48F3-283E"
  private val nowMs = 1_760_000_000_000L

  @Test
  fun `hwid license list unlocks approved device and rejects expired banned or unregistered`() {
    val keyText =
      """
      # Approved and timed HWID entries
      $deviceA|${nowMs + 900_000L}|rh
      $deviceB|${nowMs - 5_000L}|expired_user
      1122-3344-5566-7788-99AA|BANNED
      """.trimIndent()

    val unlocked = KeyMatchEvaluator.evaluate(keyText, deviceA, nowMs)
    assertTrue(unlocked is GateUiState.Unlocked)
    assertEquals(nowMs + 900_000L, (unlocked as GateUiState.Unlocked).expiresAtMs)

    val expired = KeyMatchEvaluator.evaluate(keyText, deviceB, nowMs)
    assertTrue(expired is GateUiState.Locked)
    assertEquals(LockReason.EXPIRED, (expired as GateUiState.Locked).reason)

    val banned = KeyMatchEvaluator.evaluate(keyText, "1122-3344-5566-7788-99AA", nowMs)
    assertTrue(banned is GateUiState.Locked)
    assertEquals(LockReason.EXPIRED, (banned as GateUiState.Locked).reason)

    val unknown = KeyMatchEvaluator.evaluate(keyText, "DEAD-BEEF-CAFE-BABE-1234", nowMs)
    assertTrue(unknown is GateUiState.Locked)
    assertEquals(LockReason.UNREGISTERED, (unknown as GateUiState.Locked).reason)
  }

  @Test
  fun `hwid matching supports dashless colon lifetime and isolates user notes`() {
    val dashless = deviceA.replace("-", "").lowercase()
    val colonLifetime = KeyMatchEvaluator.evaluate("\uFEFF$dashless:LIFETIME", deviceA, nowMs)
    assertTrue(colonLifetime is GateUiState.Unlocked)
    assertNull((colonLifetime as GateUiState.Unlocked).expiresAtMs)

    // User notes and labels do not cross-match another device
    val notedText = "$deviceB|${nowMs + 900_000L}|UserNoteName"
    val nonOwner = KeyMatchEvaluator.evaluate(notedText, deviceA, nowMs)
    assertTrue(nonOwner is GateUiState.Locked)
    assertEquals(LockReason.UNREGISTERED, (nonOwner as GateUiState.Locked).reason)

    val owner = KeyMatchEvaluator.evaluate(notedText, deviceB, nowMs)
    assertTrue(owner is GateUiState.Unlocked)
    assertEquals(nowMs + 900_000L, (owner as GateUiState.Unlocked).expiresAtMs)
  }

  @Test
  fun `fingerprint manager randomizes coherent mobile profiles across countries`() {
    val usProfiles = (1..8).map { BrowserFingerprintManager.generateProfile("US") }
    assertTrue(usProfiles.map { it.profileId }.toSet().size >= 7)
    assertTrue(usProfiles.map { it.canvasSeed }.toSet().size >= 7)
    assertTrue(usProfiles.all { it.userAgent.contains("Android") && it.userAgent.contains("Chrome/") })
    assertTrue(usProfiles.all { it.timeZoneId.startsWith("America/") })
    assertTrue(usProfiles.all { it.screenWidth in 360..420 && it.screenHeight >= 720 })
    assertTrue(usProfiles.all { it.webglVendor.isNotBlank() && it.webglRenderer.isNotBlank() })

    val bdProfile = BrowserFingerprintManager.generateProfile("BD")
    assertEquals("Asia/Dhaka", bdProfile.timeZoneId)
    assertEquals(-360, bdProfile.timezoneOffsetMinutes)
  }
}
