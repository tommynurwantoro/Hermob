# Hermes Mobile: Implementation Checklist

Tick an item only with evidence (test output, capture, screenshot). "UI renders" is not evidence. IDs in brackets are PRD acceptance IDs. V-numbers refer to `integration-contract.md` section 13.

## Phase 0: Integration spike

Done:

- [x] Inventory installed Hermes version, commit, install method
- [x] Inventory profiles, gateway topology, listeners, WSL networking, Tailscale
- [x] Study pinned source: auth, WebSocket handshake, canonical RPC, events, replay, media, voice, interactive requests
- [x] Read-only live probe on two profiles (`default`, `gamu`): handshake, `runtime.describe`, `profiles.list`, `session.list`, catalog, cross-profile refusal
- [x] Decide adapter question: no companion or adapter needed
- [x] Draft `docs/integration-contract.md`, `docs/architecture.md`, `AGENTS.md`, this checklist

Owner decisions (2026-11-26):

- [x] D1: Webapp behind Tailscale Serve approved
- [x] D2: live write tests approved, test profile `default` (one profile named, so write tests ran there only)
- [x] D3: JDK and command-line tools in WSL, Android Studio on Windows
- [x] D4: app name **Hermob**. Application ID and git setup not answered yet

Loopback write tests (evidence: `tools/phase0/captures/`, contract section 15):

- [x] V5: create session (`source: gui`) + prompt + streamed reply on `default`
- [ ] V5b: confirm by eye that a `[hermob-test]` session shows in Desktop (owner)
- [x] V6: duplicate `submission_id`, `prompt.receipt`, mid-turn disconnect and replay
- [x] V7: approval: deny, allow once, answered elsewhere, pending after reconnect
- [x] V8 (wire): image in, `MEDIA:` file out
- [x] Save sanitized captures as protocol fixtures
- [ ] V10: submit into a resumed Telegram conversation (needs a throwaway chat from the owner)

Server change:

- [x] Write `docs/server-setup-wsl.md` with steps and rollback
- [x] Enable Webapp listener (`127.0.0.1:9120`, gated), restart gateway
- [x] Telegram reconnected after the restart (4 bots, gateway log), native attach still works (probe)
- [x] Tailscale Serve up (owner). `https://<your-node>.<your-tailnet>.ts.net/api/status` answers 200 from Windows and WSL

Bearer checks, owner ran `tools/phase0/remote_verify.py` on 2026-11-26 (results in contract section 13):

- [x] V1: native PKCE sign-in with the password provider, refresh
- [x] V2: WS with a login-minted profile ticket; bad ticket is HTTP 403 on the upgrade
- [x] V3: stored session listing as a login (41 rows)
- [x] V4: multipart file upload + `file.attach staged_upload`
- [x] V8 (download): byte-exact `/api/fs/download`, other profile refused with 404
- [x] V9: speak + transcribe in mp3, AAC, ogg/Opus
- [x] Contract updated
- [x] Finding: a signed-in socket is NOT refused when a request names another profile. Isolation is the app's rule "never send `profile`", enforced in `JsonRpc.request` (contract section 11)
- [x] WS upgrade through the `ts.net` URL: confirmed from the app on the emulator (profile list loaded over it)

Gate:

- [x] Owner signed off the strategy (decisions above)
- [x] Phase 0 exit: V1 to V9 pass. Open: V10 (Telegram posting), V5b (Desktop by eye)

## Phase 1: Android foundation

