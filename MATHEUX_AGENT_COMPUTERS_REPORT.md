# Matheux Agent Computers — Implementation Report

Base: `feature/frida-termux-bridge-20261216` at `2606da6` (CI build +
emulator-instrumentation successful). Pushed back to the same Frida branch,
updating PR #3. No new branch, no merge to `main`.

## 1. A real computer per agent (`ai/computer/AgentComputer.kt`)
Each of the 11 workshop agents owns a persistent isolated workspace
`filesDir/agent-computers/<agentId>/{workspace,projects,logs,memory}` with
strict canonical path checks (absolute/`..`/escaping-symlink rejected).
Terminal is real: `ProcessBuilder("/system/bin/sh","-c",…)` inside the
agent's workspace, line-by-line live streaming, timeout with forcible
kill, 256K output cap with continued draining, clean environment, closed
stdin, redacted command log. File tools: list/read/write/append/edit/
search/delete inside the workspace only, plus workspace analysis. Every
action publishes a `ComputerEvent` on `AgentActivityBus`
(USING_COMPUTER/TASK_DONE/NEEDS_PERMISSION/QUESTION/IDLE/COMMAND/FILE_OP/
ERROR) that the UI renders live. A documented command guard blocks
system-destructive commands (recursive rm on `/`/`~`/`$HOME`/outside the
sandbox, mkfs, dd/shred to devices, reboot, su/sudo, mount, fork bomb…)
while allowing the real Android shell inside the workspace.
Honest limit: this is the Android toybox shell with app privileges — not
root, not a container, not full Linux; isolation is path + policy, not
kernel isolation. For a full machine there is the remote option below.

## 2. Remote real computer over SSH (`ai/computer/RemoteComputer.kt`)
Optional user-configured SSH computer (JSch 0.2.21): host/port/user with
password or private key (+passphrase), stored AES-256-GCM encrypted with
an AndroidKeyStore key, never logged or printed. Real exec channel with
live streaming, timeout, output cap, the same destructive-command guard,
and activity events under the agent's name. Host-key TOFU: first
fingerprint is pinned; a changed fingerprint stops execution and raises
a permission warning. `test()` runs a real echo round-trip.

## 3. Long memory that learns (`ai/computer/AgentMemory.kt`, `AgentProfiles.kt`)
Per-agent persistent JSONL memory: events, facts, lessons, skills,
mistakes (error + cause + fix + future rule), post-task reflection
(success/failure + lesson), and evolving metrics (tasks, success rate,
experience points/levels/titles). Relevant recall (word match + phrase +
importance + kind + recency) is injected into each agent's prompt
together with a deep per-agent profile (sub-specialties, thinking style,
work rules, strengths/weaknesses, computer habits) — distinct
personalities and styles for all 11 agents. Secrets are redacted before
writing (sk-/ghp_/AKIA/AIza/Bearer/JWT/PEM/password=… patterns); memory
is viewable and clearable in the agent's computer screen. Compaction at
6,000 entries keeps the most important/recent.

## 4. Huge shared workshop, parallel without conflicts (`ai/workshop/WorkshopProjects.kt`)
Shared projects under `filesDir/workshop-projects/<id>/` with a task
board. A coordinator agent decomposes the goal into subtasks (JSON;
deterministic fallback when no key/unreadable plan), distributed by
specialty match + least load. Independent ready tasks run truly in
parallel (`async(Dispatchers.IO)`, semaphore 6), then a parallel review
wave by a different agent (rejection re-runs up to max attempts), then
the coordinator merges into `REPORT.md` and runs `shared/run_tests.sh`/
`check.sh` if present, after permission. No conflicts: atomic task
claiming with leases + heartbeats + expiry recovery, each agent writes
only in `agents/<id>/` (reading peers allowed, writing there blocked by
canonical path checks), `shared/` under an exclusive file lock with
lease. Each agent works through a bounded JSON tool loop on its own
computer (write/read/list/search/delete, run_command, web_search,
ask_user, request_permission, remember, github_*, finish); after every
task it reflects into its memory, and failures record mistakes.
Workshop discussion prompts now include profile + recalled memory, and
«نفّذ» with keyed agents runs this parallel project; without keys, real
local commands still run directly and nothing is faked.

## 5. External accounts (`ai/workshop/GitHubAgent.kt`, `PermissionGate.kt`)
GitHub is real REST: PAT stored encrypted (AndroidKeyStore AES-GCM),
account verification (`GET /user`), repo listing, file/tree reading,
branch creation, multi-file commits (Git Data API, no force), Contents
API commits, and pull requests. OAuth device flow is implemented for a
user-supplied `client_id` from his own OAuth app (device code + polling
with pending/slow_down handling, token stored encrypted); without a
client_id the app says plainly that PAT is the path. Tokens live only in
the Authorization header, are redacted from request dumps and errors.
Every sensitive write (GitHub branch/commit/PR, file deletion,
dangerous command, verification script) goes through `PermissionGate`:
the agent stops, a NEEDS_PERMISSION/QUESTION card appears, execution
waits for the user's approve/deny/answer (10-minute timeout = deny).
Websites: an in-app WebView where Aram signs in himself (GitHub etc.);
cookies persist so the session stays, passwords are never stored by the
app, and no login/CAPTCHA/paywall is bypassed. Agents also keep working
outside the app via the existing internet tools.

