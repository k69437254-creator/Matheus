#include <jni.h>
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <fcntl.h>
#include <limits.h>
#include <mutex>
#include <string>
#include <sys/stat.h>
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

// Best-effort durable stage marker. If the process dies natively inside
// dlopen/Gadget's constructor, the main process reads this file to learn
// exactly how far the load got instead of guessing.
void write_stage(const std::string& stage_file, const std::string& stage,
                 const std::string& detail) {
    if (stage_file.empty()) return;
    const int fd = open(stage_file.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (fd < 0) return;
    const std::string line = stage + "\n" + detail + "\n";
    const ssize_t written = write(fd, line.data(), line.size());
    (void)written;
    fsync(fd);
    close(fd);
}

std::string basename_of(const std::string& path) {
    const size_t slash = path.find_last_of('/');
    return slash == std::string::npos ? path : path.substr(slash + 1);
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_matheus_app_frida_NativeGadgetBridge_nativeLoadGadget(
        JNIEnv* env, jclass, jstring library_path, jstring allowed_directory,
        jstring stage_file_path) {
    const std::string requested = to_utf8(env, library_path);
    const std::string allowed = canonical(to_utf8(env, allowed_directory));
    const std::string stage_file = to_utf8(env, stage_file_path);
    if (requested.empty() || allowed.empty()) {
        write_stage(stage_file, "native:rejected", "empty library path or allowed directory");
        return java_string(env, "Gadget path or application directory is unavailable");
    }

    const std::string resolved = canonical(requested);
    const std::string prefix = allowed.back() == '/' ? allowed : allowed + '/';
    if (resolved.empty() || resolved.compare(0, prefix.size(), prefix) != 0) {
        write_stage(stage_file, "native:rejected",
                    "library outside allowed directory: requested=" + requested +
                        " resolved=" + resolved + " allowed=" + allowed);
        return java_string(env, "Refusing to load a library outside the allowed Matheus directory: " + requested);
    }
    if (basename_of(resolved) != "libfrida-gadget.so") {
        write_stage(stage_file, "native:rejected", "unexpected library name: " + resolved);
        return java_string(env, "Unexpected native library name: " + resolved);
    }

    // W^X hygiene, enforced cleanly instead of crashing: never dlopen a
    // library this process can write. The embedded Gadget lives in the
    // read-only nativeLibraryDir; the private-copy fallback is chmodded
    // read-only+executable by the runtime before it gets here.
    struct stat st {};
    if (stat(resolved.c_str(), &st) != 0) {
        const std::string error = std::string("stat failed for ") + resolved + ": " + std::strerror(errno);
        write_stage(stage_file, "native:rejected", error);
        return java_string(env, error);
    }
    if (access(resolved.c_str(), W_OK) == 0) {
        const std::string error =
            "Refusing to dlopen a writable Gadget copy (W^X): " + resolved +
            " must be read-only+executable or loaded from nativeLibraryDir";
        write_stage(stage_file, "native:rejected-writable", error);
        return java_string(env, error);
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_gadget_handle != nullptr) {
        if (g_loaded_path == resolved) {
            write_stage(stage_file, "native:already-loaded", resolved);
            return nullptr;
        }
        write_stage(stage_file, "native:rejected",
                    "different Gadget already loaded: loaded=" + g_loaded_path + " requested=" + resolved);
        return java_string(env, "A different Gadget is already loaded (" + g_loaded_path +
                                    "); restart Matheus to change it");
    }

    // RTLD_NOW: resolve every symbol up front so a missing symbol is a clean
    // dlerror here, not a lazy-binding crash later inside Gadget. Gadget's
    // constructor (config load + script interaction start) runs inside
    // dlopen, so the stage markers bracket exactly that window.
    write_stage(stage_file, "native:before-dlopen",
                "path=" + resolved + " size=" + std::to_string(static_cast<long long>(st.st_size)) +
                    " mode=" + std::to_string(static_cast<int>(st.st_mode & 0777)));
    dlerror();
    void* handle = dlopen(resolved.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (handle == nullptr) {
        const char* error = dlerror();
        const std::string message = std::string("dlopen failed for ") + resolved + ": " +
                                    (error == nullptr ? "no dlerror diagnostic" : error);
        write_stage(stage_file, "native:dlopen-failed", message);
        return java_string(env, message);
    }
    g_gadget_handle = handle;
    g_loaded_path = resolved;
    write_stage(stage_file, "native:after-dlopen", "path=" + resolved);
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
