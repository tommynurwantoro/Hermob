# Hermob: Test Plan

How each PRD acceptance ID is checked, and where it stands. Results with dates and evidence are in `implementation-checklist.md`. "Emulator" means the Windows emulator `Medium_Phone_API_37.0` against the real gateway. "Phone" means the physical S23, which has not been used yet.

## Rules for every test

- Write tests only on profile `default`. Test prompts start with "Hermob app test".
- Never dump or screenshot the screen while the browser sign-in page is open.
- A model turn costs money and writes to the owner's history. Combine checks into as few turns as possible.
- A result counts only when it was seen on the gateway or in the app's real output, not when a screen merely rendered.
- Read-only check of what the gateway stored: `tools/phase0/probe_find.py <marker>` (run from `tools/phase0` with the Hermes venv Python).

## Automated (run on every change)

```bash
tools/gw.sh test assembleDebug lintDebug
HERMOB_LIVE_HERMES=~/.local/bin/hermes tools/gw.sh :core:network:test --rerun   # adds the read-only live socket test
```

| Suite | Covers |
|---|---|
| `RealGatewayFixtureTest`, `JsonRpcDecodeTest` | Frame decoding against sanitized real captures, unknown fields and types |
| `ChatTimelineTest`, `InteractiveAndRequestsTest` | Reducer: streaming, duplicates, reversed replay, approvals, clarify, history tool rows, request shapes, no `profile` parameter |
| `MarkdownTest` | Parser, unsafe links, raw HTML, unfinished code fence |
| `MediaReferenceParserTest`, `MediaTypesTest` | `MEDIA:` path rules, image sniffing, safe file names |
| `HermesHttpTest`, `GatewaySocketTest`, `TlsRejectionTest` | Auth failures, rejected upgrade, lost reply is "unknown", upload, download limits, no redirect, untrusted certificate |
| `LiveGatewayTest` | The Kotlin socket against the real gateway, read-only |

## Manual, by acceptance ID

| ID | Procedure | State |
|---|---|---|
| CON-01 | Add gateway with: a good address, `http://`, a wrong host, a non-Hermes HTTPS site, a bad certificate. Each shows its own message. Remove the gateway and check the host is untouched | Emulator: good, `http://`, unreachable. Bad certificate: unit test only. Remove: not run |
| CON-02 | Sign in in the browser. Let the access key expire (12 h) and reopen. Change the password on the host and reopen: "Sign in again" | Sign-in: emulator. Expiry paths: not run |
| CON-03 | Kill the app, reopen: gateway listed, profile list live. Turn the network off and on inside a chat | Emulator: pass, reconnect 4 s after the network returned |
| PRO-01 | Profile list equals `hermes profile list` | Emulator: 10 of 10 |
| PRO-02, MSG-04 | Start a turn in profile A, switch to B, start another, switch back quickly. Late text and cards stay in their own chat | Not run (write tests approved for one profile) |
| PRO-03 | Stop serving a profile on the host, open it on the phone: shown unavailable, never mapped to `default` | Not run |
| SES-01 | New chat gets a server id, appears in the list, history pages without duplicates after restart | Emulator: pass. Paging duplicates: unit test |
| SES-02 | Continue a Desktop chat on the phone, check Desktop shows the exchange, and the reverse. A Telegram chat is read only with a reason | Read only: emulator. Desktop by eye: owner, open |
| SES-03 | Rename, archive (with confirmation) | Emulator: pass |
| MSG-01 | Send text, see it pending then confirmed, reply matches the transcript after reopening. Unicode and Markdown kept | Emulator: pass. Unicode: unit test only |
| MSG-02 | Send with the network off, kill the app, restore the network, reopen. Count rows on the gateway | Emulator: exactly once, for an existing chat and for a new chat |
| MSG-03 | Stop during a long tool call. Stop right after the turn ended | Emulator: first case. Race: wire test V5 |
| MSG-05 | Draft survives a kill. Search filters the list. Copy on a code block gives the exact text | Emulator: draft, search field. Copy: parser test for exact text |
| MED-01 | Send a photo and a PDF, ask the agent what is in them. Ask for a file back, download it, compare bytes | Emulator: png + txt up, txt + png down, bytes equal. PDF and camera: not run |
| MED-02 | Record, play back, turn into text, send. Play an audio file the agent returns | Emulator: record and transcribe (no real speech). Returned audio: not run |
| MED-03 | Send a short video, play a returned one | Not run |
| MED-04 | Cancel an upload and a download midway. Too large file. Path outside the chat cannot be requested | Limits and path rules: unit tests. Cancel: not run on device |
| AGT-01 | Header shows connected, thinking, writing, running a tool, waiting for your answer | Emulator: seen during runs |
| AGT-02 | Trigger an approval: Deny leaves the target untouched, Allow once runs it, answer on another client disables the card | Emulator: deny and allow. Other client and expiry: wire test V7 only |
| AGT-03 | Ask the agent to use its clarify tool: choice, free text, skip, multi-select | Emulator: choice. Others: not run |
| AGT-04 | Type `/`: suggestions come from the catalog. `/help` shows output. An unsupported command is refused and the text is kept | Emulator: pass |
| OFF-01 | Airplane mode: saved profiles, list and chat open with a notice, drafts editable, a send shows "Delivery uncertain" | Emulator: pass |
| OFF-02 | Force-stop, network change, `hermes gateway restart`, expired ticket: nothing confirmed is lost | Emulator: force-stop, network. Gateway restart: not run (needs the owner's approval) |
| NOT-01 | Turn notifications on, send a prompt that takes 20 s, leave the app. A notification appears without message text, tapping it opens that chat | Emulator: pass |
| SEC-01 | Tokens file is not readable text, not in a backup. "Clear saved copies" and "Remove this gateway" delete what they say | Built. Not inspected on a device |
| SEC-02 | Untrusted certificate, malformed frames, cross-scope ids, traversal in `MEDIA:` paths, hostile links | Unit tests. Oversized frame: not tested |
| UI-01 | Dark and light, keyboard, font scale 200 %, TalkBack labels, rotation, empty/offline/error states | Light theme and states seen on the emulator. The rest: not run |

## Phone session still owed

One sitting with the S23, in this order: install the debug APK, sign in over mobile data with Tailscale on, Wi-Fi to mobile data during a turn, Tailscale off and on, camera photo, a real voice note, a PDF, a video, TalkBack over the chat screen, rotation, font scale, dark theme, lock the phone during a long turn and check the notification.
