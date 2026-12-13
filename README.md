# Matheus
Android security-inspection workspace for authorized APK analysis.

## Included in 0.1.0
- Android APK picker and local archive inspection.
- Package name, version, SDK targets, declared permissions, DEX entries and native library inventory.
- Dark Compose interface with Arabic navigation.
- GitHub Actions debug APK build.

## Scope and limits
This initial build does not inject into arbitrary third-party apps and does not include Frida native binaries or VPN capture. Android's application sandbox prevents a normal non-root app from injecting into another app's process. Dynamic Frida testing requires an authorized Gadget-enabled APK or a rooted test device.

## Build
The GitHub Actions workflow builds `app-debug.apk` and publishes it as an artifact.
