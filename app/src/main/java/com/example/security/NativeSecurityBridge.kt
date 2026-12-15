package com.example.security

import androidx.annotation.Keep

@Keep
object NativeSecurityBridge {

  @Volatile
  var isNativeLibraryLoaded: Boolean = false
    private set

  init {
    isNativeLibraryLoaded =
      try {
        System.loadLibrary("meta_native_guard")
        true
      } catch (_: UnsatisfiedLinkError) {
        false
      } catch (_: Throwable) {
        false
      }
  }

  private external fun nativeHasTracerPid(): Boolean

  private external fun nativeHasRootOrHookArtifacts(): Boolean

  private external fun nativeNormalizeSeed(input: String): String

  fun checkTracerPid(): Boolean {
    if (!isNativeLibraryLoaded) return false
    return runCatching { nativeHasTracerPid() }.getOrDefault(false)
  }

  fun checkRootOrHooks(): Boolean {
    if (!isNativeLibraryLoaded) return false
    return runCatching { nativeHasRootOrHookArtifacts() }.getOrDefault(false)
  }

  fun normalizeSeed(input: String): String {
    if (!isNativeLibraryLoaded) return input.uppercase()
    return runCatching { nativeNormalizeSeed(input) }.getOrElse { input.uppercase() }
  }
}
