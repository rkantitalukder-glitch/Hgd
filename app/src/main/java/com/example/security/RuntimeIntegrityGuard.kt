package com.example.security

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import com.example.BuildConfig
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Locale

interface IntegrityChecker {
  fun verifyEnvironment(): IntegrityReport
}

data class IntegrityReport(
  val isClean: Boolean,
  val failureReason: String? = null,
)

class RuntimeIntegrityGuard(private val context: Context) : IntegrityChecker {

  override fun verifyEnvironment(): IntegrityReport {
    if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) {
      return IntegrityReport(false, "Debugger attachment detected")
    }

    if (!BuildConfig.DEBUG && (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
      return IntegrityReport(false, "Tampered debuggable release binary")
    }

    if (context.packageName != BuildConfig.APPLICATION_ID) {
      return IntegrityReport(false, "Application package verification failed")
    }

    if (!verifySigningCertificate()) {
      return IntegrityReport(false, "Application signature verification failed")
    }

    if (detectInstrumentationOrHooks()) {
      return IntegrityReport(false, "Runtime instrumentation framework detected")
    }

    return IntegrityReport(true, null)
  }

  internal fun verifySigningCertificate(): Boolean {
    val actualDigests = readApkSigningSha256List()
    if (actualDigests.isEmpty()) return false
    return actualDigests.none { digest -> isRejectedPublicTestKey(digest) }
  }

  internal fun isRejectedPublicTestKey(sha256Hex: String): Boolean {
    // Reject known publicly leaked AOSP/apktool/modder auto-signer testkey digest
    val normalized = sha256Hex.trim().uppercase(Locale.US)
    val knownPublicTestKey = "A40DA80A59D170CAA950CF15C18C454D47A39B26989D8B640ECD745BA71BF5DC"
    return normalized == knownPublicTestKey
  }

  @Suppress("DEPRECATION")
  private fun readApkSigningSha256List(): List<String> {
    return runCatching {
        val pm = context.packageManager
        val pkgName = context.packageName
        val signatures =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signingInfo = info.signingInfo ?: return@runCatching emptyList()
            val signers =
              if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
              } else {
                signingInfo.signingCertificateHistory ?: signingInfo.apkContentsSigners
              }
            signers
          } else {
            val info = pm.getPackageInfo(pkgName, PackageManager.GET_SIGNATURES)
            info.signatures
          }
        if (signatures.isNullOrEmpty()) return@runCatching emptyList()
        val certFactory = java.security.cert.CertificateFactory.getInstance("X.509")
        val md = MessageDigest.getInstance("SHA-256")
        signatures.mapNotNull { sig ->
          val rawBytes = sig.toByteArray()
          val parsedCert =
            runCatching { certFactory.generateCertificate(rawBytes.inputStream()) }.getOrNull()
              ?: return@mapNotNull null
          md.reset()
          md.digest(parsedCert.encoded).joinToString("") { b -> "%02X".format(b) }
        }
      }
      .getOrDefault(emptyList())
  }

  private fun detectInstrumentationOrHooks(): Boolean {
    val tokens = RuntimeEndpointAssembler.decodeProbeTokens()
    val fridaToken = tokens[0]
    val gumToken = tokens[1]
    val fridaServerToken = tokens[2]
    val xposedClass = tokens[3]
    val xposedToken = tokens[4]
    val lsposedToken = tokens[5]
    val tracerPidToken = tokens[6]
    val gumLoopToken = tokens[7]
    val poolFridaToken = tokens[8]
    val linjectorToken = tokens[9]
    val substrateToken = tokens[10]

    // 1. Check Xposed class loading & stack frames
    val xposedLoaded = runCatching { Class.forName(xposedClass) }.isSuccess
    if (xposedLoaded) return true

    val stackHit =
      Throwable().stackTrace.any { frame ->
        val cls = frame.className.lowercase(Locale.US)
        cls.contains(xposedToken) || cls.contains(lsposedToken) || cls.contains(substrateToken)
      }
    if (stackHit) return true

    // 2. Check /proc/self/status for active native ptrace attachment in release builds
    if (!BuildConfig.DEBUG && hasActiveNativeTracer(tracerPidToken)) {
      return true
    }

    // 3. Scan /proc/self/task/*/comm for Frida / Gadget / injector threads
    val threadHit =
      runCatching {
          val taskDir = File("/proc/self/task")
          val threads = taskDir.listFiles() ?: return@runCatching false
          threads.any { tidDir ->
            val commFile = File(tidDir, "comm")
            if (!commFile.exists() || !commFile.canRead()) return@any false
            val name = commFile.readText().trim().lowercase(Locale.US)
            name.contains(gumLoopToken) ||
              name.contains(poolFridaToken) ||
              name.contains(linjectorToken) ||
              name.contains(fridaToken)
          }
        }
        .getOrDefault(false)
    if (threadHit) return true

    // 4. Scan /proc/self/maps for Frida / Xposed / LSPosed / Substrate libraries
    val mapsHit =
      runCatching {
          val mapsFile = File("/proc/self/maps")
          if (!mapsFile.exists() || !mapsFile.canRead()) return@runCatching false
          mapsFile.useLines { seq ->
            seq.any { line ->
              val lower = line.lowercase(Locale.US)
              lower.contains(fridaToken) ||
                lower.contains(gumToken) ||
                lower.contains(fridaServerToken) ||
                lower.contains(xposedToken) ||
                lower.contains(lsposedToken) ||
                lower.contains(linjectorToken) ||
                lower.contains(substrateToken)
            }
          }
        }
        .getOrDefault(false)
    if (mapsHit) return true

    // 5. Probe default Frida server ports (27042, 27043) quickly on loopback
    for (port in intArrayOf(27042, 27043)) {
      val open =
        runCatching {
            Socket().use { sock ->
              sock.connect(InetSocketAddress("127.0.0.1", port), 45)
              true
            }
          }
          .getOrDefault(false)
      if (open) return true
    }

    return false
  }

  private fun hasActiveNativeTracer(tracerPidToken: String): Boolean {
    return runCatching {
        val statusFile = File("/proc/self/status")
        if (!statusFile.exists() || !statusFile.canRead()) return@runCatching false
        statusFile.useLines { lines ->
          lines.any { raw ->
            val lower = raw.lowercase(Locale.US)
            if (lower.startsWith("$tracerPidToken:")) {
              val pid = lower.substringAfter(':').trim().toIntOrNull() ?: 0
              pid > 0
            } else {
              false
            }
          }
        }
      }
      .getOrDefault(false)
  }
}
