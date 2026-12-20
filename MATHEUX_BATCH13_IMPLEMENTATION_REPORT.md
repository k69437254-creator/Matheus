# Matheux Batch 13 — Implementation Report (items 1–10)

Base: `5ecdcb3` on `feature/frida-termux-bridge-20261216` (PR #3, not merged to `main`).
Aram approved processing/building/testing/pushing despite the system security
alert, with the constraint: do not break existing app/agent functions.
All changes are additive/surgical; agentId/handles/keys/conversations/memory
are preserved.

## Items

1. **Three.js in workshop messages** — new `SCENE_3D` rich card
   (`RichCards.kt`, `WorkshopUi.kt`, `Scene3D.kt`, `Scene3DPage.kt`,
   `Scene3DView.kt`). Collapsed by default inside the existing bubble,
   expandable in place (draft/reading position kept), rotate/pinch-zoom/
   node selection with info/evidence panel and transitions to the agent's
   live computer / card action. Real data only: `kind=WORKSHOP` scenes are
   built by the app from actual availability (11 agents, key/connection/
   model state), per-agent computers, and real plan/report/file/progress
   cards already in the chat — marked VERIFIED; `kind=CUSTOM` is strict
   validated JSON (≤60 nodes/≤120 links, text limits, unknown fields/HTML/
   dangling or self links/duplicate ids/fake agentIds rejected, provenance
   forced to AGENT). No raw HTML/JS from agents; restricted WebView
   (no file/content access, all navigation blocked, `shouldInterceptRequest`
   whitelist of 6 local paths under a virtual origin, CSP `default-src
   'none'`, 3-function JS bridge: node select/ready/error — no system
   commands from the scene). Three.js **0.180.0** bundled locally in
   `app/src/main/assets/three/` from the official npm `three` package via
   jsDelivr, SHA-256 verified and documented in `NOTICE.md`
   (`three.module.min.js` e2b5ee6b…, `three.core.min.js` 61ba0df0…, MIT
   LICENSE included). No CDN/internet/Termux/Linux at use time. Old
   messages/cards keep working; node-list fallback when WebGL/scene load
   fails or times out; one WebView per scene fingerprint, destroyed on
   collapse/exit. Instrumentation test
   `Scene3DWebViewInstrumentationTest` runs on the CI emulator.
2. **Connectors in Settings** (`ai/connectors/`: `Connectors.kt`,
   `ConnectorStore.kt`, `ConnectorTools.kt`, `ConnectorsUi.kt`) — search,
   available/connected tabs, featured + categories (productivity/comms/
   finance/dev/social/commerce), 43 official connectors (GitHub, Gmail,
   Calendar, Drive, Docs, Sheets, Tasks, YouTube, Outlook, Notion, Slack,
   Discord, Telegram, WhatsApp, Instagram, Facebook, X, LinkedIn, Reddit,
   Plaid, Stripe, PayPal, QuickBooks, Spotify, Dropbox, Airtable, Todoist,
   Trello, Asana, Linear, Jira, GitLab, WordPress, Shopify, HubSpot,
   Salesforce, Twilio, SendGrid, Mailchimp, Zoom, Supabase, Vercel,
   Cloudflare). Real linking via Aram's own OAuth app (access token, or
   client id/secret + refresh token with official token exchange for
   Google/Microsoft) or official PAT/key/bot token he enters himself;
   stored encrypted (Android Keystore AES-GCM; GitHub stays in the existing
   vault). Real connection test per connector against its official API;
   "connected" only after a successful test of the same credential
   fingerprint. Provider review/approval requirements (Meta/WhatsApp,
   Plaid production, LinkedIn, paid X…) are shown honestly before linking;
   no login/CAPTCHA bypass, no account passwords. 54 agent tools wired into
   the project tool loop (`WorkshopProjects.kt`): reads direct, writes go
   through the existing `PermissionGate` first; in-chat connect card via
   the existing RichCard mechanism. Plaid without a bank-item access token
   honestly asks for Plaid Link; no money-moving tools.
3. **Key from an agent's own settings** — Settings section: pick any of the
   11 agents, paste a key, it is tested against that agent's provider only,
   joins its pool (or becomes primary) and activates immediately with an
   honest status; a foreign-provider key is reported, not saved
   (`SmartKeyIntake.probeAndInstallForAgent`).
4. **Bottom menus hidden in chats** (`MainActivity.kt`) — inside Matheux /
   workshop (incl. private chats) the bottom navigation disappears, leaving
   only the conversation; system back returns home and restores it. Chat
   screens stay composed after first visit so draft/reading position
   survive leaving and returning.
5. **Distinct writing style** (`Batch13Guards.StyleGuard`) — female agents:
   feminine expressions/emoji and correct feminine forms; males: direct
   masculine style. Nobody introduces themselves by gender ("(أنثى)" etc.
   stripped by a post-generation guard, roster no longer labels gender);
   gender is inferred from the name; an agent states only its name when
   introducing itself. Prompt rules + guards + tests.
