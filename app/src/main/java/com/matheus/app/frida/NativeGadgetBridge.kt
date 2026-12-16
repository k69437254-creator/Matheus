package com.matheus.app.frida

/** JNI boundary for loading the bundled Gadget in Matheus' own process only. */
class NativeGadgetBridge private constructor() {
    companion object {
    init { System.loadLibrary("matheus_native") }

    /** Returns null only when dlopen succeeds; otherwise returns the native linker error. */
    @JvmStatic external fun loadGadget(libraryPath: String, allowedDirectory: String): String?
    @JvmStatic external fun nativeAbi(): String
    }
}
