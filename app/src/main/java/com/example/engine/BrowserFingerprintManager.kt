package com.example.engine

import java.security.SecureRandom
import java.util.Locale
import org.json.JSONObject

data class DeviceFingerprintProfile(
  val profileId: String,
  val userAgent: String,
  val deviceModel: String,
  val androidVersion: String,
  val chromeMajor: Int,
  val screenWidth: Int,
  val screenHeight: Int,
  val devicePixelRatio: Float,
  val hardwareConcurrency: Int,
  val deviceMemoryGb: Int,
  val timeZoneId: String,
  val timezoneOffsetMinutes: Int, // JS Date.getTimezoneOffset() value (positive = west of UTC)
  val localeTag: String,
  val acceptLanguages: List<String>,
  val webglVendor: String,
  val webglRenderer: String,
  val canvasSeed: Int,
) {
  fun summaryLabel(): String =
    "$deviceModel • Chrome/$chromeMajor • ${screenWidth}x${screenHeight} • $timeZoneId"
}

object BrowserFingerprintManager {
  private val rng = SecureRandom()

  private data class DeviceSpec(
    val model: String,
    val androidVer: String,
    val buildId: String,
    val w: Int,
    val h: Int,
    val dpr: Float,
    val cores: Int,
    val ramGb: Int,
    val glVendor: String,
    val glRenderer: String,
  )

  private data class LocaleTzSpec(
    val timeZoneId: String,
    val offsetMinutes: Int, // UTC-5 -> 300, UTC+6 -> -360
    val localeTag: String,
    val languages: List<String>,
  )

  private val deviceSpecs =
    listOf(
      DeviceSpec("SM-S921B", "14", "UP1A.231005.007", 360, 780, 3.0f, 8, 8, "Samsung", "Samsung Xclipse 940"),
      DeviceSpec("SM-S918B", "14", "UP1A.231005.007", 384, 832, 3.0f, 8, 12, "Qualcomm", "Adreno (TM) 740"),
      DeviceSpec("SM-A556E", "14", "UP1A.231005.007", 360, 800, 3.0f, 8, 8, "ARM", "Mali-G68 MP5"),
      DeviceSpec("SM-A546E", "14", "UP1A.231005.007", 360, 800, 3.0f, 8, 6, "ARM", "Mali-G68"),
      DeviceSpec("Pixel 9", "15", "AP3A.241005.015", 412, 924, 2.625f, 8, 12, "ARM", "Mali-G715 MC7"),
      DeviceSpec("Pixel 8", "14", "UQ1A.240205.004", 412, 915, 2.625f, 8, 8, "ARM", "Mali-G715 MC7"),
      DeviceSpec("Pixel 7a", "14", "UQ1A.240105.002", 412, 915, 2.625f, 8, 8, "ARM", "Mali-G710 MP7"),
      DeviceSpec("23127PN0CG", "14", "UKQ1.231003.002", 393, 873, 3.0f, 8, 12, "Qualcomm", "Adreno (TM) 750"),
      DeviceSpec("2210132G", "13", "TKQ1.220905.001", 393, 873, 3.0f, 8, 8, "Qualcomm", "Adreno (TM) 740"),
      DeviceSpec("CPH2581", "14", "UKQ1.230924.001", 412, 915, 3.0f, 8, 12, "Qualcomm", "Adreno (TM) 750"),
      DeviceSpec("CPH2449", "13", "TP1A.220905.001", 384, 854, 2.8125f, 8, 8, "Qualcomm", "Adreno (TM) 740"),
      DeviceSpec("V2324A", "14", "UP1A.231005.007", 400, 888, 3.0f, 8, 12, "ARM", "Immortalis-G720 MC12"),
      DeviceSpec("RMX3851", "14", "UKQ1.230924.001", 390, 844, 3.0f, 8, 8, "Qualcomm", "Adreno (TM) 735"),
      DeviceSpec("M2102J20SG", "13", "RKQ1.200826.002", 393, 873, 2.75f, 8, 6, "Qualcomm", "Adreno (TM) 640"),
      DeviceSpec("moto g84 5G", "14", "U1TCS34.22", 384, 854, 2.625f, 8, 8, "Qualcomm", "Adreno (TM) 619"),
    )

  private val chromeVersions =
    listOf(
      131 to "131.0.6778.200",
      132 to "132.0.6834.163",
      133 to "133.0.6943.137",
      134 to "134.0.6998.135",
    )