- [x] WSL toolchain (JDK 21, SDK platform 37.2, build-tools 36.0.0), Gradle 9.9.2 wrapper, version catalog
- [x] Android Studio on Windows (owner). SDK at `%LOCALAPPDATA%\Android\Sdk`, AVD `Medium_Phone_API_37.0`. Build in WSL, copy the APK out, `adb install` from Windows
- [x] Modules so far: `app`, `core:model`, `core:protocol`. The rest of `architecture.md` section 3 is added when first needed
- [x] `core/model`: scope keys, typed failures
- [x] `core/protocol`: JSON-RPC frame codec, event decoder, replay batch, `MEDIA:` parser, unknown tolerance. 23 tests green, 12 of them against real gateway captures
- [ ] `core/protocol`: request builders and result DTOs for section 6 methods
- [x] App shell builds (`assembleDebug`), lint 0 errors (1 warning: no launcher icon yet). Cleartext off, backup off
- [x] Debug APK installed and launched on the Windows emulator (`Medium_Phone_API_37.0`), empty state renders, no crash in logcat (2026-11-26). Not yet on the physical phone
- [ ] Emulator can reach the `ts.net` URL (not checked, the emulator image has no curl; the app's own status probe will show it)
- [ ] Theme, navigation shell, debug/release variants
- [ ] `core/security`: Keystore credential store, backup exclusion, log redaction [SEC-01]
- [x] `core/network` (pure JVM): base URL rules, PKCE, status probe, code exchange, refresh, ticket mint, `GatewaySocket` with handshake, call correlation, heartbeat, liveness, `-32601` for server requests
- [x] MockWebServer tests (20): auth failures, rejected upgrade 403/401, no session authority, lost reply is "unknown outcome", socket loss, liveness, non-JSON status page, tokens never print
- [x] `LiveGatewayTest`: the Kotlin socket against the real gateway, read-only (handshake, `runtime.describe`, `profiles.list`, `session.list`, unknown method, ping). Opt-in via `HERMOB_LIVE_HERMES`
- [ ] Still to test: invalid TLS certificate, oversized frame [SEC-02]
- [x] Android sign-in slice written: add-gateway screen, Custom Tab + loopback listener, Keystore-encrypted token file in `noBackupFilesDir`, refresh 60 s ahead of expiry, profile list over a `default`-bound socket with the binding check, remove gateway. Manual wiring in `AppContainer`, all in the `app` module for now
- [x] On the emulator (2026-11-26): `http://` refused with its own message, unreachable host message, HTTPS status probe of the real `ts.net` gateway succeeds (Tailscale certificate trusted by the system store), the gateway's sign-in page opens in a Custom Tab
- [x] Bug found and fixed: Android froze the app while the browser tab was on top, so the loopback redirect never answered and "Sign in" on the gateway page did nothing. Fix: a `shortService` foreground service for the length of sign-in (max 170 s) plus a Custom Tabs session
- [x] End to end on the emulator (2026-11-26): browser sign-in, loopback redirect, app returns to front by itself, token exchange, live list of all 10 profiles over a `default`-bound WebSocket through the `ts.net` HTTPS address [PRO-01, CON-01 partly]. This also closes the open V2 item (WS upgrade through Tailscale Serve)
- [x] Saved sign-in survived an APK reinstall-in-place and a force-stop (connection listed on relaunch)
- [ ] Not tested yet: expired access token refresh on device, expired refresh token ("Sign in again"), remove gateway, sign-in that takes longer than 170 s, a phone without Chrome
- [ ] Not tested yet: any of this on the physical S23
- Testing rule: never dump or screenshot the browser while the sign-in page is open. A UI dump exposed the owner's password to the agent once (2026-11-26); the emulator helper now refuses to read non-Hermob windows
- Emulator note: start it with `-dns-server 100.100.100.100` or it cannot resolve `ts.net` names
- [ ] Add/test/edit/remove connection screen with distinct error states [CON-01, CON-02]
- [ ] Real server: HTTP + WS auth, profile list on device [PRO-01]
- [ ] `assembleDebug`, `test`, `lint` green at the end of the phase (green for the skeleton on 2026-11-26); README written; AGENTS commands section updated (done)

## Phase 2 to 4: status on 2026-11-27

Everything below marked "emulator" ran on the Windows emulator (`Medium_Phone_API_37.0`) against the real gateway through the `ts.net` address, profile `default`. Nothing has run on the physical S23. Automated checks at this point: 83 JVM unit tests green, `lintDebug` 0 errors, `assembleDebug` and `assembleRelease` (minified, 1.9 MB) build.

### Built and exercised

- [x] `core/chat` reducer `ChatTimeline` (pure): streaming, tool rows, approval and clarify cards, `MEDIA:` lifting, seq dedupe, snapshot rebuild, local message merge. Tests driven by the real captures, including duplicate and reversed replay
- [x] `ProfileLink`: one app-scoped socket per (gateway, profile), binding verified with `runtime.describe` before use. Reconnect lives in the link, not in a screen: backoff 1 to 30 s with jitter, paused while Android reports no network, cut short when a network appears. Emulator: connected again 4 s after the network was turned back on [CON-03]
- [x] Chat list: `live` + `stored` merged, search over titles and previews of this profile only, reload on `sessions.changed` and after a reconnect, messaging conversations marked read only [SES-01, MSG-05 search]
- [x] Open a chat, history paging ("Load older"), no forced scroll while reading older messages, "jump to latest" [SES-02 partly]
- [x] Send, streamed reply, Stop, queue hint while the agent is busy [MSG-01, MSG-03]
- [x] Markdown: headings, bold, italic, strike, lists, quotes, tables that scroll sideways, fenced code with Copy, links only for http, https and mailto, opened after a dialog shows the real address. No HTML, no remote image fetch. 12 parser tests. Emulator: a real reply with a table and a kotlin block rendered
- [x] Pending-message ledger, drafts, cached profiles, chat list and newest transcript page (Room). Emulator: draft survived a kill; offline reading with a notice; a message sent offline was delivered exactly once after a kill and relaunch [MSG-02, MSG-05, OFF-01, OFF-02 partly]
- [x] Emulator: a NEW chat whose first message was sent offline, app killed, network back, relaunch: one chat, one user row, one submission id, one reply on the gateway (`tools/phase0/probe_find.py offlinefirst`). The chat list shows a reminder card while such a message is still owed
- [x] Approval card with profile and chat on it: Deny and Allow once exercised on 2026-11-26 [AGT-02 partly]
- [x] Clarify card. Emulator: real question with two choices, answered by tapping a choice, agent continued with that answer [AGT-03 partly]
- [x] Slash commands from the live catalog. Emulator: suggestions for `/he`, `/help` output shown, `/model` refused with its own message and the text handed back [AGT-04 partly]
- [x] Rename and archive through `session.mutate` with revision retry. Emulator: rename twice, archive once (the chat left the list). Archive asks first and says it cannot be undone from the phone [SES-03]
- [x] Upload. Emulator: a text file (multipart + `file.attach`) and a png (`image.attach_bytes`) sent in one message; the agent quoted the file's first line and named the image colour [MED-01 upload]
- [x] Download. Emulator: a 15 byte text file and a 168 byte png fetched byte-exact, cached per gateway + profile + session + path; the png showed inline by itself; Open, Save, Share offered [MED-01 download, MED-04 partly]
- [x] Voice note: record (AAC), play back, transcribe on the host, text lands in the composer for review. Emulator: the round trip worked; the emulator has no real speech, so the words were noise [MED-02 partly]
- [x] Notifications: off by default. While a turn started from the phone runs, a foreground service (max 15 min, ongoing notification) keeps the socket alive. Emulator: "a reply is ready" posted with the app in the background, tapping it opened that exact chat, the service stopped by itself. No message text in any notification [NOT-01]
- [x] Settings: theme, notifications, cache size and clear, connection check (network, server version, sign-in key expiry, link state per profile), about [CON-02 partly]
- [x] Launcher icon, English and Indonesian strings (lint reports no missing translation)
- [x] Release build: minified and resource-shrunk. Signed with a throwaway key for a smoke test only: it starts, shows the empty state and the settings page, no crash. Nothing behind sign-in was exercised in the release build
- [x] Room schema version 3 exported to `app/schemas` as the baseline. Versions 1 and 2 (debug only) are wiped. No general destructive fallback any more
- [x] Unit tests added for: untrusted TLS certificate refused for REST and socket with nothing sent (3), upload/download/transcribe calls incl. size limit, wrong profile 404 and no cross-origin redirect (6), image sniffing and safe file names (3), clarify and request shapes (7) [SEC-02 partly]

### Bugs found by device testing and fixed

- Android froze the app seconds after it left the screen, so no notification could ever fire. Fixed with the foreground service above
- The app crashed when that service was stopped before Android had started it (a turn "ended" by a `session.info` that arrives before the turn starts). Fixed: only `message.complete` ends the watch, and the service is never stopped from outside before it is in the foreground
- The title of a new chat stayed "New chat". Fixed by reading it from the live list after `sessions.changed`
- The reconnect loop lived in the chat screen. Moved into the link

- A profile's permanent "Bot Chat" (the one Desktop's Bots list opens) was missing from the chat list, because the gateway hides it from every listing. Fixed with the exact-title lookup Desktop uses (contract section 17). Emulator: `animo` showed "No chats", now shows "Main chat with animo" and opens with its history
- Opening that chat crashed the app: its history has the same tool call id on two rows, and the list used the id as a unique key. Fixed in the reducer (a repeat keeps its row and gets a numbered key), with a unit test. Emulator: scrolled the `animo` chat and loaded 5 older pages, no crash

