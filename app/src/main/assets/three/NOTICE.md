# Three.js (bundled locally, no runtime CDN)

- Library: Three.js **0.180.0** (MIT, see `LICENSE` in this folder)
- Official source (jsDelivr mirror of the npm `three` package):
  - https://cdn.jsdelivr.net/npm/three@0.180.0/build/three.module.min.js
  - https://cdn.jsdelivr.net/npm/three@0.180.0/build/three.core.min.js
  - https://cdn.jsdelivr.net/npm/three@0.180.0/LICENSE
- Downloaded 2026-12-20 and verified by SHA-256:
  - `three.module.min.js` — `e2b5ee6bccd38fd6d8a2428546b83c5f2426d84b152ef82be8055556e3b40eb6`
  - `three.core.min.js` — `61ba0df005b05991361d040d8ff670e1aadfd0ce7aeebd1fdb0725957a8957de`
  - `LICENSE` — `bfe119ea4fd413f5f7ca3fcd63adb0c4a073ed39daa2fe7d3e6b769e21272601`
- `three.module.min.js` imports `./three.core.min.js` (relative), so both
  files must stay side by side. They are served to the scene WebView only
  through a whitelisted `shouldInterceptRequest` handler under a virtual
  local origin; the app never fetches Three.js at runtime.