  private val countryTimezones: Map<String, List<LocaleTzSpec>> =
    mapOf(
      "US" to listOf(
        LocaleTzSpec("America/New_York", 240, "en-US", listOf("en-US", "en")),
        LocaleTzSpec("America/Chicago", 300, "en-US", listOf("en-US", "en")),
        LocaleTzSpec("America/Denver", 360, "en-US", listOf("en-US", "en")),
        LocaleTzSpec("America/Los_Angeles", 420, "en-US", listOf("en-US", "en")),
        LocaleTzSpec("America/Phoenix", 420, "en-US", listOf("en-US", "en")),
      ),
      "BD" to listOf(LocaleTzSpec("Asia/Dhaka", -360, "en-US", listOf("en-US", "en", "bn-BD"))),
      "CA" to listOf(
        LocaleTzSpec("America/Toronto", 240, "en-CA", listOf("en-CA", "en-US", "en")),
        LocaleTzSpec("America/Vancouver", 420, "en-CA", listOf("en-CA", "en-US", "en")),
      ),
      "GB" to listOf(LocaleTzSpec("Europe/London", -60, "en-GB", listOf("en-GB", "en-US", "en"))),
      "IN" to listOf(LocaleTzSpec("Asia/Kolkata", -330, "en-IN", listOf("en-IN", "en-US", "en"))),
      "PK" to listOf(LocaleTzSpec("Asia/Karachi", -300, "en-PK", listOf("en-PK", "en-US", "en"))),
      "NP" to listOf(LocaleTzSpec("Asia/Kathmandu", -345, "en-US", listOf("en-US", "en"))),
      "LK" to listOf(LocaleTzSpec("Asia/Colombo", -330, "en-US", listOf("en-US", "en"))),
      "JP" to listOf(LocaleTzSpec("Asia/Tokyo", -540, "en-US", listOf("en-US", "en", "ja-JP"))),
      "SG" to listOf(LocaleTzSpec("Asia/Singapore", -480, "en-SG", listOf("en-SG", "en-US", "en"))),
      "MY" to listOf(LocaleTzSpec("Asia/Kuala_Lumpur", -480, "en-MY", listOf("en-MY", "en-US", "en"))),
      "ID" to listOf(LocaleTzSpec("Asia/Jakarta", -420, "en-US", listOf("en-US", "en", "id-ID"))),
      "TH" to listOf(LocaleTzSpec("Asia/Bangkok", -420, "en-US", listOf("en-US", "en", "th-TH"))),
      "VN" to listOf(LocaleTzSpec("Asia/Ho_Chi_Minh", -420, "en-US", listOf("en-US", "en", "vi-VN"))),
      "PH" to listOf(LocaleTzSpec("Asia/Manila", -480, "en-PH", listOf("en-PH", "en-US", "en"))),
      "KR" to listOf(LocaleTzSpec("Asia/Seoul", -540, "en-US", listOf("en-US", "en", "ko-KR"))),
      "CN" to listOf(LocaleTzSpec("Asia/Shanghai", -480, "en-US", listOf("en-US", "en", "zh-CN"))),
      "AU" to listOf(
        LocaleTzSpec("Australia/Sydney", -600, "en-AU", listOf("en-AU", "en-US", "en")),
        LocaleTzSpec("Australia/Melbourne", -600, "en-AU", listOf("en-AU", "en-US", "en")),
      ),
      "DE" to listOf(LocaleTzSpec("Europe/Berlin", -120, "en-US", listOf("en-US", "en", "de-DE"))),
      "FR" to listOf(LocaleTzSpec("Europe/Paris", -120, "en-US", listOf("en-US", "en", "fr-FR"))),
      "IT" to listOf(LocaleTzSpec("Europe/Rome", -120, "en-US", listOf("en-US", "en", "it-IT"))),
      "ES" to listOf(LocaleTzSpec("Europe/Madrid", -120, "en-US", listOf("en-US", "en", "es-ES"))),
      "BR" to listOf(LocaleTzSpec("America/Sao_Paulo", 180, "en-US", listOf("en-US", "en", "pt-BR"))),
      "RU" to listOf(LocaleTzSpec("Europe/Moscow", -180, "en-US", listOf("en-US", "en", "ru-RU"))),
    )