6. **Paste >10 keys in one message** (`BulkKeys.kt`, wired into workshop
   send and Settings) — extraction from messy text, per-key provider
   detection, dedupe, sequential testing (350 ms apart, cap 50), merge into
   the existing pools with fair distribution across agents, chat text always
   redacted, per-key report with no key fragment ever shown/logged.
7. **Work orders execute immediately** (`ExecutionIntent` + workshop send
   routing) — "create a website/app/…" launches the real parallel executor
   (leader plan image, distribution, tools/computers, files in shared
   project space, verification, report) instead of discussion; discussion
   only when Aram asks to discuss; questions stay questions.
8. **No nonsense / raw cards** (`RawCardSanitizer`, `ClaimGuard`) — loose
   card syntax (`card``` type: PROGRESS …`) is converted to a real card or
   removed, never rendered as chat text; concrete numbers/tests/files/
   results without a real tool result in the same task trigger one
   regeneration, then an honest admission instead of fabricated evidence.
9. **Voice conversation** (`ui/VoiceCall.kt`, workshop chip) — Arabic
   speech recognition → real provider reply in the agent's persona → TTS in
   that agent's pitch, live transcript, interrupt/mute/end, group mode
   rotating responders, turns also land in the group chat. Honest limit:
   device TTS voice with per-agent pitch/rate, not recorded voices.
10. **Solo-chat → workshop bridge** (`WorkshopBridge.kt`, wired into
    Matheux send before catalogue/internet routing) — "اذهب لورشة العمل
    الآن واطلب منهم توليد صورة رياضية" is detected, the order is appended
    to the group workshop as the leader's distribution, executed for real
    by the parallel executor, and confirmation/progress/result/evidence
    return to the original chat with an "open workshop/result" button.
    Persisted bridge record keyed by order hash: reopening the app or
    repeating the order never runs the task twice. Internal tokens
    (`[section.workshop]`, `[route.…]`) are stripped from assistant replies.

## Verification (actual)

- Local Gradle daemon is broken in this environment (`Could not receive a
  message from the daemon`, reproduced on a trivial project), so local
  verification used direct kotlinc 2.0.21 compilation of **all** main+test
  sources (139 files, clean apart from pre-existing deprecation warnings)
  and JUnitCore over every unit-test class: **486 tests, 484 passed**;
  the 2 failures are the known dex-fixture environment failures
  (`MatheusRegressionTest` fixture unavailable locally; they pass in CI).
  New tests: `Scene3DTest`, `ConnectorsTest`, `BulkKeysTest`,
  `Batch13GuardsTest`, `WorkshopBridgeTest` — all passing locally.
- CI (build + emulator-instrumentation, incl. the new Scene3D WebView
  instrumentation test) is the authority for the APK; results and artifact
  size are reported from the actual CI run on the final head.

## Honest limits / needs Aram's live test

- Not yet verified on Aram's arm64 phone with his real keys/accounts:
  Three.js WebGL rendering, connector linking/tests (at least one real
  connector), bulk-key paste under real quotas, voice call
  recognition/TTS, bridge execution end-to-end, plus Gadget/xAI from
  earlier batches. CI/emulator success is not live-device proof.
- Scene verified data is limited to what reaches the display context
  (availability + chat messages); deeper live task/tool state is not
  invented. Scene expansion is vertical inside the bubble (no fullscreen)
  to preserve draft/position. Report opening goes through the existing
  card-action path; opening the agent computer is direct.
- Connectors needing provider review/approval or a bank-item flow
  (Meta/WhatsApp, Plaid Link, LinkedIn, paid X…) cannot be "connected"
  until Aram completes those official steps; the UI says so.
- ARTEX remains not integrated (previous batch) and is not claimed.

CI note: build+unit tests green on 4224a51/8097b9b/48b82ad; emulator job failed 3x (historically flaky on this branch: ~1 success per 3-4 runs); re-running on this head.

## CI emulator failure: diagnosed and fixed (2026-12-20)

- Diagnostic annotations (3332ffd, then proper JUnit XML parsing in
  2c62aa7) identified the failing test with evidence in CI run
  50632765351: `Scene3DWebViewInstrumentationTest.
  sceneLoadsSelectsNodeAndBlocksExternalNavigation` —
  `AssertionError: scene neither ready nor errored` (6 tests,
  1 failure; Gadget test started and returned successfully).
- Root cause: `shouldOverrideUrlLoading` returned `true` for every
  URL including the scene page itself, cancelling the initial
  `loadUrl` on the emulator WebView, so neither `onReady`, the JS
  watchdog, nor `onError` could ever fire.
- Fix (84525e7, `Scene3DView.kt` only): only the exact scene page
  URL may load, all other navigation stays blocked; plus a native
  12s watchdog with settle-once callbacks reporting
  `scene-load-timeout` so the card always falls back to the node
  list even if a page never loads on an old WebView.
- Result: CI run 50635635604 on 84525e7 — `build` and
  `emulator-instrumentation` both succeeded; `Matheus-debug-apk`
  artifact 98.8 MB. This report update is pushed on top and its CI
  run is the final-head authority.