## 6. Live UI (`ui/AgentComputerScreen.kt`, `ui/WorkshopScreen.kt`)
Above the workshop chat: a live status strip from `AgentActivityBus` —
agent tabs with avatar/name/pulse, «فلان يستعمل الكمبيوتر» pinned while
running until it ends, «أنجز/يطرح سؤالاً/تعثّر» as temporary pop-ups
(7s), permission requests staying until answered. Tapping any tab/card
opens that agent's live computer screen: streaming terminal (manual
commands run for real with live output; agent actions stream as events),
file browser + code editor with save, tasks/action log, memory with
metrics and clear, sign-in browser, and accounts (GitHub PAT/client_id,
SSH remote) with real connection tests. Stop/approve/deny/answer from
the screen. Updates come from StateFlows, not fake animation.

## Tests
New JVM tests: AgentComputerTest (16: path safety, command guard,
full computer on a temp dir with real `/bin/sh`, timeout kill, activity
bus, secret redaction, recall ranking, reflection/metrics/levels,
profiles for all agents, SSH secret never printed) and
WorkshopProjectsTest (22: atomic claiming/dependencies/lease expiry,
file locks, distribution, fallback planning, codec/store, permission
gate approve/deny/timeout/question, GitHub request building with token
redaction, GitHub client against a fake transport incl. device flow,
true parallel execution timing, tool loop writing a real file).
CI (build + emulator-instrumentation) is the compile/test authority.

## Honest limits / needs Aram
- On-device shell is Android toybox with app privileges, not full
  Linux/root; the SSH remote computer is the full-machine path and needs
  his server + credentials entered in Accounts.
- Agents need provider keys (Settings) to think/work; without them the
  app reports honestly and only local commands run.
- GitHub needs his PAT (repo scope) or his own OAuth app client_id;
  every external write still asks his permission in-app.
- Agent terminal output streams as activity events; manual terminal
  commands stream line-by-line. WebView cookies are app-wide, not
  per-agent. Same agent may hold two parallel tasks of one project
  (safe via file locks; shares its computer/memory).
- Not yet verified live on Aram's phone with real keys/accounts.

## 7. Aram's follow-up fixes (same push)
- Workshop chat redesigned like WhatsApp/the assistant chat: compact group
  header (group avatar, honest status line, round gold buttons, stop while
  busy), clean bubbles with Aram on one side and each agent opposite in
  its own colour with name/avatar, swipe-to-reply with quote (also in the
  assistant chat), quick actions (ناقشوا/نفّذوا/معلومات المجموعة/
  كمبيوترات الوكلاء), paperclip + microphone + green send composer.
  No agent list in the chat; members live in group info (tap the header)
  with honest readiness, model, and computer/memory entry per member.
  Live computer-status chips stay compact above the chat.
- Provider fixes verified against official docs (2026-12-20): Groq's
  llama-3.3-70b-versatile/llama-3.1-8b-instant were deprecated
  2026-08-16 (the 404 in Aram's screenshot) — defaults are now
  openai/gpt-oss-120b/20b + qwen3.8-27b, saved dead models migrate with
  a notice, and model-not-found (404/410/…) tries the next fallback.
  SambaNova's Meta-Llama-3.3-70B-Instruct was deprecated 2026-11-17
  (410); current models wired. OpenRouter/NVIDIA endpoints verified;
  connection test is now a real small completion (OpenRouter /models is
  public and proved nothing), errors classified in Arabic (bad key /
  model missing / rate limit / credit / server / network), and
  «جاهز» is shown only after a real successful test for that key+model
  — otherwise «مفتاح محفوظ لم يُختبر».
- Real discussion on request: Arabic discussion intent («ناقشوا…»)
  launches multi-round debate among keyed agents who read, answer and
  correct each other (rotating order, @tag restricts participants,
  honest single/no-agent states, coordinator summary, «فلان يكتب
  الآن» in the header, stop button).
- Self-repair inside the assistant chat: «أصلح المشكلة/شخّص التطبيق»
  gathers real diagnostics (providers/Gadget/permissions/cache/errors),
  applies verified safe fixes (model/provider switch after real test,
  corrupt-settings reset with backup, cache clear, service restart,
  stuck Gadget marker), and for code problems with GitHub linked
  prepares a validated patch proposal; on Aram's explicit order +
  permission it branches, commits, opens a PR, follows CI, and guides
  APK download/install. No claim of patching the installed APK itself.