### Look and feel (2026-11-27)

- [x] One theme file (`ui/Theme.kt`): Nunito (OFL, license in `licenses/Nunito-OFL.txt`), brand teal plus sky, sun and danger tones, light and dark. Controls and cards have a solid lower edge that sinks when pressed. Letter tiles for gateways, profiles and chats. The style borrows the general traits of playful learning apps (rounded bold type, thick outlines, chunky buttons). No third-party artwork, mascot or brand colour set is used
- [x] Restyled: home, add gateway, profiles, chat list, chat (bubbles, tool rows, approval and clarify cards, status dot), message box, settings. Emulator: light and dark checked by eye on home, profiles, chat list, chat and settings
- [x] Logo, mascot and agent faces (`ui/Avatar.kt`), all drawn in code, no bundled artwork. Mascot: a rounded head with two small wings, used for the launcher icon, the notification icon, the home header and the empty home state. Agent face: 7 heads x 7 eyes x 8 colours, a default made from the profile name, changed in a picker (tap the face on the profile card or in the chat list header). Stored in `SharedPreferences` per gateway + profile, removed with the gateway, never sent anywhere
- [ ] Not checked by eye: add gateway, approval and clarify cards, voice recording row, media viewer, font scale 200 %, TalkBack

### Not done, or not proven

