# Matheux Batch 2 — Implementation Report

Base: `feature/frida-termux-bridge-20261216` at `836c476` (CI build +
emulator-instrumentation successful). Pushed back to the same Frida branch,
updating PR #3. No new branch, no merge to `main`.

## 1. Internet agent outside the app
Real HTTP/browser tools inside the app (`ai/internet/`): open URL, keyless
web search (DuckDuckGo HTML, then Bing), follow same-host links, read
HTML/JS and visible network references, extract public APIs from
HTML/JS/OpenAPI (JSON+YAML), download files into app storage with SHA-256,
and site analysis (headers/TLS/cookies/CORS/robots/sitemap). A multi-step
tool loop with the current AI provider plans, executes, reads observations
and continues, rendering real steps and sources; it no longer apologizes
for being confined locally. Rate/size/timeout/step limits, SSRF guard for
private hosts, barrier detection (login/CAPTCHA/paywall/403 stops and
explains, never bypasses), and deeper active checks or non-GET only for an
explicitly user-confirmed authorized scope. Limits: no JS-rendering
browser — pages are read as delivered, and "visible network requests" are
extracted from code, not live browser traffic; keyless search can be
blocked by the search provider, which is reported honestly.

## 2. Gadget native crash — root cause and fix
Aram's screenshot: the isolated `:gadget` process itself died during load
while the main app survived. Three combined causes in the old path, all
removed (details in `FRIDA_GADGET_CRASH_FIX_REPORT.md`):
1. Gadget was copied to writable `filesDir` only to sit beside its config,
   then dlopen'ed from there — restricted by W^X/SELinux on targetSdk 35.
2. Gadget 16.7.19 is 4 KiB `PT_LOAD`-aligned (verified with readelf on all
   four ABIs); 16 KiB-page devices abort in the linker.
3. The script event sink depended on the Java bridge
   (`Java.perform`/`Java.use`) inside a `:gadget` process with no Activity;
   on Frida 17 the bridge is not even bundled.
Fix: official Gadget **17.32.1** (arm64/x86_64 alignment `0x4000` verified)
loaded directly from `nativeLibraryDir` with its
`libfrida-gadget.config.so` beside it in jniLibs (documented Frida layout;
script path is absolute), `libfrida-java-bridge.script.so` (frida-java-bridge
7.1.0) loaded lazily only when a user script first touches `Java`, and
`Matheus.emit` writing JSONL natively via the Frida File API with no Java.
The native bridge refuses writable libraries, records stage markers
(before/after dlopen, dlerror verbatim) with fsync, and diagnostics carry
source/path/ABI/Android/page size/alignment. Secondary-user/work-profile
fallback uses a read+execute-only private copy with a generated config.
The gadget binaries are fetched at build time by
`tools/fetch_frida_gadget.py` (official release, archive + extracted
SHA-256 verified against `gadget-manifest.json`) because the text snapshot
push cannot carry binaries; CI runs it before tests/builds.
Verification: ELF/alignment/hashes locally, Kotlin compile of `frida/*`,
25 JVM tests, wrapper script executed in Node with a File stub emitting
both events without touching Java, C++ syntax-checked, and CI build +
emulator instrumentation. **Not yet verified on Aram's arm64 phone** —
expected: `Gadget script entered` + `self-test` events and
`SCRIPT_RUNNING`; if it fails, copied diagnostics show the load plan, last
stage and dlerror.

## 3 + 9 + 10. Home screen, tools, appearance
Luxurious organized home (gold/dark-green identity): hero, Frida /
Web/API / APK-inspection sections as cards inside Home opening their
existing screens with a clear back path, Matheux and Agents Workshop cards,
and all ten added security tools runnable directly on Home (choose tool,
enter text/URL, real run on IO, full selectable result). Bottom navigation
simplified to Home / Matheux / Agents Workshop / Settings. Menus and
spacing made consistent.

## 4. No pop-ups inside the agent chat
`AssistantPresence` tracks the current screen and foreground state;
`notifyAssistantMessage` returns immediately while the user is in the
Matheux or Workshop chat — no in-app banner, no overlay, no heads-up.
Outside the chat (or in background) notifications work as before. The
in-chat banner was removed and entering a chat clears any queued banner.

## 5. Attachment icon only
The `+` button was removed from the composer; the paperclip alone opens a
full attachment menu (images with OCR, files/documents, any type). The
new-chat header button is now a pencil icon.

## 6. Real voice talk
`SpeechRecognizer` Arabic (`ar-SA`, English retry when the language pack is
missing), partial results live in the composer, final result auto-sends
with spoken reply enabled, stop button while listening, clear Arabic
errors for missing service/permission/network/language. `RECORD_AUDIO`
permission and recognizer `<queries>` added. Optional TTS for agent
replies with a header toggle, stripping code/links and truncating long
text for speech only.

## 7. Pinned task messages
Natural discussion is untouched; a clear execution order (tool/internet/
injection/authorization confirmation) pins the task message and the task
with a 📌 progress bar above the chat, persisted across reopening, kept
during clarification/authorization waits, and unpinned on
finish/cancel/failure with the result kept.

## 8. Agent knows the whole app
Organized `AppCatalog` (23 entries: screens/sections/tools/buttons/routes)
with tolerant Arabic search; "where/how" questions are answered from the
catalog with a navigation button to the right screen, and catalog context
is injected into agent prompts.

## 11. Agents Workshop (ورشة الوكلاء)
Full-screen chat in the assistant's design containing every AI model in
the app whose key can be attached — 11 providers now: Gemini and Anthropic
Claude natively, plus OpenAI-compatible Groq, OpenAI, DeepSeek, xAI,
Mistral, Together, NVIDIA NIM, OpenRouter, SambaNova. Keys are added in
Settings (existing encrypted vault; new providers appear automatically).
Discuss with all agents at once or @tag one (with autocomplete); agents
discuss, understand and correct each other over bounded rounds, reply to
specific messages (quoted reply-to), react to each other's messages when
needed, and @tag each other. Each agent has a distinct identity, writing
style, specialty/intelligence and luxurious avatar (Gemini = Aram's raven;
others generated emblems), with strong programming/cybersecurity personas
and logical discussion. Missing keys are reported honestly with guidance
to Settings — no fabricated replies. On "نفّذ" or the execute-plan button,
the discussion becomes a plan executed with real Matheux tools and the
internet runner, with a pinned task and a real result report. Conversation
is persisted.

## Tests
New unit tests: internet routing/extraction/search/barriers/SSRF/tool
loop/scope/download hash (22), Gadget load plan/preflight/wrapper (25 with
existing Gadget tests), UI logic — notification suppression, catalog
navigation, task-pin detection, scope need, workshop execute command, home
tool runs, TTS cleanup (8). Local Kotlin compilation of all main sources
succeeded; Gradle daemon is killed in this environment, so full
build/unit/instrumentation verification is CI on the branch.

## Remaining limits
- Gadget on Aram's arm64 device still needs his test (above).
- Voice/TTS, Workshop and internet tools need a real device and real API
  keys for live verification; isolated logic is unit-tested.
- Workshop plan execution runs on "نفّذ"/button, not automatically.
- Leaving Matheux/Workshop during long work cancels the UI coroutine; the
  notification still fires if work completes outside the chat.
- Model names for some new providers may change; 404 fallbacks and the
  Settings model field cover that. Not tested with real keys.
- Home ELF tool takes hex/base64 text; no ELF file picker yet.
