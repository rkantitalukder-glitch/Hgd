package com.example.performance

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class PerformanceTier {
  HIGH_END,
  MID_RANGE,
  LOW_END,
}

data class PerformanceProfile(
  val tier: PerformanceTier,
  val totalRamMb: Long,
  val cpuCores: Int,
  val isLowRamFlag: Boolean,
  val enableGlassBlur: Boolean,
  val enableNeonGlow: Boolean,
  val enableAmbientOrbs: Boolean,
  val enableSpringMotion: Boolean,
  val webViewInitStaggerMs: Long,
  val maxLogLines: Int,
  val captureMaxWidthPx: Int,
  val captureMaxHeightPx: Int,
) {
  companion object {
    fun forTier(
      tier: PerformanceTier,
      totalRamMb: Long,
      cpuCores: Int,
      isLowRamFlag: Boolean,
    ): PerformanceProfile =
      when (tier) {
        PerformanceTier.HIGH_END ->
          PerformanceProfile(
            tier = PerformanceTier.HIGH_END,
            totalRamMb = totalRamMb,
            cpuCores = cpuCores,
            isLowRamFlag = isLowRamFlag,
            enableGlassBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
            enableNeonGlow = true,
            enableAmbientOrbs = true,
            enableSpringMotion = true,
            webViewInitStaggerMs = 70L,
            maxLogLines = 180,
            captureMaxWidthPx = 720,
            captureMaxHeightPx = 1280,
          )
        PerformanceTier.MID_RANGE ->
          PerformanceProfile(
            tier = PerformanceTier.MID_RANGE,
            totalRamMb = totalRamMb,
            cpuCores = cpuCores,
            isLowRamFlag = isLowRamFlag,
            enableGlassBlur = false,
            enableNeonGlow = true,
            enableAmbientOrbs = false,
            enableSpringMotion = true,
            webViewInitStaggerMs = 130L,
            maxLogLines = 140,
            captureMaxWidthPx = 640,
            captureMaxHeightPx = 1136,
          )
        PerformanceTier.LOW_END ->
          PerformanceProfile(
            tier = PerformanceTier.LOW_END,
            totalRamMb = totalRamMb,
            cpuCores = cpuCores,
            isLowRamFlag = isLowRamFlag,
            enableGlassBlur = false,
            enableNeonGlow = false,
            enableAmbientOrbs = false,
            enableSpringMotion = false,
            webViewInitStaggerMs = 220L,
            maxLogLines = 80,
            captureMaxWidthPx = 480,
            captureMaxHeightPx = 854,
          )
      }
  }
}

class AdaptivePerformanceManager(context: Context) {

  private val baseTier: PerformanceTier
  private val totalRamMb: Long
  private val cpuCores: Int
  private val isLowRamFlag: Boolean

  private val _profile: MutableStateFlow<PerformanceProfile>
  val profile: StateFlow<PerformanceProfile>

  init {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memInfo = ActivityManager.MemoryInfo()
    val hasMemInfo =
      runCatching {
        am?.getMemoryInfo(memInfo)
        memInfo.totalMem > 0L
      }.getOrDefault(false)

    totalRamMb = if (hasMemInfo) memInfo.totalMem / (1024L * 1024L) else 4096L
    isLowRamFlag = runCatching { am?.isLowRamDevice ?: false }.getOrDefault(false)
    cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    baseTier = classifyDevice(totalRamMb, cpuCores, isLowRamFlag)
    val initial = PerformanceProfile.forTier(baseTier, totalRamMb, cpuCores, isLowRamFlag)
    _profile = MutableStateFlow(initial)
    profile = _profile.asStateFlow()
  }

  fun onTrimMemory(level: Int) {
    val current = _profile.value
    when {
      level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
        if (current.tier != PerformanceTier.LOW_END) {
          _profile.value =
            PerformanceProfile.forTier(PerformanceTier.LOW_END, totalRamMb, cpuCores, isLowRamFlag)
        }
      }
      level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> {
        if (current.tier == PerformanceTier.HIGH_END) {
          _profile.value =
            PerformanceProfile.forTier(PerformanceTier.MID_RANGE, totalRamMb, cpuCores, isLowRamFlag)
        }
      }
    }
  }

  fun restoreBaselineIfHealthy(context: Context) {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
    val memInfo = ActivityManager.MemoryInfo()
    runCatching { am.getMemoryInfo(memInfo) }.onFailure { return }
    if (!memInfo.lowMemory && memInfo.availMem > memInfo.threshold * 2L) {
      if (_profile.value.tier != baseTier) {
        _profile.value = PerformanceProfile.forTier(baseTier, totalRamMb, cpuCores, isLowRamFlag)
      }
    }
  }

  companion object {
    fun classifyDevice(
      totalRamMb: Long,
      cpuCores: Int,
      isLowRamDevice: Boolean,
    ): PerformanceTier {
      if (isLowRamDevice || totalRamMb < 3500L || cpuCores <= 4) {
        return PerformanceTier.LOW_END
      }
      if (totalRamMb >= 5800L && cpuCores >= 6) {
        return PerformanceTier.HIGH_END
      }
      return PerformanceTier.MID_RANGE
    }
  }
}