  fun generateProfile(countryCode: String = "US"): DeviceFingerprintProfile {
    val dev = deviceSpecs[rng.nextInt(deviceSpecs.size)]
    val (major, fullVer) = chromeVersions[rng.nextInt(chromeVersions.size)]
    val cc = countryCode.trim().uppercase(Locale.US).ifBlank { "US" }
    val tzPool = countryTimezones[cc] ?: countryTimezones.getValue("US")
    val tzSpec = tzPool[rng.nextInt(tzPool.size)]

    // Subtle per-account height jitter (+/- 0..16 dp) & unique canvas seed
    val hJitter = rng.nextInt(17) - 8
    val screenW = dev.w
    val screenH = (dev.h + hJitter).coerceAtLeast(720)
    val canvasSeed = (rng.nextInt(899_999_999) + 100_000_000)

    val ua =
      "Mozilla/5.0 (Linux; Android ${dev.androidVer}; ${dev.model} Build/${dev.buildId}) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$fullVer Mobile Safari/537.36"

    val pid = "fp_" + Integer.toHexString(rng.nextInt()).padStart(8, '0')
    return DeviceFingerprintProfile(
      profileId = pid,
      userAgent = ua,
      deviceModel = dev.model,
      androidVersion = dev.androidVer,
      chromeMajor = major,
      screenWidth = screenW,
      screenHeight = screenH,
      devicePixelRatio = dev.dpr,
      hardwareConcurrency = dev.cores,
      deviceMemoryGb = dev.ramGb,
      timeZoneId = tzSpec.timeZoneId,
      timezoneOffsetMinutes = tzSpec.offsetMinutes,
      localeTag = tzSpec.localeTag,
      acceptLanguages = tzSpec.languages,
      webglVendor = dev.glVendor,
      webglRenderer = dev.glRenderer,
      canvasSeed = canvasSeed,
    )
  }

