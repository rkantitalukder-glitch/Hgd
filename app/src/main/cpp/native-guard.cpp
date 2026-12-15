#include <jni.h>
#include <string>
#include <fstream>
#include <sstream>
#include <sys/stat.h>
#include <unistd.h>

namespace {

bool fileExists(const char* path) {
    struct stat st {};
    return stat(path, &st) == 0;
}

bool containsCaseInsensitive(const std::string& haystack, const std::string& needle) {
    if (needle.empty() || haystack.size() < needle.size()) return false;
    for (size_t i = 0; i <= haystack.size() - needle.size(); ++i) {
        bool match = true;
        for (size_t j = 0; j < needle.size(); ++j) {
            char a = haystack[i + j];
            char b = needle[j];
            if (a >= 'A' && a <= 'Z') a = static_cast<char>(a + 32);
            if (b >= 'A' && b <= 'Z') b = static_cast<char>(b + 32);
            if (a != b) {
                match = false;
                break;
            }
        }
        if (match) return true;
    }
    return false;
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_security_NativeSecurityBridge_nativeHasTracerPid(JNIEnv*, jobject) {
    std::ifstream status("/proc/self/status");
    if (!status.is_open()) return JNI_FALSE;
    std::string line;
    while (std::getline(status, line)) {
        if (line.rfind("TracerPid:", 0) == 0) {
            std::istringstream iss(line.substr(10));
            int pid = 0;
            iss >> pid;
            return pid > 0 ? JNI_TRUE : JNI_FALSE;
        }
    }
    return JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_security_NativeSecurityBridge_nativeHasRootOrHookArtifacts(JNIEnv*, jobject) {
    static const char* kSensitivePaths[] = {
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/vendor/bin/su",
        "/su/bin/su",
        "/data/local/su",
        "/data/local/bin/su",
        "/data/local/xbin/su",
        "/sbin/.magisk",
        "/data/adb/magisk",
        "/system/app/Superuser.apk",
    };
    for (const char* path : kSensitivePaths) {
        if (fileExists(path)) return JNI_TRUE;
    }

    std::ifstream maps("/proc/self/maps");
    if (maps.is_open()) {
        std::string line;
        while (std::getline(maps, line)) {
            if (containsCaseInsensitive(line, "frida") ||
                containsCaseInsensitive(line, "lsposed") ||
                containsCaseInsensitive(line, "xposed") ||
                containsCaseInsensitive(line, "substrate")) {
                return JNI_TRUE;
            }
        }
    }
    return JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_security_NativeSecurityBridge_nativeNormalizeSeed(
    JNIEnv* env,
    jobject,
    jstring input
) {
    if (input == nullptr) {
        return env->NewStringUTF("");
    }
    const char* raw = env->GetStringUTFChars(input, nullptr);
    if (raw == nullptr) {
        return env->NewStringUTF("");
    }
    std::string val(raw);
    env->ReleaseStringUTFChars(input, raw);
    for (char& ch : val) {
        if (ch >= 'a' && ch <= 'z') {
            ch = static_cast<char>(ch - 32);
        }
    }
    return env->NewStringUTF(val.c_str());
}
