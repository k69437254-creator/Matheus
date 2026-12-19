# Frida Gadget bundled with Matheus

Matheus bundles the official Android Frida Gadget release **17.32.1** for `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`. The upstream release is available at <https://github.com/frida/frida/releases/tag/17.32.1>. The 64-bit builds are 16 KiB-page aligned (`PT_LOAD` `p_align` 0x4000); the previous 16.7.19 builds were 4 KiB-aligned and that release line is end-of-life.

Frida 17 no longer bundles the Java language bridge in its runtime, so Matheus also bundles **frida-java-bridge 7.1.0** (LGPL-2.0 WITH WxWindows-exception-3.1), compiled with `frida-compile -S -c -B iife` into `libfrida-java-bridge.script.so` beside each Gadget. It is loaded lazily, only when a script first accesses the `Java` global; the `Matheus.emit` event sink does not use it.

The Gadget shared objects are official, unmodified release assets. Their SHA-256 values (extracted `.so` and `.so.xz` archive) are recorded in `app/src/main/assets/frida/gadget-manifest.json` and are verified at runtime before Gadget is loaded. The Frida license text and exception are in `FRIDA-COPYING`.

Each ABI directory also contains `libfrida-gadget.config.so`: the documented Gadget configuration file (plain JSON; the `lib*.so` name is what makes Android extract it beside Gadget). It selects the Script interaction pointing at the writable agent script in Matheus' private storage (`/data/user/0/com.matheus.app/files/frida/local-gadget/agent.js`, `on_change: reload`, `teardown: minimal`).

The native bridge loads Gadget from the read-only APK native library directory (`nativeLibraryDir`) after validating the path, ABI, pinned SHA-256, ELF alignment against the device page size, and that the library file is not writable by the app process. A private copy in `filesDir` is only a fallback for secondary users whose script path cannot match the bundled config, and that copy is made read-only+executable before loading. The supported use in this implementation is instrumentation of **Matheus itself** in its isolated `:gadget` process. It does not inject into, patch, re-sign, or bypass Android's sandbox for another app. An authorized third-party target still needs a Gadget integrated into an APK the user may modify, or a separately authorized rooted test device and compatible backend. No live physical-device test is claimed unless explicitly reported from such a device.

Frida upstream project and release: <https://github.com/frida/frida> / <https://frida.re/docs/gadget/>.
