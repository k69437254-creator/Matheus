#include <jni.h>
#include <cstdlib>
#include <dlfcn.h>
#include <limits.h>
#include <mutex>
#include <string>
#include <unistd.h>

namespace {
std::mutex g_mutex;
void* g_gadget_handle = nullptr;
std::string g_loaded_path;

std::string to_utf8(JNIEnv* env, jstring value) {
    if (value == nullptr) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

std::string canonical(const std::string& path) {
    char resolved[PATH_MAX] = {0};
    if (realpath(path.c_str(), resolved) == nullptr) return {};
    return std::string(resolved);
}

jstring java_string(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_matheus_app_frida_NativeGadgetBridge_nativeLoadGadget(
        JNIEnv* env, jclass, jstring library_path, jstring allowed_directory) {
    const std::string requested = to_utf8(env, library_path);
    const std::string allowed = canonical(to_utf8(env, allowed_directory));
    if (requested.empty() || allowed.empty()) {
        return java_string(env, "Gadget path or application directory is unavailable");
    }

    const std::string resolved = canonical(requested);
    const std::string prefix = allowed.back() == '/' ? allowed : allowed + '/';
    if (resolved.empty() || resolved.compare(0, prefix.size(), prefix) != 0) {
        return java_string(env, "Refusing to load a library outside Matheus private storage");
    }
    if (resolved.find("/libfrida-gadget.so") == std::string::npos) {
        return java_string(env, "Unexpected native library name");
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_gadget_handle != nullptr) {
        return g_loaded_path == resolved ? nullptr : java_string(env, "A different Gadget is already loaded; restart Matheus to change it");
    }
    dlerror();
    void* handle = dlopen(resolved.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (handle == nullptr) {
        const char* error = dlerror();
        return java_string(env, error == nullptr ? "dlopen failed without diagnostic" : error);
    }
    g_gadget_handle = handle;
    g_loaded_path = resolved;
    return nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_matheus_app_frida_NativeGadgetBridge_nativeAbiImpl(JNIEnv* env, jclass) {
#if defined(__aarch64__)
    return java_string(env, "arm64-v8a");
#elif defined(__arm__)
    return java_string(env, "armeabi-v7a");
#elif defined(__x86_64__)
    return java_string(env, "x86_64");
#elif defined(__i386__)
    return java_string(env, "x86");
#else
    return java_string(env, "unknown");
#endif
}
