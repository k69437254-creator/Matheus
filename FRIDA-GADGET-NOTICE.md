# Frida Gadget bundled with Matheus

Matheus bundles the official Android Frida Gadget release **16.7.19** for `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`. The upstream release is available at <https://github.com/frida/frida/releases/tag/16.7.19>. This version is pinned because Frida 17 no longer bundles the Java language bridge; the project requires that bridge for its in-process Android script API.

The Gadget shared objects are official, unmodified release assets. Their SHA-256 values are recorded in `app/src/main/assets/frida/gadget-manifest.json` and are verified at runtime before the app copies or loads a Gadget. The Frida license text and exception are in `FRIDA-COPYING`.

The native bridge loads Gadget only from Matheus' private `filesDir` after validating the path and ABI. The supported use in this implementation is instrumentation of **Matheus itself**. It does not inject into, patch, re-sign, or bypass Android's sandbox for another app. An authorized third-party target still needs a Gadget integrated into an APK the user may modify, or a separately authorized rooted test device and compatible backend. No live physical-device test is claimed unless explicitly reported from such a device.

Frida upstream project and release: <https://github.com/frida/frida> / <https://frida.re/docs/gadget/>.
