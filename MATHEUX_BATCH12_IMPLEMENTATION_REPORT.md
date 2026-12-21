# Matheux Batch 12 — Implementation Report

Base: `05f82e8` on `feature/frida-termux-bridge-20261216` (PR #3).
Additive/surgical only: agent ids/handles, memory, relationships, keys,
conversations and core functions preserved. Old agent names stay as
@aliases.

## 1. «تفعيل الوكلاء» crash — root cause and fix
The activation wizard was a vertically scrolling `fillMaxSize` column
mounted as an item inside the providers `LazyColumn`. Compose measures
LazyColumn items with infinite max height, so the nested scrollable
throws a measurement exception — the app hung/crashed/exited on tap
(0 of 11 linked). Fix: wizard is now `fillMaxWidth` only (the parent
LazyColumn scrolls), its WebView branch has a bounded height
(560.dp), availability refresh errors are caught with an honest,
recoverable Arabic message, and a regression test asserts no nested
vertical scroll returns.

## 2. Key sharing with fair quota
`KeySharing.kt` (`KeyShareScheduler`): agents without their own key
borrow saved keys; per-agent request/token quotas in a rolling
window, anti-monopoly share cap, Aram-explicit > leader > normal >
background priority, concurrency limits, 429 cooldown with backoff,
least-loaded slot choice, own key preferred. `ProviderWorkshopRunner`
acquires a lease per reply (identity/personality/memory stay the
agent's own), records usage, cools down on 429, releases always.
Availability: an agent who can work via a shared key is `ready`
(green dot = real capability) with an honest status line naming the
donor provider — never the key. Fairness tests in `KeySharingTest`.

## 3. Clickable cards, no fake links, scroll preservation
Rich-card options are real buttons (approve/reject, show tools,
confirm authorized scope, cancel, open the agent's live computer).
`FakeLinkGuard` strips invented links/routes (`matheus.app/…`,
`matheus.workspace/…`, `[route.…]`) from agent text and cards before
display; official links survive. `ChatScrollLogic`: while Aram reads
above, arrivals never drag him down or to the start; a badge counts
new messages and jumps to the bottom on tap; auto-scroll only when
already at the bottom or Aram sent the message. Applied in the
workshop and Matheux chat; logic tests in `ChatScrollFakeLinkTest`.

## 4. Five girls, six boys
Matheux (leader), Kratos, Michael, Noah, Marcus, Julian;
Seraphina (was Ethan, id `openai`), Aurelia (was Dylan, id `xai`),
Rose, Ishtar, Celestine (was Lucas, id `sambanova`). Arabic address
names, distinct portraits/personas/flirt boundaries; old names remain
@aliases; ids/handles/memory/keys untouched.

## 5. Matheux leadership
`LeaderControl`: leader (or Aram) mutes an agent ≥1 minute with a
mandatory announced reason; critical tasks block a mute unless a
valid cover is named; unmute by Aram instantly, by the leader, or by
a real team vote (strict majority, one vote each, live vote card
with real counts); session start/pause/resume/end. Wired into the
engine (`mutedAgentIds`), agent directives (`mute`/`unmute`/
`voteUnmute`/`session`), chat announcements, and an Aram unmute chip.
Login cards/browser tabs with auto-resume already existed and remain.

## 6. Swipe direction + Aram reactions
Swipe-to-reply is now right-only everywhere (shared `ChatSwipe`).
Long-press an agent message → emoji picker; Aram's reaction is saved
on the message, shown as «آرام», and enters agent context.

## 7. Voice notes and explanation images
Agents can send real voice notes (`voice=true` directive): bubble
player with play/pause, waveform, duration, transcript, per-agent
TTS pitch. `image=true` generates a real local PNG from real
discussion/plan data, zoomable in chat. No fake images, no excess.

## 8. Feelings, humour, flirting
Five distinct female personas with individual boundaries (welcoming /
open-to-bond / declines-with-wit, one sharp enough to scold),
persisted relationships/emotions, respectful non-explicit flirting
that never overrides work.

## 9. Aram's explicit task executes immediately
System prompts now order immediate real execution of Aram's explicit
task even outside the app's usual scope, with tools/computers/
internet/linked accounts; only login, external-write permission, or
unknowable information may be requested — via a clear card, then
auto-resume. Honesty/safety bounds remain (no login/CAPTCHA bypass,
active probing only for a confirmed authorized scope).

## 10. Private chats
`PrivateChatStore` + UI: an agent can open a private chat with Aram
or a colleague (idea / harassment complaint / annoying style /
necessity), natural conversation with real provider replies, close
and return to the group. Private list, arrival notification,
privacy enforced in logic (no group publication without both
consents; anonymous summary only), leader/Aram intervention in
complaints, anti-spam limits (complaints exempt).

## 11. Smart key intake
One paste field on the providers page. `SmartKeyIntake` detects the
provider from key format (AIza/sk-ant-/sk-or-/gsk_/xai-/nvapi-/sk-…),
verifies with a light official test, tries candidate models, picks
the best working model, fetches the live model list, and saves the
key encrypted only after success — with a clear Arabic report
(works / credit / invalid / rate limit). The key is never displayed
or saved on failure. No provider flooding: format-matched candidates
first, light test before model trials.

## 12. Header icons, chat luxury, shared computers
The three workshop header icons (settings/members/bell) are removed;
their functions live in group info (tap the group header), including
the status-notice mute. Chat keeps its luxurious styling with the
new badge/chips/cards. Agent computer screen gains a real shared
session: a colleague joins the owner's workspace with a lock file
and an audit log (`shared-session.log`, who/when), live desktop
showing real work and tools, sensitive writes still permission-gated.

## Honest limits
- No local JDK/Gradle in this environment: verification is CI
  (build + emulator-instrumentation) plus unit tests; live behaviour
  on Aram's arm64 phone with his real keys/accounts still needs his
  test (wizard crash fix, key sharing fairness under real quotas,
  smart-key detection per provider, voice notes, private chats,
  mute/vote, shared computer session).
- TTS voice distinction is pitch/rate per agent on the device voice,
  not distinct recorded voices.
- Vote casting uses recorded relationships/temperament as each
  agent's real recorded stance; it is not a separate LLM call per
  voter.
- ARTEX remains not integrated (unchanged from previous batch).

## Additions 13–15 (sent during execution)

13. **Literal card confirm.** Rich cards carry a structured
    `CardAction` (+ `actionArg`): confirm authorized scope & start
    scan, open account tab, grant permission, start plan execution,
    show tools, cancel work. Pressing confirm executes that real app
    function immediately (scope is recorded in app state and the
    scan/plan starts through real tools; account tab opens the
    official login WebView with auto-resume; permission is recorded
    and work resumes) and reports the result — never just closing a
    card. `matheus.workshop/…` fake links and `[route.…]` tokens are
    stripped from displayed text.
14. **Leader auto-mute.** Matheux mutes an annoying agent himself
    when it repeats its mistake (3 recorded offenses/hour → 5-minute
    mute with announced reason), in addition to explicit leader mute
    directives. Aram lifts any mute instantly from the mute chip.
15. **Multi-key pool per provider.** E.g. 10 Gemini keys: encrypted
    storage under distinct keyIds, labels/state without revealing
    keys, add/delete in the providers page, smart intake adds to the
    pool instead of overwriting, fair rotation across keys+agents via
    the scheduler, automatic failover to the next key on
    limit/credit/429. Tests cover pool slots, rotation, failover,
    literal card action, and leader auto-mute/Aram unmute.
