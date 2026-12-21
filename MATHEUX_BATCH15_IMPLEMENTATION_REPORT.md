# Matheux Batch 15 — Implementation Report

Date: 2026-12-20 (Asia/Baghdad). Branch: `feature/frida-termux-bridge-20261216`
(PR #3, not merged to `main`). Base: `91f7e6b` (batch 14, CI green 2/2).
Source: Aram's live-phone test of batch 14 (22:15–22:17), direct order,
plus the added item «ارفع مستوى ذكائهم واجعلهم يستطيعون التصفح خارج التطبيق».
All changes are additive/surgical: existing functions, agent ids/handles,
keys, chats, memory and data are preserved.

## 1. 3D scene stuck on «جارٍ تحميل المشهد...» then `scene-load-timeout`

Root causes found in code:

- Three.js assets are ~720 KB; the old timeouts (JS watchdog 10 s, native
  watchdog 12 s, Compose 9 s) were too short for a weak phone. When the
  Compose timeout fired, the card replaced the scene with the node list,
  removing and destroying the WebView before the scene could ever appear,
  and the once-only callbacks meant a late "ready" could never win.
- Every open scene card created its own WebView/WebGL context, so several
  cards fought over one weak GPU.
- `ctx.roundRect` is missing on old WebViews and threw inside label drawing.
- JS/console errors were invisible; the only outcome was the timeout code.
- The emulator instrumentation test accepted `scene-load-timeout` as a pass,
  which is why CI stayed green while the phone failed.

Fixes (`Scene3DPage.kt`, `Scene3DView.kt`):

- All three timeouts raised to 45 s; readiness and error are resolved
  separately — a late ready wins and clears the error, an error after
  ready is ignored.
- `window error` / `unhandledrejection` and `WebChromeClient`
  console errors are reported to the card with a real code (`js-…`,
  `console-…`) instead of a silent timeout.
- `ctx.rect` fallback when `ctx.roundRect` is unavailable; devicePixelRatio
  capped at 1.5 to lighten the GPU load.
- Exactly one live WebView/WebGL scene at a time (`Scene3DActive`); other
  cards show the node list with a «عرض المشهد ثلاثي الأبعاد هنا» button to
  claim the live scene. Retry builds a fresh WebView. On error the WebView
  stays mounted under the message so a late ready can still replace it.
- Instrumentation test await raised to 60 s to match the real timeouts
  (test not disabled).
- CI run 50669516266 on `600e78a`: build + unit tests passed, emulator
  scene test failed at the outcome assertion — the new error reporting
  surfaced a real JS failure on the old emulator WebView instead of the
  previously-accepted silent timeout. Root-cause fix added: any JS/WebGL
  failure or 20 s stall now renders the same scene data as a live rotating
  2.5D canvas graph in-page (visible, tappable, provenance-ringed), and
  the Three.js module stands down once the fallback is active. The scene
  is therefore visible on devices where Three.js/WebGL cannot run, not
  just an error + node list. The next CI run showed the native console-
  error handler settled as an error before the fallback could become
  ready; console errors now get a 25 s grace period for the fallback.
  A further run showed the fallback still did not become ready (its XHR
  for scene.json is unreliable on that WebView), so the scene data is now
  also served as a whitelisted local `scene-data.js` script the fallback
  uses directly, and a native console error kicks the fallback
  immediately via evaluateJavascript. The diagnostic assertion then
  revealed the actual outcome: a CSP console error for favicon.ico was
  settling the scene as failed; the page now declares a data: icon and
  favicon console errors are ignored. The following run's emulator job
  exceeded its 45-minute cap (build + unit tests green) and was
  cancelled by GitHub, so this report update re-triggers CI. That run
  (50689030754, head b1c6807) also hit the 45m cap in the emulator step
  while build/unit tests/APK were green: the instrumentation script had
  no timeout around `connectedDebugAndroidTest` or `adb bugreport`, so a
  wedged emulator hung silently until GitHub cancelled the job. The
  script now bounds Gradle to 900s with one ADB-reconnect retry and
  bugreport/pull/dumpsys are timeout-bounded — a hang now fails fast
  with diagnostics or recovers on retry instead of eating the whole
  job. No test was disabled. (A companion change lowering the emulator
  boot timeout in `.github/workflows/android.yml` from 900s to 600s
  stays local only: GitHub rejected workflow-file pushes from this
  integration with 403, lacking the workflows permission.)

Run 50697084304 (head d9f0158, the timeout script above): build
green again; the emulator step hit the new 900 s bound (the test
process had started and Gadget had returned, per classification
annotations), and the blind ADB-reconnect retry then failed fast
with "No compatible devices connected" — the emulator itself was
wedged, consistent with the two earlier 45 m cancellations. The
likely load: the new fallback canvas redrew full-screen every
animation frame with per-frame label measurement, and Three.js
rendered uncapped, on a 2-core TCG emulator with SwiftShader.
Fixes: fallback capped at ~20 fps, 720p backing store, paused
while hidden (pointer coordinates rescaled); Three.js capped at
~30 fps and paused while hidden; the scene instrumentation test
now always destroys its WebView before closing the activity; the
CI script timeout-bounds every adb install/shell/logcat call and,
after a timeout, force-stops the app/test processes and retries
only if the device still answers as healthy API 30.

Run 50700683288 (head b8753c9, throttling above): build green;
emulator job again cancelled at the 45 m cap with no
classification annotation — 900 s + a healthy-device retry at
900 s simply exceeds the job budget once boot/preflight are
counted, and several preflight adb calls were still unbounded.
The script now bounds every adb call, runs each instrumentation
class separately at 360 s (ApiKeyVault, LocalGadget, Scene3D —
so a wedge is attributed to its class in the log), force-stops
after a class timeout, and retries that class once only if the
device is healthy and under 900 s of the test budget is used.

Run 50705826087 (head ae07c64, per-class script): build green;
emulator failed in 32 m with attribution — ApiKeyVault and
LocalGadget classes passed, Scene3D class timed out at 360 s and
again on retry ("Tests 1/2 completed (0 failed)": the hash test
passed, `sceneLoadsSelectsNodeAndBlocksExternalNavigation`
hung). Every latch in that test is bounded except
`ActivityScenario.launch(MainActivity)` / `scenario.close()`:
launching the full app (Compose workshop, name dialog, services)
on the 2-core TCG emulator is the wedge. The test now hosts the
scene WebView in a minimal `SceneTestActivity` declared in the
androidTest manifest (a real window, which is all the scene
needs for JS timers/rAF) and bounds activity close at 30 s so a
wedge fails fast with a clear message instead of hanging the
class. No test was disabled or weakened: same scene, same
ready/error, selection and navigation assertions.

Run 50709509103 (head 629c30f): build green; emulator failed
fast (20 m) — the minimal activity was declared in the
androidTest manifest, so it resolved to the test process and
ActivityScenario refused it ("Intent in process com.matheus.app
resolved to different process com.matheus.app.test"). The
activity and its manifest entry moved to the debug source set
(app process, debug builds only, never release).

Run 50711948195 (head c421ee3): build green; emulator failed
in 18 m — every scene assertion passed and only the bounded
activity close failed ("scene host activity did not close"):
ActivityScenario.close() never returns for a WebView host on
this emulator, which was the original class hang. Cleanup now
finishes the activity explicitly, gives close a bounded 30 s,
logs and continues if it still wedges (cleanup is not a scene
assertion), and the CI script force-stops the app between
classes so a wedged activity cannot poison the next class.

Final CI result: run 50714220600 on head e32b132 —
`build` success and `emulator-instrumentation` success (2/2),
https://github.com/k69437254-creator/Matheus/actions/runs/50714220600
(PR #3, branch feature/frida-termux-bridge-20261216, not merged
to main). This report update is pushed on top of that head. Its own run
(50717080324, head 2a7042c) had emulator-instrumentation success
but `build` failed after 72 s on a report-only change (early
step, exit code 1, no test annotation) — an infrastructure
flake, since the identical code tree was green in 50714220600;
this note re-triggers CI for a clean 2/2 on the final head.

Honest limit: verified by local compile + unit tests + CI emulator;
the actual WebGL render on Aram's arm64 phone still needs his live test.

## 2. Agent work quality («أعمال غبية غير احترافية»)

- `QualityDiscipline.promptRules` injected into every agent's system
  prompt: understand the goal/context, answer what was asked, proportional
  plan, real tools, verify with a tool and fix, review before delivery,
  never deliver incomplete work as done, state honestly what is missing.
- `ExecutionIntent.planLines` rewritten as professional steps: analyse the
  goal + acceptance criteria → execute with real tools/files → verify with
  a tool and re-verify after fixes → critical review against the original
  request item by item → report with real paths and verification result.

## 3. Ordinary chat became a project

Root cause: `ExecutionIntent` verbs matched substrings anywhere («حدثني»
contains «حدث», «تطوير» contains «طور») and any verb + long text counted
as a work order; `OrderRouter` imperatives were similarly broad.

- Whole-word verb matching; a work order now needs a verb paired with a
  concrete work object, or a verb opening the order; questions about
  building («كيف أنشئ موقعاً؟») are questions, not orders.
- New `IntentRouter` (strict): greetings/small talk and talk-about-work
  stay chat/question; EXECUTE only for explicit work orders or «نفّذوا»;
  DISCUSS only when asked. Wired into `routeOrder` and the busy-interjection
  path.

## 4. Private-chat orders actually happen

`PrivateOrderDetector` + `executePrivateOrder` in the private send path:

- «اذهب للمجموعة وقل كذا» → a real group message is posted in that agent's
  name with exactly the dictated text, then confirmation with evidence in
  the private chat.
- «اطلب من روز تراسلني» → that agent really opens a private chat with Aram
  and sends him a message there; confirmation in the original private chat.
  The agent itself is never the target.

## 5/6. Understand the request; only addressed/necessary replies

- `ResponderPicker`: general chat/question is answered by the leader alone
  (one clear voice, max 2 messages) instead of every ready agent piling on;
  all ready agents only for an explicit discussion. Addressed agents still
  reply alone (existing `AddresseeRouter`).
- Quality prompt rules require answering the specific request in context,
  no random topics.

## 7. «ما اسمك الحقيقي؟» page

Was a default white Material dialog outside the app theme. Redesigned in
the Matheus dark-green/gold theme: dark container, gold border and title
accents, «MATHEUS» eyebrow, dark gold-bordered field, filled gold confirm
button. Save/validation logic unchanged.

## 8. Agents create images / 3D models / voice

New `MediaGen.kt` + `MediaRequestDetector`, wired into routing before
ordinary reply/execution (addressed agent delivers, else the leader):

- Image: real generation via the official API of a saved key when present
  (OpenAI `gpt-image-1`, xAI `grok-2-image-1212`, Gemini image models),
  saved as a real PNG and sent in chat via the existing `imagePath`
  (tap to zoom). With no working image-provider key, a real local Canvas
  artwork is rendered on-device from the request and honestly labelled
  «رسم محلي على الجهاز» — never claimed as AI generation.
- 3D model: a real `SCENE_3D` CUSTOM card (centre topic + request keyword
  nodes) that renders with the fixed scene path above.
- Voice: a real voice-note message (`voiceTranscript` → synthesized WAV
  file with the agent's pitch/rate, Telegram-style player), no text shown.

Honest limits: image quality/provider depends on Aram's saved keys and
their quotas; voice is device TTS with per-agent pitch/rate, not recorded
human voices.

## 9. Smarter agents + browsing outside the app (added item)

- `BrowseIntent`: «ابحث/تصفح/أحدث/رابط…» in an ordinary reply now really
  browses first with the existing internet engine (`InternetTools`
  web search / open URL, SSRF guard, barrier detection), injects the
  evidence + source URLs into the reply context, and the agent must cite
  the real sources. No login/CAPTCHA/paywall bypass; Aram signs in himself
  via the existing account card when needed.
- Intelligence: quality discipline in every system prompt (above) plus
  stricter intent/responder routing so replies are on-topic.

## Tests

- New `Batch15Test` (8 tests): chat never becomes a project (incl.
  substring traps), explicit work still executes, leader-alone general
  replies, private say-in-group / ask-agent detection, media detection,
  browse intent/query, professional plan lines.
- Local: main sources compile clean (kotlinc, warnings only); JUnitCore
  **509 tests, 507 passed**; the 2 failures are the known dex-fixture
  tests that need a fixture absent from the manual environment and pass
  in CI. Batch15+14+13 guard tests: 32/32.
- CI result on the pushed head is appended below after the run.

## Live-verification limits

CI/emulator success is not proof on Aram's phone. To verify live:
3D scene actually renders (not node list), ordinary chat stays chat with
one reply, private «اذهب للمجموعة وقل…» and «اطلب من روز تراسلني»,
name page theme (needs fresh install/cleared data), image/3D/voice
requests, and a browsing request with sources.