- [ ] Sending a message into a Bot Chat from the phone (opening and reading was checked on `animo`; write tests are approved for `default` only and its Bot Chat was left alone)

- [ ] Anything on the physical S23: Wi-Fi to mobile data, Tailscale off and on, Doze, WSL shutdown, real camera, real speech, TalkBack, rotation, font scale [UI-01, OFF-02]
- [ ] V10: posting into a Telegram conversation (skipped by the owner). Messaging chats stay read only
- [ ] V5b: a chat created on the phone seen by eye in the Desktop app, and the other direction [SES-02]
- [ ] Two chats on two profiles running at once [MSG-04, PRO-02]. Write tests are approved for `default` only, so this was not run. The design has one socket per profile and never sends a `profile` parameter
- [ ] Clarify: skip, free text and multi-select. Approval: answered on another client, expired. Slash commands of type `send` and `skill`
- [ ] Resend of an uncertain message while the app stays alive (needs a drop exactly between send and receipt)
- [ ] Camera capture and the photo picker (the file picker path was used for the image), video upload and playback, audio file playback, large files, cancel in the middle of a transfer [MED-03, MED-04]
- [ ] Token refresh and expired sign-in on device, remove gateway, sign-in slower than 170 s, a phone without Chrome
- [ ] Oversized WebSocket frame handling [SEC-02]
- [ ] Clarify fixture: there is no captured clarify frame in `tools/phase0/captures`. The clarify unit test builds its payload from the source and the live run
- [ ] Instrumented tests (DAO, migrations, UI). There are none
- [ ] Soak test (100 send/receive cycles) and performance numbers
- [ ] Signed release APK: needs the owner's keystore (`keystore.properties`, see README). License inventory
- [ ] Activity tab, "all profiles" view, local pin, per-profile mute, biometric lock, model picker (P1 or not started)
- Deviation from the PRD's suggested stack: playback uses the platform `MediaPlayer` and `VideoView` on a downloaded copy, not Media3 with the stream route. Hilt and Navigation are not used: wiring is manual in `AppContainer`, navigation is a sealed `Screen` in the view model