  fun buildDocumentStartFingerprintJs(profile: DeviceFingerprintProfile): String {
    val langsJson = org.json.JSONArray(profile.acceptLanguages).toString()
    return """
      (function() {
        try {
          if (window.__metaFpAppliedId === ${JSONObject.quote(profile.profileId)}) return;
          window.__metaFpAppliedId = ${JSONObject.quote(profile.profileId)};

          var def = function(obj, prop, getter) {
            try {
              if (!obj) return;
              Object.defineProperty(obj, prop, {
                get: getter,
                configurable: true,
                enumerable: true
              });
            } catch(_) {}
          };

          var navProto = typeof Navigator !== 'undefined' ? Navigator.prototype : navigator;
          def(navProto, 'webdriver', function() { return false; });
          def(navProto, 'userAgent', function() { return ${JSONObject.quote(profile.userAgent)}; });
          def(navProto, 'appVersion', function() { return ${JSONObject.quote(profile.userAgent.removePrefix("Mozilla/"))}; });
          def(navProto, 'platform', function() { return 'Linux armv81'; });
          def(navProto, 'hardwareConcurrency', function() { return ${profile.hardwareConcurrency}; });
          def(navProto, 'deviceMemory', function() { return ${profile.deviceMemoryGb}; });
          def(navProto, 'language', function() { return ${JSONObject.quote(profile.localeTag)}; });
          def(navProto, 'languages', function() { return $langsJson; });

          try {
            var fakeBrands = [
              { brand: 'Chromium', version: '${profile.chromeMajor}' },
              { brand: 'Google Chrome', version: '${profile.chromeMajor}' },
              { brand: 'Not:A-Brand', version: '24' }
            ];
            var uad = {
              brands: fakeBrands,
              mobile: true,
              platform: 'Android',
              getHighEntropyValues: function(hints) {
                var out = {
                  brands: fakeBrands,
                  fullVersionList: fakeBrands,
                  mobile: true,
                  model: ${JSONObject.quote(profile.deviceModel)},
                  platform: 'Android',
                  platformVersion: '${profile.androidVersion}.0.0',
                  architecture: 'arm',
                  bitness: '64',
                  uaFullVersion: '${profile.chromeMajor}.0.0.0'
                };
                return Promise.resolve(out);
              },
              toJSON: function() {
                return { brands: fakeBrands, mobile: true, platform: 'Android' };
              }
            };
            def(navProto, 'userAgentData', function() { return uad; });
          } catch(_) {}

          // Coherent screen & viewport metrics
          var scrProto = typeof Screen !== 'undefined' ? Screen.prototype : window.screen;
          var sw = ${profile.screenWidth};
          var sh = ${profile.screenHeight};
          def(scrProto, 'width', function() { return sw; });
          def(scrProto, 'height', function() { return sh; });
          def(scrProto, 'availWidth', function() { return sw; });
          def(scrProto, 'availHeight', function() { return sh - 24; });
          def(scrProto, 'colorDepth', function() { return 24; });
          def(scrProto, 'pixelDepth', function() { return 24; });
          def(window, 'devicePixelRatio', function() { return ${profile.devicePixelRatio}; });

          // Coherent timezone spoofing (offset + Intl)
          var tzName = ${JSONObject.quote(profile.timeZoneId)};
          var tzOffset = ${profile.timezoneOffsetMinutes};
          try {
            Date.prototype.getTimezoneOffset = function() { return tzOffset; };
          } catch(_) {}
          try {
            if (typeof Intl !== 'undefined' && Intl.DateTimeFormat && Intl.DateTimeFormat.prototype) {
              var origResolved = Intl.DateTimeFormat.prototype.resolvedOptions;
              Intl.DateTimeFormat.prototype.resolvedOptions = function() {
                var res = origResolved.apply(this, arguments);
                try {
                  if (res && typeof res === 'object') {
                    res.timeZone = tzName;
                    res.locale = ${JSONObject.quote(profile.localeTag)};
                  }
                } catch(_) {}
                return res;
              };
            }
          } catch(_) {}

          // Deterministic subtle Canvas noise per profile (keeps OCR/CAPTCHA legibility intact)
          var seed = ${profile.canvasSeed};
          var jitterChannel = function(val, idx) {
            var delta = (((seed >> (idx % 16)) & 1) === 0) ? 1 : -1;
            var next = val + delta;
            return next < 0 ? 0 : (next > 255 ? 255 : next);
          };
          var applySubtleCanvasNoise = function(canvas) {
            try {
              if (!canvas || canvas.width < 16 || canvas.height < 16) return;
              if (canvas.__metaFpPatched === seed) return;
              var ctx = canvas.getContext && canvas.getContext('2d');
              if (!ctx || typeof ctx.getImageData !== 'function' || typeof ctx.putImageData !== 'function') return;
              var sampleW = Math.min(8, canvas.width);
              var sampleH = Math.min(8, canvas.height);
              var sx = Math.abs(seed) % Math.max(1, canvas.width - sampleW);
              var sy = Math.abs(seed >> 4) % Math.max(1, canvas.height - sampleH);
              var imgData = ctx.getImageData(sx, sy, sampleW, sampleH);
              var d = imgData.data;
              if (d && d.length >= 16) {
                d[0] = jitterChannel(d[0], 1);
                d[5] = jitterChannel(d[5], 3);
                d[10] = jitterChannel(d[10], 5);
                ctx.putImageData(imgData, sx, sy);
              }
              canvas.__metaFpPatched = seed;
            } catch(_) {}
          };
          if (typeof HTMLCanvasElement !== 'undefined' && HTMLCanvasElement.prototype) {
            var origToDataURL = HTMLCanvasElement.prototype.toDataURL;
            HTMLCanvasElement.prototype.toDataURL = function() {
              applySubtleCanvasNoise(this);
              return origToDataURL.apply(this, arguments);
            };
            if (HTMLCanvasElement.prototype.toBlob) {
              var origToBlob = HTMLCanvasElement.prototype.toBlob;
              HTMLCanvasElement.prototype.toBlob = function() {
                applySubtleCanvasNoise(this);
                return origToBlob.apply(this, arguments);
              };
            }
          }

          // WebGL Vendor/Renderer randomization
          var glVendor = ${JSONObject.quote(profile.webglVendor)};
          var glRenderer = ${JSONObject.quote(profile.webglRenderer)};
          var patchWebGL = function(proto) {
            if (!proto || !proto.getParameter) return;
            var origGetParam = proto.getParameter;
            proto.getParameter = function(param) {
              if (param === 37445 || param === 7936) return glVendor;
              if (param === 37446 || param === 7937) return glRenderer;
              return origGetParam.apply(this, arguments);
            };
          };
          if (typeof WebGLRenderingContext !== 'undefined') patchWebGL(WebGLRenderingContext.prototype);
          if (typeof WebGL2RenderingContext !== 'undefined') patchWebGL(WebGL2RenderingContext.prototype);

          // WebRTC local/STUN IP-leak guard
          try {
            var wrapRtc = function(CtorName) {
              var OrigRtc = window[CtorName];
              if (typeof OrigRtc !== 'function') return;
              window[CtorName] = function(cfg, constraints) {
                var safeCfg = cfg ? Object.assign({}, cfg) : {};
                safeCfg.iceTransportPolicy = 'relay';
                return new OrigRtc(safeCfg, constraints);
              };
              window[CtorName].prototype = OrigRtc.prototype;
            };
            wrapRtc('RTCPeerConnection');
            wrapRtc('webkitRTCPeerConnection');
          } catch(_) {}
        } catch(_) {}
      })();
    """.trimIndent()
  }
}
