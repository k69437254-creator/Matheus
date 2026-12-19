# Matheux Agent + Frida Tools — Implementation Report

Base: `feature/frida-termux-bridge-20261216` at `ac15365034615f62e0b1638f2bfdc42c0f2971f8`
(last successful commit; GitHub Actions run 50495975615, `build` and
`emulator-instrumentation` both successful). Work was pushed back to the same
Frida branch, updating PR #3. No new branch/PR, no merge.

## Gadget crash root cause

Pressing «تحميل وتشغيل Gadget» loaded Frida Gadget (native code) into the
**main UI process** via `dlopen`. Every clean failure path already returned a
message (`dlerror` → `SCRIPT_FAILED`), and the Java crash guard only sees
Java exceptions. A full app exit therefore means a fatal native signal
(SIGABRT/SIGSEGV) inside Gadget initialization or its Java bridge on the
user's arm64 device — a class of failure no in-process try/catch can survive.
CI success does not cover this: the emulator is x86_64/API 30/AOSP/debug,
the device is arm64/OEM/release. Contributing design issue: the Gadget copy
is loaded from writable `filesDir` (needed for its adjacent config), which
modern SELinux/W^X policies restrict; and the pinned Gadget 16.7.19 is only
4 KiB `PT_LOAD`-aligned (verified locally), so 16 KiB-page devices can abort
in the linker.

Fixes:
- Gadget now runs in a separate `:gadget` process (`GadgetHostService`).
  A native abort kills only that disposable process; the main app stays
  alive, detects the missing result + loading marker, and reports a native
  Gadget crash with diagnostics instead of exiting.
- Preflight refuses cleanly when ELF load alignment < device page size,
  before any `dlopen`, with an explicit message.
- Copied library gets owner read+execute; script/config writes are atomic
  with fsync; the shared `events.jsonl` append is file-locked across
  processes; diagnostics include page size, alignment, and pid.
- Trade-off, stated honestly: scripts now see the `:gadget` process, not
  the Compose UI process. Self-check/events work; hooking Matheus UI
  classes from the local Gadget no longer does.

## What was implemented (by requested item)

1. No repeated self-introduction: system prompt forbids it; deterministic
   `AssistantTextCleaner` strips templated intros without deleting content.
2. Full assistant text: output limit raised to 8192 tokens with automatic
   continuation rounds on provider truncation; response/message/evidence
   `take(64_000)`/`take(2_000)` clipping removed; storage cap raised;
   bubbles are selectable and never ellipsized; tool outcomes list all items.
3. Gadget crash: process isolation + alignment preflight (above).
4. Raven avatar supplied by Aram in chat header and assistant bubbles
   (compact Base64 asset, circular crop).
5. Emoji reactions on user messages (`ReactionEngine`), persisted with the
   message; explicit requests («ضع قلب») take priority.
6. Background: foreground service (`dataSync`), heads-up phone
   notifications with full BigText, animated in-app banner, optional
   overlay banner only with `SYSTEM_ALERT_WINDOW` grant; POST_NOTIFICATIONS
   requested; OEM battery limits stated in Settings.
7. Autonomous agent flow: `AgentIntentPlanner` asks exactly what the goal
   is when injection target/goal is ambiguous, then requires authorization
   confirmation, then executes with real tools (evidence hooks, network/
   crypto scripts, isolated Gadget) and reports real results/blockers.
8. Frida screen reorganized into clear sections (status → setup → script/
   library → events; server/targets separate tab), events render latest
   100 with full log preserved in diagnostics.
9. Developer identity: any phrasing of "who developed you" → `Aram Aoyal`,
   deterministically before any provider call.
10. Attachments: pick images/files, private copy, SHA-256, metadata,
    text/ZIP/HAR extraction, on-device ML Kit OCR for screenshots;
    OCR keywords are searched against lab-app evidence for
    "find/inject this place" requests. No cloud upload by this layer.
11. Smarter assistant: intent planning, long history context, memory
    summary in system prompt, tool routing, verification-oriented outcomes.
12. Chat style: send chirp, WhatsApp-like animated typing dots, dark
    crow-flock/moon/mist background drawn in code.
13. Long-term user memory: explicit preferences only, no secrets, stored
    locally, relevant recall, inspect (`ذاكرتك`) and clear (`امسح الذاكرة`)
    controls in chat and Settings.
14. Ten real authorized security tools (`SecurityTools.catalog()`):
    manifest permissions/components, fingerprints, JWT decode, link/API
    extraction, security headers/cookies/CORS, TLS evaluation, DNS
    records, HAR/API inventory, ELF/ABI, encoding/entropy/redacted secret
    candidates — each with description, limits, authorization flag, and
    rendered findings/evidence/confidence/remediation. Linked to the
    assistant via «أدوات الأمن» and website/attachment flows.
15. App translation (`AppTranslator`): extracts translatable strings
    (strings.xml/JSON/XML/text + DEX strings for reference), builds a
    translation bundle/checklist, applies translations, re-signs through
    existing `ApkEditor` with an authorized key. Honest limits:
    `resources.arsc` binary is not rewritten by this path (compiled apps
    need a source rebuild with `values-<locale>`), and keeping the
    original signature is impossible without the original private key.
16. Tools are real local implementations with explanations; no untrusted
    binaries added, no fabricated results.
17. Website tool: existing `WebsiteInspector` (APIs from HTML/JS/source
    maps, TLS, headers) now also renders header/cookie/CORS and TLS
    defensive findings with evidence and remediation. No exploitation.

## Constraints that remain true

- Injecting another app still needs a verified backend (authorized root +
  frida-server, or Gadget in an owned build); Android sandbox limits are
  reported, not bypassed.
- Overlay banners need the user's explicit system grant; background work
  can still be stopped by OEM battery policies.
- OCR is Latin-script ML Kit; Arabic screenshot text may OCR poorly, and
  the assistant says so instead of inventing words.
- Translation of compiled `resources.arsc` requires rebuilding from source.

## Verification

See the PR/branch CI for `testDebugUnitTest`, `assembleDebug`, and the
emulator instrumentation job. Local results are recorded in the delivery
report for this change.
