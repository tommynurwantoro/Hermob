# AGENTS.md

Instructions for any coding agent working in this repository.

## What this is

Hermes Mobile: a native Android (Kotlin, Jetpack Compose) client for a self-hosted Hermes Agent gateway running in WSL2. The phone is a remote control. The PC owns execution, credentials, memory and history.

Read in this order before changing anything:

1. `PRD.md` (requirements, priorities, acceptance IDs)
2. `docs/integration-contract.md` (the only source of wire truth)
3. `docs/architecture.md`
4. `docs/implementation-checklist.md` (current phase and gates)

## Current state

App name: **Hermob**. Application ID: `app.hermob.android` (confirmed by the owner; debug builds add `.debug`).

Phase 0 is closed (2026-11-26): V1 to V9 passed, the gateway Webapp listener is on `127.0.0.1:9120` behind Tailscale Serve at `https://<your-node>.<your-tailnet>.ts.net`.

As of 2026-11-27 the app does sign-in, profiles, chat list with search, chat with streaming and markdown, stop, approval and clarify cards, slash commands, rename and archive, file and image upload, download and preview of agent files, voice notes through the host's speech to text, offline reading, the pending-message ledger, reconnect on network change, local notifications and a settings page. All of it was exercised on the emulator against the real gateway. Nothing has run on a physical phone yet. Status and evidence per item: `docs/implementation-checklist.md`. Test procedures: `docs/test-plan.md`.

Owner-approved test profile for anything that writes: `default` only. Title every test session `[hermob-test] ...`.

## Hard rules

### Hermes server

- Pinned upstream: Hermes Agent v0.23.4, commit `8fc0374447313e276f6b9a2764bfc750190c966a`, at `~/.hermes/hermes-agent`.
- Never edit Hermes config, restart or stop the gateway, run `hermes update`, install a plugin, or use `gateway attach --start/--recover` without the owner's explicit approval in the current conversation.
- Never read or print `~/.hermes/.env`, `auth.json`, token files, tickets or password hashes. Redact before logging.
- Never write to Hermes SQLite files or session stores directly.
- Never modify Hermes source.
- Creating sessions or sending prompts on the real server costs model usage and writes to the owner's history. Do it only for an approved verification step, on the agreed test profiles, with clearly labelled test titles.
- Existing Telegram, cron and Desktop usage must keep working. Check `hermes gateway status` before and after any approved server change.

### Protocol

- Do not invent endpoints, methods, params, fields, events or error codes. If it is not in `docs/integration-contract.md` with a LIVE or SRC tag, it does not exist for this app.
- Need something new? Verify it in the pinned source (and live where possible), add it to the contract with evidence, then use it.
- Use the canonical wire only. Send only documented params (unknown keys are refused).
- If the installed Hermes version changes, re-run `tools/phase0/probe_readonly.py` and re-verify the contract before trusting it.
- Test fixtures are sanitized captures from the real gateway. No hand-written imaginary frames.

### Isolation

- Every record, request, upload, download and async job carries `(connectionId, profileId, sessionId)` captured at creation. Never read "current profile" late.
- One WebSocket per profile, opened with a profile-bound ticket. No host-scoped sockets.
- Never send a `profile` param on any RPC. The gateway does NOT refuse cross-profile requests on a signed-in socket (verified live), so this rule is the isolation. `JsonRpc.request` throws on it. Do not add a second encoder that bypasses it.
- After a socket opens, check `runtime.describe` against the profile it was opened for before using it.
- A profile that cannot be bound is unavailable. Never fall back to `default`.
- Download only paths that came from a transcript `MEDIA:` reference of the same scope. `ChatController.loadMedia` checks this. Do not add a second download entry point.
- Room schema version 3 is the exported baseline (`app/schemas`). Any schema change needs a written migration and a test: the ledger of undelivered messages lives in that database.

### Safety and honesty

- No mock data or simulated responses in the release variant. The fake transport is for previews and tests only.
- Never auto-resend a prompt whose admission is unknown outside the idempotent `submission_id` reconcile path.
- Never auto-approve. Approval and clarify answers come only from an explicit tap on a card showing profile and session.
- Respond `-32601` to server requests the app does not implement (`sudo`, `secret`, Desktop-only kinds).
- Do not show a capability as working unless a real server round trip proved it. Mark it unsupported instead.
- No trust-all TLS, no hostname bypass, no cleartext in release.
- Tokens only in the Keystore-backed store. Nothing secret in logs, fixtures, screenshots, backups or git.
- No telemetry or analytics.
- When driving the emulator or a phone, never run `uiautomator dump`, `screencap` or any screen reader while a browser sign-in page is on screen. The password field is readable that way.

## Engineering conventions

- Kotlin, Compose, Material 3, unidirectional data flow, coroutines + Flow.
- `core/model` and `core/protocol` stay free of Android dependencies.
- Compose code never calls network or protocol code directly.
- Reducers are pure functions with unit tests for duplicate, out-of-order and late events.
- Strings in resources, English and Indonesian.
- Pin dependency versions in the Gradle version catalog. Look up current stable versions, do not guess.
- Work in vertical slices. A feature is done when its PRD acceptance ID passes against the real server, not when the UI renders.

## Commands

Build from inside WSL (the toolchain lives in `~/android`, see `docs/server-setup-wsl.md` section 9). `tools/gw.sh` sets `JAVA_HOME` and `ANDROID_HOME` and runs the wrapper:

```bash
tools/gw.sh test            # JVM unit tests (core/model, core/protocol, core/network)
HERMOB_LIVE_HERMES=~/.local/bin/hermes tools/gw.sh :core:network:test --rerun   # adds the read-only live gateway test
tools/gw.sh assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
tools/gw.sh lintDebug
```

tools/gw.sh assembleRelease # minified. Unsigned unless keystore.properties exists (see README)

No instrumented tests yet. Device checks are driven by hand or with adb on the Windows emulator (`Medium_Phone_API_37.0`, started with `-dns-server 100.100.100.100`).

Read-only gateway probe (safe, creates nothing):

```bash
~/.hermes/hermes-agent/venv/bin/python -I tools/phase0/probe_readonly.py
```

Write tests (create test sessions, cost model calls, run only when asked): `tools/phase0/run_loopback_suite.sh default`. Bearer checks need the owner at a browser: `tools/phase0/remote_verify.py`.

Shell note for agents on the Windows side: do not pass `$VAR` or `${VAR}` inline through `wsl -- bash -c '...'` from PowerShell, it gets expanded or dropped. Put the commands in a script file and run that.

## Documentation duties

Keep these current in the same change that makes them stale: `README.md`, `AGENTS.md`, `docs/architecture.md`, `docs/integration-contract.md`, `docs/server-setup-wsl.md`, `docs/security.md`, `docs/test-plan.md`, `docs/implementation-checklist.md`.

At each milestone report: what was built, test evidence, limitations, open decisions.

## Git

The owner ran `git init`. Nothing is committed yet. Do not commit or push unless the owner asks. Never add `keystore.properties`, a keystore, `local.properties` or anything from `~/.hermes` to git.
