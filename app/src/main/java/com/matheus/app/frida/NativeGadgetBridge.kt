package com.matheus.app.frida

/** JNI boundary for loading the bundled Gadget in Matheus' own process only. Never throws. */
class NativeGadgetBridge private constructor() {
    companion object {
        @Volatile private var loadError: String? = null
        @Volatile private var loaded = false

        private fun ensureLoaded(): String? {
            if (loaded) return null
            synchronized(this) {
                if (loaded) return null
                loadError?.let { return it }
                return try {
                    System.loadLibrary("matheus_native")
                    loaded = true
                    null
                } catch (t: Throwable) {
                    val message = "تعذر تحميل مكتبة الجسر الأصلية matheus_native: ${t.message ?: t.javaClass.simpleName}"
                    loadError = message
                    message
                }
            }
        }

        /** Returns null only when dlopen succeeds; otherwise returns the native linker error. */
        @JvmStatic
        fun loadGadget(libraryPath: String, allowedDirectory: String): String? =
            ensureLoaded() ?: runCatching { nativeLoadGadget(libraryPath, allowedDirectory) }
                .getOrElse { "فشل استدعاء JNI لتحميل Gadget: ${it.message ?: it.javaClass.simpleName}" }

        @JvmStatic
        fun nativeAbi(): String {
            if (ensureLoaded() != null) return "unknown"
            return runCatching { nativeAbiImpl() }.getOrDefault("unknown")
        }

        @JvmStatic private external fun nativeLoadGadget(libraryPath: String, allowedDirectory: String): String?
        @JvmStatic private external fun nativeAbiImpl(): String
    }
}