## Phase 5: P1

- [ ] Push decision (ntfy plugin vs FCM vs none) and implementation [NOT-02]
- [ ] Cron output delivery route [CRON-01]
- [ ] Model picker, remote search, pinning, biometric lock, Activity tab

## Home dashboard (2026-11-27)

Spec `docs/superpowers/specs/2026-11-27-home-dashboard-design.md`, plan `docs/superpowers/plans/2026-11-27-home-dashboard.md`, contract section 18.

- [x] Home is a dashboard for one gateway: plan limit card, "Needs you", agent tiles, "Continue".
- [x] Limit from `model.options {refresh: true}`: bars, percent, time to reset, age of the read. Checked on emulator with live numbers.
- [x] Agent tiles: tap opens the main chat (or the chat list when the agent has none), long press gives "All chats" and "Change face". Checked for default, animo, gamu.
- [x] Reorder with Edit and drag, saved per gateway. Checked: order kept after an app restart.
- [x] Live status from `session.active_list`: busy dot, "needs you" dot and "Needs you" row. Checked with one approval turn on `default`.
- [x] Back: chat opened from home returns home, chat opened from a chat list returns to that list, chat list returns home.
- [x] Gateways moved to Settings. The gateway page (agents, sign in again, remove) is reached from there.
- [x] Chat header has an "All chats" button.
- [ ] Not checked: two gateways and the switcher, expired sign-in shown on home, a limit at 75% and 90% (colours), "Opus week" style windows, TalkBack, the physical phone.
- [ ] Open: the limit read came back empty for most agents when many were asked at once. Now 3 at a time. If one agent uses a different Claude login and its read is empty, its limit is not shown.

## Efficiency audit (2026-11-27)

- [x] Profile sockets close when unused (`ProfileLink.Status.Idle`). Emulator: 25 open sockets on home, 16 about 35 s after opening a chat, 9 with the app in the background.
- [x] Home status poll: 15 s for busy or waiting agents, 60 s for idle ones.
- [x] Limit read: one agent per login per 5 minutes, answer shared.
- [x] Ping skipped when a frame arrived in the last 15 s.
- [x] Browser (Custom Tabs) bound only during sign-in. Emulator: browser process not running after app launch, tab opens on Sign in. The full sign-in round trip was not re-run.
- [x] Streamed reply text shown in 100 ms batches. Emulator: one reply on `default`, complete and in order.
- [x] Chat list: reloaded at most once per 3 s while "chats changed" events arrive, saved in one transaction and only when it changed. Emulator: list loads, pull to refresh works.
- [x] Profile list asked on the shared `default` link when the root profile is already known (no extra socket). First run and a changed root profile still use a fresh, checked socket. Emulator: home and pull to refresh work.
- [x] Limit: when a provider got no numbers from anyone, one agent asks again after 60 s, twice, then every 5 minutes. Not seen live after the change (the empty first round did not come back in 3 cold starts).
- [ ] Not done: battery measurement on a phone.

## Gateway restart from the app (2026-11-28)

- [x] `POST /api/gateway/restart` behind a confirm dialog in Settings, per gateway (contract section 19). Unit test for the request and result mapping.
- [x] After the request: wait until `/api/status` goes away and answers again, with separate messages for "never went down" and "did not come back".
- [x] Emulator: button and dialog shown, cancel works.
- [x] Real restart from the app on the emulator (2026-11-28): back after 98 s, still signed in, all 10 links reconnected, `gamu` opens again. One run, with every agent idle.
