package com.example.security

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.provider.Settings
import com.example.BuildConfig
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.zip.ZipFile

interface IntegrityChecker {
  fun verifyEnvironment(): IntegrityReport
}

data class IntegrityReport(
  val isClean: Boolean,
  val failureReason: String? = null,
)

class RuntimeIntegrityGuard(private val context: Context) : IntegrityChecker {

  companion object {
    @Volatile private var cachedReleaseCertClean: Boolean? = null

    private fun isRobolectric(): Boolean =
      Build.FINGERPRINT.orEmpty().equals("robolectric", ignoreCase = true)

    fun isQuickTamperDetected(context: Context): Boolean {
      if (isRobolectric()) return false

      if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) {
        return true
      }

      if (!BuildConfig.DEBUG && (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
        return true
      }

      if (context.packageName != BuildConfig.APPLICATION_ID) {
        return true
      }

      val tokens = RuntimeEndpointAssembler.decodeProbeTokens()
      val xposedClass = tokens[3]
      val xposedToken = tokens[4]
      val lsposedToken = tokens[5]
      val substrateToken = tokens[10]

      if (runCatching { Class.forName(xposedClass) }.isSuccess) {
        return true
      }

      val stackHit =
        Throwable().stackTrace.any { frame ->
          val cls = frame.className.lowercase(Locale.US)
          cls.contains(xposedToken) || cls.contains(lsposedToken) || cls.contains(substrateToken)
        }
      if (stackHit) return true

      if (!BuildConfig.DEBUG) {
        if (NativeSecurityBridge.checkTracerPid()) return true
        val certOk = cachedReleaseCertClean ?: RuntimeIntegrityGuard(context).verifySigningCertificate().also {
          cachedReleaseCertClean = it
        }
        if (!certOk) return true
      }

      return false
    }

    private fun dx(mask: Int, vararg data: Int): String =
      buildString(data.size) {
        for (i in data.indices) {
          append((data[i] xor ((mask + i * 7) and 0xFF)).toChar())
        }
      }
  }

  override fun verifyEnvironment(): IntegrityReport {
    if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) {
      return IntegrityReport(false, "Debugger attachment detected")
    }

    if (!BuildConfig.DEBUG && (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
      return IntegrityReport(false, "Tampered debuggable release binary")
    }

    if (!BuildConfig.DEBUG && !isRobolectric() && isUsbDebuggingEnabled()) {
      return IntegrityReport(false, "USB debugging (ADB) is active")
    }

    if (context.packageName != BuildConfig.APPLICATION_ID) {
      return IntegrityReport(false, "Application package verification failed")
    }

    if (!verifySigningCertificate()) {
      return IntegrityReport(false, "Application signature verification failed")
    }

    if (detectApkTampering()) {
      return IntegrityReport(false, "Application binary integrity verification failed")
    }

    if (detectRootEnvironment()) {
      return IntegrityReport(false, "Rooted or modding environment detected")
    }

    if (detectInstrumentationOrHooks()) {
      return IntegrityReport(false, "Runtime instrumentation framework detected")
    }

    return IntegrityReport(true, null)
  }

  private fun isUsbDebuggingEnabled(): Boolean {
    return runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
      }
      .getOrDefault(false)
  }

  private fun detectApkTampering(): Boolean {
    val sourceDir = context.applicationInfo?.sourceDir.orEmpty()
    if (sourceDir.isBlank()) return false
    val apkFile = File(sourceDir)
    if (!apkFile.exists() || !apkFile.isFile || !apkFile.canRead()) return false
    return runCatching {
        ZipFile(apkFile).use { zip ->
          val dexEntry = zip.getEntry("classes.dex") ?: return@use true
          val manifestEntry = zip.getEntry("AndroidManifest.xml") ?: return@use true
          val arscEntry = zip.getEntry("resources.arsc") ?: return@use true
          dexEntry.size <= 0L ||
            dexEntry.crc == 0L ||
            manifestEntry.size <= 0L ||
            manifestEntry.crc == 0L ||
            arscEntry.size <= 0L ||
            arscEntry.crc == 0L
        }
      }
      .getOrDefault(false)
  }

  private fun detectRootEnvironment(): Boolean {
    if (isRobolectric()) return false

    if (NativeSecurityBridge.checkRootOrHooks()) {
      return true
    }

    val suBinaryPaths =
      arrayOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/vendor/bin/su",
        "/su/bin/su",
        "/data/local/xbin/su",
        "/data/local/bin/su",
        "/data/local/su",
        "/system/app/Superuser.apk",
        "/sbin/.magisk",
        "/data/adb/magisk",
        "/data/adb/ksu",
        "/data/adb/ap",
      )
    if (suBinaryPaths.any { path -> runCatching { File(path).exists() }.getOrDefault(false) }) {
      return true
    }

    val blockedPackages =
      listOf(
        dx(0x31, 82, 87, 94, 104, 57, 36, 51, 34, 48, 30, 34, 9, 44, 104, 121, 9, 34, 41, 40, 48, 57),
        dx(0x55, 60, 51, 117, 13, 18, 25, 1, 20, 29, 120, 14, 22, 13, 83, 81, 85, 97, 88, 72, 102, 116, 125, 118, 124, 96),
        dx(0x19, 124, 85, 17, 11, 2, 15, 29, 127, 46, 39, 14, 19, 10, 23, 19, 121, 39, 46, 20, 39, 15, 59),
        dx(0x23, 64, 91, 68, 70, 50, 41, 47, 63, 46, 112, 105, 53, 35, 2, 23, 2, 24, 113, 126, 112, 127, 107, 119, 101, 102, 82, 65),
        dx(0x41, 34, 41, 34, 120, 62, 59, 63, 45, 53, 55, 60, 46, 48, 41, 61, 126, 49, 60, 46, 56, 36, 38, 106),
        dx(0x61, 2, 8, 2, 72, 23, 25, 29, 15, 23, 71, 21, 28, 3, 8, 25, 34, 71, 42, 41, 63, 50, 34, 56, 48, 60, 59, 34, 100),
        dx(0x27, 72, 69, 91, 92, 81, 79, 89, 100, 120, 98, 92, 114, 121, 103, 111, 125, 123, 115, 114, 99),
        // Runtime modders, patchers, and packet sniffers (hashed comparison avoids plain names in DEX)
        "bin.mt.plus",
        "bin.mt.plus.canary",
        "me.weishu.kernelsu",
        "me.bmax.apatch",
      )

    val blockedPkgSha256 =
      setOf(
        // com.chelpus.lackypatch
        "b3e2b20b703d007e3d4f07d0a0f988c6c23b8f68aa6dc505c5f9e0a6eb4b88fd",
        // com.dimonvideo.luckypatcher
        "f8d6dc763f67c8a66e226259eb74e3694aa27012c09dc4bd3a13b1efbf26ce97",
        // com.forpda.lp
        "179325c6161ec6c2676f3f2eb78bb85a16aa18f0e4964f4b106bb732fd4b1557",
        // com.guoshi.httpcanary
        "16cc88385f9937e77ef0e1640042c726d354556280d7657d7d09eb8f1475684f",
        // com.reqable.android
        "9e4c53230f3f7a1d1145cdcb82241f36154759b8422da6f5dc4ea2cf320e5d7b",
        // com.emanuelef.remote_capture
        "f0c8f3923eb0828b295e0a2f79d7fb59326ef3685161076b0644dc5c28ec2be0",
        // app.greyshirts.sslcapture
        "84e2390b109c7fd9bb38f605212dc6688ed87c6556f8fa48d1f737773c4d35e2",
        // com.gmail.heagoo.apkeditor
        "446f4f73c2a65ef178eb4aa628fd979fb9c7696d83564c694df42152bf9d29dd",
        // com.gmail.heagoo.apkeditor.pro
        "bc356e8053754a977b887ff01841d6cc147461d7dd297a86eb2c27658db16316",
      )

    val pm = context.packageManager
    for (pkg in blockedPackages) {
      val installed =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
              pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
            } else {
              @Suppress("DEPRECATION")
              pm.getPackageInfo(pkg, 0)
            }
          }
          .isSuccess
      if (installed) return true
    }

    val installedHashHit =
      runCatching {
          val md = MessageDigest.getInstance("SHA-256")
          val installedApps =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
              pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
            } else {
              @Suppress("DEPRECATION")
              pm.getInstalledApplications(0)
            }
          installedApps.any { info ->
            md.reset()
            val hex =
              md.digest(info.packageName.lowercase(Locale.US).toByteArray(Charsets.UTF_8))
                .joinToString("") { b -> "%02x".format(b) }
            hex in blockedPkgSha256
          }
        }
        .getOrDefault(false)
    if (installedHashHit) return true

    return false
  }

  internal fun verifySigningCertificate(): Boolean {
    val certs = readApkSigningCerts()
    if (certs.isEmpty()) return false
    val md = MessageDigest.getInstance("SHA-256")
    for (cert in certs) {
      md.reset()
      val hex = md.digest(cert.encoded).joinToString("") { b -> "%02X".format(b) }
      if (isRejectedPublicTestKey(hex)) return false
      if (!BuildConfig.DEBUG && cert is X509Certificate) {
        val subj = cert.subjectX500Principal?.name.orEmpty().lowercase(Locale.US)
        val iss = cert.issuerX500Principal?.name.orEmpty().lowercase(Locale.US)
        if (subj.contains("android debug") || iss.contains("android debug")) {
          return false
        }
      }
    }
    return true
  }

  internal fun isRejectedPublicTestKey(sha256Hex: String): Boolean {
    val normalized = sha256Hex.trim().uppercase(Locale.US)
    val knownPublicTestKey = "A40DA80A59D170CAA950CF15C18C454D47A39B26989D8B640ECD745BA71BF5DC"
    return normalized == knownPublicTestKey
  }

  @Suppress("DEPRECATION")
  private fun readApkSigningCerts(): List<java.security.cert.Certificate> {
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
        signatures.mapNotNull { sig ->
          runCatching { certFactory.generateCertificate(ByteArrayInputStream(sig.toByteArray())) }.getOrNull()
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

    val xposedLoaded = runCatching { Class.forName(xposedClass) }.isSuccess
    if (xposedLoaded) return true

    val stackHit =
      Throwable().stackTrace.any { frame ->
        val cls = frame.className.lowercase(Locale.US)
        cls.contains(xposedToken) || cls.contains(lsposedToken) || cls.contains(substrateToken)
      }
    if (stackHit) return true

    if (!BuildConfig.DEBUG && (hasActiveNativeTracer(tracerPidToken) || NativeSecurityBridge.checkTracerPid())) {
      return true
    }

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
