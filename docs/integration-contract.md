# Hermes Mobile: Integration Contract

Status: Phase 0 closed 2026-11-26. V1 to V9 passed (section 13). One finding changed a rule: profile isolation on a login socket is the app's job, see section 11. V10 (Telegram) not run.

This is the only place where upstream Hermes wire details are recorded. App code must not use a method, field, endpoint or event that is not listed here with evidence.

## 0. How to read this document

Every claim carries one of three evidence levels:

| Tag | Meaning |
|---|---|
| **LIVE** | Observed on this machine's running gateway with the scripts in `tools/phase0/` (read-only probe and the V5 to V8 write tests), 2026-11-26, over loopback with a native ticket |
| **SRC** | Read in the installed source at the pinned revision, with `path:line`. Not yet exercised |
| **OPEN** | Not verified. Must be tested before the feature that depends on it is built |

Source paths are relative to `~/.hermes/hermes-agent`.

Nothing in this document was verified from a remote device or with a signed-in bearer yet. Test sessions titled `[hermob-test] ...` were created on `default` (9 model turns in total, two runs of the suite). See section 13 for what remains.

Section 15 lists the corrections the live tests made to the source-only draft. Where section 15 and an earlier table disagree, section 15 wins.

## 1. Pinned revision and installed deployment

| Item | Value | Level |
|---|---|---|
| Hermes Agent | v0.23.4, release date 2026.9.24, channel stable | LIVE (`hermes --version`, `GET /api/status`) |
| Commit | `8fc0374447313e276f6b9a2764bfc750190c966a` (tag `v0.23.4`, clean tree, git install) | LIVE |
| Config version | 54 | LIVE |
| Host | Windows 11 Pro, WSL2 distro `Ubuntu-22.04`, NAT networking (mirrored mode commented out in `.wslconfig`) | LIVE |
| Gateway | One systemd user service `hermes-gateway.service` (`hermes gateway run`), `gateway.multiplex_profiles: true` | LIVE |
| Profiles served by that gateway | `default`, `animo`, `blendsmith`, `buni`, `clippo`, `gamu`, `printar`, `ruku`, `singa`, `yotom` (10) | LIVE (`gateway_shared_with`) |
| Messaging in use | Telegram on `default`, `gamu`, `printar`, `singa`; API server platform | LIVE |
| Tailscale | Runs inside WSL, also on Windows. MagicDNS on, one cert domain available, no Serve config. The Android phone is already a tailnet node | LIVE |

Listening Hermes processes:

| Process | Bind | Role | `/api/ws` | Session authority |
|---|---|---|---|---|
| `hermes gateway run` | `127.0.0.1:48021` (ephemeral) | Gateway's private native listener (Webapp is off) | yes | **yes** (`gateway.ready.session_authority: true`, LIVE) |
| `hermes gateway run` | `127.0.0.1:8642` | OpenAI-compatible API server | no (SRC `website/docs/user-guide/tui.md:302`) | n/a |
| `hermes dashboard --host 0.0.0.0 --no-open` | `0.0.0.0:9119` | Web Dashboard, gated (`auth_required: true`, providers `["basic"]`, flows `["cookie","native_pkce"]`) | yes | **no** (SRC, see 2.1) |
| `hermes serve --isolated ...` | `127.0.0.1:44777` | Backend for the Desktop app's SSH connection | yes | no |

The table above is the state before the approved change. Since 2026-11-26 19:45 WIB the gateway's listener is the Webapp listener on `127.0.0.1:9120` (the ephemeral 48021 listener is gone, native `gateway attach` now returns `ws://127.0.0.1:9120/api/ws`, LIVE). `GET /api/status` there reports `auth_required: true`, providers `["basic"]`, flows `["cookie","native_pkce"]` (LIVE). The browser bundle is not built (`hermes webapp --status` says so). The app does not need it: the API, `/login` and `/auth/native/authorize` answer without it (LIVE).

`dashboard.basic_auth` has a username and password hash configured (LIVE, values not read).

## 2. Which backend the app talks to

### 2.1 Decision

The app connects to the **gateway's Webapp listener**, not to the dashboard on 9119.

Reason: only the gateway's own listener binds sockets to the session authority (SRC `gateway/run_api.py:110`, `hermes_cli/web_routers/chat_ws.py:664-707`). On `hermes dashboard` and `hermes serve` there is no authority, requests go to the legacy dispatcher (SRC `tui_gateway/ws.py:384-407`) and a turn runs inside that separate process (SRC `tests/e2e/core/serve_ownership/test_serve_session_ownership.py:1-16`). Durable admission, event replay, queueing and one shared conversation across Desktop, CLI and messaging exist only on the authority (SRC `website/docs/user-guide/desktop.md:47-50`).

Upstream explicitly supports a native app signing in to the Webapp listener (SRC `hermes_cli/webapp_sign_in.py:19-30`, `desktop.md` "A native Hermes app that signed in to the gateway on its own stays signed in").

### 2.2 Server changes this requires

Approved by the owner on 2026-11-26. Applied: the `webapp:` block and the restart (all four Telegram bots reconnected, LIVE). Not applied: `tailscale serve`, it needs root and there is no passwordless sudo. Steps and rollback are in `server-setup-wsl.md`.

| Change | Why |
|---|---|
| `webapp.enabled: true` | Turns on the gateway's Webapp listener (default `127.0.0.1:9120`) |
| `webapp.public_url: https://<machine>.<tailnet>.ts.net` (loopback bind kept) | Exact Host/Origin trust and forces the sign-in gate on (SRC `gateway/webapp_listener.py:5-17`, `desktop.md:141-143`) |
| `tailscale serve` HTTPS to `http://127.0.0.1:9120` | TLS. Hermes never terminates TLS itself (SRC `hermes_cli/web_server.py:1087-1107`) |
| `hermes gateway restart` | The gateway reads `webapp.*` only at start |

The restart briefly interrupts Telegram and any running turn. The gateway refuses to restart while a chat is running (SRC `desktop.md`). Rollback is `webapp.enabled: false` plus restart, and removing the Serve entry.

### 2.3 Fallback if the change is refused

Use the existing dashboard on 9119 (`hermes serve` style backend). Cost: legacy wire (different param shapes, section 6 does not apply as written), no durable admission or `prompt.receipt`, no event replay, turns owned by the dashboard process, no session sharing with Desktop/Telegram. MSG-02, SES-02 and OFF-02 could not be met. Not recommended.

## 3. Authentication

Discovery, all LIVE on 9119 and SRC for the Webapp:

- `GET /api/status` is public. Returns `version`, `release_date`, `auth_required`, `auth_providers`, `auth_flows`, `gateway_running`, `gateway_state`. No protocol version field (SRC `hermes_cli/web_routers/status.py:405-433,533-535`).
- `GET /api/auth/providers` returns `{"providers":[{name,display_name,supports_password}]}` (SRC `hermes_cli/dashboard_auth/routes.py:214-226`).
- Unauthenticated `/api/*` returns `401 {"error":"unauthenticated","detail":"Unauthorized","reason":"no_cookie","login_url":"/login"}` (LIVE).

### 3.1 Primary: RFC 8252 native sign-in (bearer tokens)

SRC `hermes_cli/dashboard_auth/routes.py:256-351,600-656`, `native_flow.py:28-33,145-158`.

1. App creates a PKCE S256 pair and `state`, binds a loopback HTTP listener.
2. App opens a Custom Tab at `GET {base}/auth/native/authorize?code_challenge=...&code_challenge_method=S256&redirect_uri=http://127.0.0.1:<port>/callback&state=...[&provider=basic]`.
   - `redirect_uri` must be `http://127.0.0.1` or `http://[::1]` as an IP literal. Custom schemes and `localhost` are rejected.
   - Pending authorization lives 600 s.
3. User signs in on the server's own login page. Server redirects to `redirect_uri?code=...&state=...`. Code lives 120 s, single use.
4. `POST {base}/auth/native/token` JSON `{"code","code_verifier"}` returns `{"access_token","refresh_token","token_type":"Bearer","expires_at","provider","user_id"}`. Any failure is a generic 400.
5. `POST {base}/auth/native/refresh` JSON `{"refresh_token","provider"}` returns the same shape. `401 {"error":"session_expired"}` means sign in again. `503` means provider outage.

Token lifetimes for the `basic` provider: access 12 h, refresh 30 days, stateless HMAC. Changing the username or password ends every session (SRC `plugins/dashboard_auth/basic/__init__.py:37-40,122-153`).

REST calls send `Authorization: Bearer <access_token>`. The gate never refreshes a bearer on its own (SRC `middleware.py:300-307`), so the app refreshes before `expires_at` (Desktop uses 60 s lead, SRC `apps/desktop/electron/native-oauth.ts:242-253`).

**LIVE (V1):** the password provider works through this flow on the Webapp listener. This is the app's sign-in. The cookie fallback in 3.2 is not needed.

### 3.2 Fallbacks, in order

| Mechanism | How | Notes |
|---|---|---|
| Cookie password login | `POST /auth/password-login` JSON `{"provider":"basic","username","password","next":""}`, keep cookies in an OkHttp jar | SRC `routes.py:405-512`. 429 after 10 attempts/min/IP. On the Webapp, cookie tokens do not work as a bearer |
| Deployment session token | Server env `HERMES_DASHBOARD_SESSION_TOKEN`; client sends `X-Hermes-Session-Token` or `Authorization: Bearer`, WS `?token=` | SRC `plugins/dashboard_auth/session_token/__init__.py:63-133`. Not configured on this host. Shared secret, no refresh, puts a credential in the WS URL |

Not usable remotely: `hermes gateway attach` / `tickets` native tickets. They require a loopback peer (SRC `gateway/run_api.py:520-536`).

### 3.3 Scope of a login

Any gated login acts as the machine owner: host-wide profile scope, operator rights (SRC `chat_ws.py:673-676,702-707`, `web-dashboard.md:1220`). There are no per-device or per-profile credentials and no device revocation short of changing the password or signing everyone out with `hermes webapp --sign-out`. The app must treat the stored tokens as full remote-control credentials.

## 4. WebSocket handshake

| Item | Value | Level |
|---|---|---|
| URL | `wss://<host>/api/ws` | LIVE path, SRC for wss via proxy |
| Subprotocol | `hermes-gateway-v1` | LIVE (selected by server) |
| Ticket (profile bound) | `POST /api/webapp/socket-ticket?socket=gateway&profile=<name>` with the bearer. Returns `{"ticket","ttl_seconds":30}` | SRC `hermes_cli/web_routers/webapp.py:228-251` |
| Ticket (host scoped) | `POST /api/auth/ws-ticket`, empty body. Same response | SRC `routes.py:583-595` |
| Presenting it | `?ticket=<t>`, or subprotocols `["hermes-gateway-v1","hermes-gateway-ticket.<t>"]` (exactly one ticket entry) | SRC `web_server_boundary.py:158-173`; subprotocol form LIVE with a native ticket |
| Ticket lifetime | 30 s, single use, in memory. Mint a new one for every dial including reconnects | SRC `ws_tickets.py:20-64` |
| Origin | Send none. An http(s) Origin must match an accepted host | SRC `web_server_boundary.py:253-289` |
| First frame from server | `{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{skin,change_events,heartbeat,replay_epoch,session_authority}}}` | LIVE |
| Max frame | 384 MiB | SRC `web_server_boundary.py:26` |

The app prefers the subprotocol form so the ticket never appears in a URL.

Rejections happen before `accept` with codes `4401` (credential), `4403` (Host/Origin, profile not served), `1013` (not ready or draining) (SRC `chat_ws.py:102-115,688-691`, `run_api.py:481-490`). **OPEN:** under ASGI a pre-accept close normally reaches a client as an HTTP 403 on the upgrade, so OkHttp may not see these codes. The app must not depend on them until tested.

After `gateway.ready` the client sends, in this order (SRC `apps/shared/src/json-rpc-channel.ts:583-606`):

1. `client.capabilities {"server_requests": true}`
2. `client.capabilities {"client": {"name":"hermes-mobile","version":"<app version>","kind":"mobile"}}`

`kind: "mobile"` is a known value and grants nothing (SRC `tui_gateway/contracts/common.py:259-268`). LIVE: the identity form returned `{server_requests:[16 method names], declines_not_shown:true, canonical_clarify_batch:true, client_activity:true}`.

Heartbeat: client sends `gateway.ping {}` every 15 s, result `{"ok":true}` (LIVE). Treat 45 s without any inbound frame as dead (SRC `json-rpc-channel.ts:182-183`). Server drops a socket whose send stalls 30 s with close `1011`. Hermob (2026-11-27 audit) skips a ping when any frame arrived in the last 15 s, which keeps the 45 s dead-socket rule intact, and closes a profile socket 10 s after its last user (screen) let go of it.

## 5. Framing and errors

- One JSON-RPC 2.0 object per text frame (SRC `tui_gateway/ws.py:1-4`).
- Events are notifications with `method: "event"`. The event name is `params.type`. Session events carry `session_id`, `seq` (per session, monotonic), `replay_epoch`, `authority_epoch`, `execution_generation`, `admission_id`, `payload` (SRC `gateway/session_events.py:79-91`).
- Server to client requests have a string id `srq-<hex>` and a `method` other than `event`. The client answers with a normal response frame reusing that id. Answer `-32601` for anything not implemented (SRC `programmatic-integration.md:143-152`).

| Code | Meaning | Level |
|---|---|---|
| `-32700` | Parse error | SRC |
| `-32601` | Unknown method, `data.reason: "unknown_method"` | LIVE |
| `-32603` | Internal error | SRC |
| `4001` | Authority refusal. `message` and `data.reason` hold the reason, optional `data.field`, `data.revision`, `data.execution_generation` | LIVE (`profile_mismatch`) |
| `5001` | `storage_unavailable`, retryable | SRC |

Refusal reasons seen in source: `admission_conflict`, `admission_started`, `invalid_params`, `not_found`, `ownership_conflict`, `permission_denied`, `queue_full`, `revision_conflict`, `runtime_draining`, `session_busy`, `session_idle`, `stale_epoch`, `stale_generation`, `storage_unavailable`, `unknown_execution`, `profile_mismatch`, `unsupported_control` (SRC `persistence/core/errors.py:317`).

## 6. RPC methods the app uses (canonical wire)

The OpenRPC file (`apps/shared/src/gateway-contract.openrpc.json`) lists two shapes for several names. The gateway socket serves the **canonical** shape (`x-canonical-methods`, `tui_gateway/contracts/canonical*.py`). The app implements canonical only. Unknown params are refused with `invalid_params`, so send only listed keys.

### 6.1 Discovery

| Method | Params | Result | Level |
|---|---|---|---|
| `runtime.describe` | `{}` | `{instance_id, profile_id, authority_epoch, capabilities[], session_create:{sources[], parameters[]}, skin?}` | LIVE |
| `profiles.list` | `{include_sessions?, profile?}` | `{profiles:[row], bot_mode_protocol, install_id}` | LIVE |
| `gateway.ping` | `{}` | `{ok:true}` | LIVE |
| `commands.catalog` | `{session_id?, profile?}` | `{pairs, sub, canon, commands, categories, skills, skill_count, warning, plugin_discovery_error, plugin_commands}` | LIVE (131 commands) |
| `command.dispatch` | `{name, arg?, session_id?, profile?}` | `{type: exec\|alias\|plugin\|send\|skill\|prefill, output?, target?, message?, notice?, display?, name?, status?}` | SRC `contracts/tools_commands.py:267-300` |
| `model.options` | `{profile?, session_id?, explicit_only?, include_unconfigured?, refresh?}` | `{providers[], model, provider}` | LIVE (3 providers) |
| `session.active_list` | `{profile?, current_session_id?}` | `{sessions:[{id, title, status: waiting\|working\|starting\|idle, ...}]}` | LIVE (empty) |

Capabilities reported LIVE on both probed profiles: `durable-admission-v1`, `event-replay-v1`, `local-cli-create-v1`, `acp-editor-policy-v1`, `acp-session-mcp-v1`, `clarify-batch-v1`, `plugin-rpc-v1`, `session-client-v1`, `session-transcript-v1`, `session-list-picker-v1`, `session-list-cursor-v1`, `client-identity-v1`, `client-activity-v1`.

Feature flags in the app derive from this list, never from the version string.

`command.dispatch` on the canonical wire only executes `help`, `commands`, `status`, `context`, `version`, `whoami`, `title`, skills, quick commands and plugin commands. Everything else returns `unsupported_command` (SRC `tui_gateway/AGENTS.md:166-190`).

### 6.2 Sessions

| Method | Params (`*` required) | Result | Level |
|---|---|---|---|
| `session.list` | `scope: live\|stored`, `limit` 1-200, `cursor`, `picker`, `query`, `include_hidden`, `workspace`, `title`, `profile` | `{sessions[], scope, next_cursor?}` | LIVE |
| `session.create` | Only keys from `runtime.describe.session_create.parameters`. App sends `request_id`, `source: "gui"`, `title?`, `client:{name,version,kind}` | `CanonicalSnapshot` | SRC `canonical_sessions.py:22-58` |
| `session.resume` | `session_id*`, `defer_history?`, `omit_messages?`, `display_projection?` | `CanonicalSnapshot` | SRC `canonical_sessions.py:61-77,144-168` |
| `session.info` | `session_id*` | `{source, profile_id, profile_name, model, title, archived, started_at, last_active_at, client, ...}` | SRC `canonical.py:151-224` |
| `session.transcript` | `session_id*`, `cursor?`, `limit` 1-500 (default 100), `order: oldest\|latest`, `inline_images?` | `{session_id, rows[], next_cursor, reset, running?}` | SRC `canonical_stored_reads.py:15-81` |
| `session.mutate` | `session_id*`, `request_id*`, `expected_revision*`, `operation*`, `payload*`, `expected_generation?` | `{session_id, operation, revision?}` | SRC `canonical.py:86-113` |

`CanonicalSnapshot`: `session_id`, `stored_session_id`, `messages[]`, `message_count`, `running`, `authority_epoch`, `replay_epoch`, `last_sequence`, `subscription_id`, `revision`, `execution_generation`, `pending[]`, `prompts[]`, `info`, `open_requests?`.

`session.resume` and `session.create` subscribe the connection to that session. Session events are delivered only to subscribed connections.

LIVE `session.list` row keys with `picker: true`: `session_id`, `id`, `title`, `source`, `started_at`, `message_count`, `running`, `model`, `resolved_id`, `preview`, `last_reply`, `cwd`, `git_branch`, `workspace`, `last_active_at`, `pinned`.

Session ids are opaque strings. Two formats exist: `local-<sha256>` for gateway-created sessions (SRC `persistence/authority/bindings.py:46-49`) and timestamp-style ids for older rows (LIVE). The app never parses them.

`session.mutate` operations the app uses: `rename {title}`, `archive {archived}`, `sidebar {pinned?, unread?, hidden?}`, `delete {}` (needs `expected_generation`), `model {model, provider?}` (P1). On `revision_conflict` or `stale_generation` the fresh values are in `error.data`. The legacy `session.title`, `session.archive`, `session.delete` return `-32601` here.

What `stored` scope contains (SRC `gateway/session_listing.py:59-64,128-175`, LIVE sources seen: `local`, `telegram`): local rows (`cli`, `tui`, `gui`, `desktop`, `local`, `cron`) and this profile's messaging conversations. Excluded: `kanban`, `tool`, `oneshot`, `api_server`.

- **OPEN:** `stored` scope returns nothing unless the connection is a "native reader", meaning a native local ticket or a login whose subject equals the host owner (SRC `session_listing.py:78-81`, `session_local_migration.py:22-32`). LIVE data came from a native ticket. Whether a remote Webapp login qualifies must be tested.
- **OPEN:** whether a gateway client may submit into a resumed Telegram conversation. Until tested the app shows messaging sessions as read-only.
- Chats written before the gateway owned sessions show history but cannot be continued until adopted with `hermes sessions adopt` on the host (SRC `desktop.md`). The app shows the reason and never adopts on its own.

### 6.3 Turns

| Method | Params | Result | Level |
|---|---|---|---|
| `prompt.submit` | `session_id*`, `text*`, `submission_id*` (client generated, stable across retries), `attachments?: [{path, mime}]`, `voice_turn?`, `clarify_batch?` | `AdmissionStatus` | SRC `canonical_sessions.py:241-279`, `session_controls.py:897-920` |
| `prompt.receipt` | `session_id*`, `admission_id*`, `include_result?` | `AdmissionStatus` plus `result?`, `usage?` | SRC `canonical.py:45-60` |
| `prompt.cancel` | `session_id*`, `admission_id*` | `AdmissionStatus` | SRC `canonical.py:63-69` |
| `prompt.resolve_unknown` | acknowledges a lost `unknown` turn, never requeues | | SRC `canonical.py:72-80` |
| `session.interrupt` | `session_id*`, `execution_generation*` | `{ref, revision, execution_generation, execution_state: idle\|running\|waiting\|unknown\|terminal}` | SRC `canonical_sessions.py:80-86` |
| `session.steer` / `session.redirect` | `session_id*`, `execution_generation*`, `text*` | `{status: queued\|redirected\|rejected}` | SRC `gateway/session_busy_controls.py:181-223` |

`AdmissionStatus`: `{admission_id, ref:{profile_id, session_id}, sequence, status: queued|started|unknown|terminal, outcome, authority_epoch, execution_generation}`.

Rules the app relies on (all SRC, to be proven in the Phase 0 write test):

- `prompt.submit` needs a prior `session.resume` or `session.create` on the same connection, otherwise `permission_denied`.
- The same `submission_id` with the same payload returns the existing receipt. Same id with a different payload returns `admission_conflict`. This is the lost-ack answer for MSG-02: retry with the identical id, then `prompt.receipt`.
- A receipt means durable admission, not completion.
- A busy session queues the prompt (FIFO, max 32, then `queue_full`). The app never steers silently. Steer and interrupt are explicit user actions.
- `session.interrupt` with an old `execution_generation` returns `stale_generation`. This covers the already-completed race in MSG-03.
- A turn keeps running when every client disconnects (SRC `gateway-local-sessions.md:85-87`, `ws.py:486-487`).

## 7. Events

Envelope in section 5. Payloads (SRC `tui_gateway/contracts/events.py`):

| Event | Payload fields the app reads |
|---|---|
| `message.start` | `turn_id?`, `text?`, `display_kind?` |
| `message.delta` | `text` (null marks a segment boundary), `turn_id?`, `segment?`, `offset?` (UTF-16 units) |
| `message.interim` | `text`, `already_streamed`, `turn_id?`, `segment?` |
| `message.complete` | `text`, `status?: complete\|error\|interrupted`, `error?`, `recoverable?`, `error_surface?: {layer, code, retryable, provider?, model?}`, `persisted_turn?: {row_ids, submission_id?, ...}`, `usage?` |
| `reasoning.delta`, `thinking.delta` | rendered only as a collapsed "thinking" state, no invented trace |
| `tool.start` | `tool_id`, `name`, `preview?`, `args_text?` |
| `tool.generating` | `name` |
| `tool.progress` | `tool_id`, `name`, `progress`, `total?`, `percent?`, `message?` |
| `tool.complete` | `tool_id`, `name`, `duration_s?`, `summary?`, `result_text?`, `image_path?` |
| `status.update` | `kind`, `text` |
| `error`, `notice` | `message` |
| `session.title` | `session_id`, `title` |
| `session.info` | `running`, `pending[]`, `revision`, `execution_generation`, `authority_epoch` |
| `approval.request` | `prompt_id`, `execution_generation`, `command`, `description`, `choices[]`, `timeout_s?` |
| `clarify.request` | `prompt_id`, `execution_generation`, `question`, `choices[]`, `multi_select`, `timeout_s?` |
| `approval.settled`, `clarify.settled` | `prompt_id`, `execution_generation` |
| `approval.cancelled`, `request.cancel` | `request_ids` / `{id, method, reason}` |
| `session.replay_gap` | `replay_epoch`, `latest_seq` |
| `sessions.changed`, `cron.changed` | global change signals, sent to every socket |

The contract lists 79 notification types. The app ignores unknown types without error.

Deltas are coalesced server side about every 33 ms. Deduplicate by `seq`, and by `turn_id`/`segment`/`offset` when resent.

## 8. Interactive requests

| Kind | Arrives as | Answer | Level |
|---|---|---|---|
| Approval | event `approval.request` | `approval.respond {session_id, execution_generation, prompt_id, choice}` returns `{status: resolved\|already_resolved, prompt_id}` | SRC `gateway/session_pending_controls.py:19-112` |
| Clarify | event `clarify.request` | `clarify.respond {session_id, execution_generation, prompt_id, answer}` (empty answer means skip) | SRC same |
| Batched clarify | server request `clarify {questions[]}` | JSON-RPC response `{answers?, outcome?}`. Only sent when `prompt.submit` used `clarify_batch: true`. The app does not set it in P0 | SRC `contracts/server_requests.py:36-60` |
| `sudo`, `secret` | server request `srq-...` | P0: respond `-32601`. Never collected on the phone | SRC `contracts/server_requests.py:245-262` |
| `terminal.read`, `preview.*`, `window.read`, `tour`, `theme.*`, `setup_beat`, `vault.*`, `display.install.sudo` | server request | Always `-32601` | SRC |

- Approval choices come from the event: `once`, `deny`, and `session`, `always` unless disabled. P0 UI offers only `once` and `deny` (PRD 8).
- Defaults: approval 300 s (`approvals.timeout`), clarify 90 s (`agent.clarify_timeout`), sudo/secret 120 s. `timeout_s` is only present on local-viewer turns, so the app cannot always show an expiry.
- When another client answers first the app receives `*.settled` and a late answer gets `already_resolved`. The card is disabled on either.
- After reconnect, pending prompts come back in the `session.resume` snapshot (`prompts[]`, `open_requests[]`).

## 9. Media

### 9.1 Sending

| Content | Path | Limits | Level |
|---|---|---|---|
| Image | `image.attach_bytes {session_id, content_base64, filename?}` returns `{path, mime, name, bytes}`, then `prompt.submit attachments:[{path, mime}]` | png, jpeg, gif, webp by magic bytes. 25 MiB. Max 10 per prompt. Model sees the image | SRC `gateway/session_images.py:8-45`, `session_ingress_media.py:134-168` |
| Image (HTTP) | `POST /api/chat/image-upload` JSON `{data_url, filename}` returns `{ok, path, name, bytes, mime_type}` | 25 MiB | SRC `hermes_cli/web_routers/files.py:681-763` |
| Any other file (PDF, audio, video, docs) | `POST /api/chat/file-upload` multipart `file`, query `profile`, returns `{ok, path, size, staged_upload}`, then `file.attach {session_id, name, staged_upload}` returns `{attached, name, path, ref_path, ref_text, uploaded}`. Put `ref_text` in the prompt text | 16 MiB. Webapp surface only (404 elsewhere). Streamed multipart, no base64 in memory | SRC `web_routers/uploads.py:22-55`, `gateway/session_ancillary.py:137-180` |
| Any other file (fallback) | `file.attach {session_id, name, data_url}` | 256 MiB cap, whole file base64 in one frame. Avoid on a phone | SRC `tui_gateway/prompt_attachments.py:20,278-355` |

There is no chunked upload. A non-image file reaches the agent as an `@file:` reference that it opens with its tools, not as model-native media.

### 9.2 Receiving

There is no attachment event. The agent writes `MEDIA:/absolute/path` lines in its reply text and the client parses them (SRC `agent/prompt_builder.py:685-692`, `apps/desktop/src/lib/chat-messages/parts.ts:115-220`). This instruction is only given to sessions on the `desktop` surface, which is session `source: "gui"` (SRC `gateway/session_policy.py:87`). That is why the app creates sessions with `source: "gui"`.

| Route | Use | Limits |
|---|---|---|
| `GET /api/fs/download?path&profile&session_id` | Save any file | No cap. Sensitive-file denylist. `session_id` is checked against the profile |
| `GET /api/files/stream?path&profile&session_id` | Audio/video playback, Range | avi, flac, m4a, mkv, mov, mp3, mp4, ogg, opus, wav, webm |
| `GET /api/fs/read-data-url` | Image as `{dataUrl}` | 16 MiB, ETag |
| `GET /api/media?path` | Images under the profile's `images`, `screenshots`, `cache` | 25 MiB |

SRC `hermes_cli/web_routers/files.py:533-576,984-1010,1385-1422,1556-1580`. All need the bearer.

Security consequence: `/api/fs/download` will serve almost any absolute path the OS user can read. The server does not limit it to files the session produced. The app therefore only ever requests a path that appeared as a `MEDIA:` reference or `tool.complete.image_path` in a transcript of the same connection, profile and session, always sends that `session_id` and `profile`, and never lets the user type a path.

### 9.3 Voice

- `voice.record`, `voice.tts`, `voice.toggle` use the **server's** microphone and speakers (SRC `tui_gateway/methods_voice.py:1-2,832-920`). Not used by the app.
- Speech to text: `POST /api/audio/transcribe` JSON `{data_url, mime_type?}` returns `{ok, transcript, provider}`. Accepts `audio/*` (aac, flac, m4a, mp3, mp4, mpeg, ogg, wav, webm), 25 MiB (SRC `hermes_cli/web_routers/audio.py:45-149`).
- Text to speech: `POST /api/audio/speak` JSON `{text}` returns `{ok, data_url, mime_type, provider}` (SRC `audio.py:298-352`).
- Server config has `stt.enabled: true`, `stt.provider: local`, `tts.provider: edge` (LIVE, config read).

So a voice note on this server is: record on the phone, transcribe through `/api/audio/transcribe`, send the transcript as a prompt with `voice_turn: true`, and optionally attach the audio file through 9.1. The model does not hear the audio.

### 9.4 Video

Transfer only. In: file attach as an `@file:` reference. Out: `MEDIA:` path played through `/api/files/stream`. No server-side video understanding was found.

## 10. Reconnect and replay

SRC `tui_gateway/event_replay.py:28-36`, `gateway/session_events.py:66-138`, `apps/shared/src/json-rpc-gateway.ts:570-754`.

1. Refresh the bearer if needed, mint a new ticket, dial.
2. Wait for `gateway.ready`, send both `client.capabilities` calls.
3. For each session the app was following: `session.events.since {session_id, last_sequence, replay_epoch}`. Result `{events[], latest_seq, replay_epoch, truncated, snapshot_required, open_requests?}`.
4. `session.resume {session_id}` to resubscribe. Frames published between steps 3 and 4 are delivered by the server.
5. If `snapshot_required` is true, or a `session.replay_gap` event arrives, drop the cursor and rebuild from the `session.resume` snapshot and `session.transcript`.
6. For each pending submission: `prompt.receipt`. Unresolved stays "Delivery uncertain" in the UI.

Replay retention is small and in memory: 512 frames and 4 MiB per session, 64 sessions, lost on gateway restart (the epoch changes). The transcript is the durable source of truth, replay is only an optimisation.

## 11. Profile routing

- One gateway serves all 10 profiles (LIVE).
- A socket is bound to one profile by its ticket. LIVE: on a profile-bound socket a request naming another profile is refused with `4001 profile_mismatch`, in both directions (`default` to `gamu`, `gamu` to `default`).
- A host-scoped ticket (`/api/auth/ws-ticket`) can address any served profile through a per-request `profile` param (SRC `chat_ws.py:673-676`).

**Correction (LIVE, owner's `remote_verify.py` run, 2026-11-26):** the refusal above only holds for native loopback tickets. On a socket opened with a **login-minted** profile ticket, `session.list {profile: "gamu"}` on the `default` socket was answered, not refused. Source agrees: every gated login socket gets `profile_scope: 'host'` (`chat_ws.py:673-676`), and the ticket's profile only decides which profile answers a request that names **no** profile (`chat_ws.py:684-693`, `webapp.py:235-237`). So for the app the server does not enforce profile isolation on the socket. It does on REST downloads: `/api/fs/download` with the session id of another profile returned `404 Session not found`.

**App rule:** one WebSocket per active profile, always opened with a profile-bound ticket from `/api/webapp/socket-ticket?profile=<name>`, and **never** a `profile` param on any RPC. A request without `profile` is answered for the ticket's profile, so isolation rests on that one rule. It is enforced in code, not by convention: `JsonRpc.request` refuses to encode params that contain a `profile` key (`core/protocol`, unit tested). The connection supervisor (Phase 2) must also check `runtime.describe.profile_id` against the profile's `path` from `profiles.list` before it uses a socket. Host-scoped sockets are not used.

`profiles.list` has no "served" flag. LIVE row keys: `name`, `path`, `is_default`, `model`, `provider`, `description`, `display_name`, `has_avatar`, `skill_count`, `ui_meta_revisions`. Sibling rows have empty `model`/`provider`. Availability is learned from the ticket mint (400/404 for a profile that is gone) and from close `4403` / refusal `runtime_draining`. A profile that cannot be bound is shown unavailable and never mapped to another (PRO-01, PRO-03).

REST calls that take `profile` (uploads, downloads) carry the same profile as the socket that produced the reference.

## 12. Capability matrix against the PRD

| PRD area | Verdict | Basis |
|---|---|---|
| Auth, remote sign-in | Supported natively, needs Webapp enabled | 3, OPEN items |
| Profile discovery and isolation | Supported, server enforced | 11 LIVE |
| Session list/create/resume/rename/archive | Supported | 6.2 |
| Android and Desktop handoff | Supported for gateway-owned sessions. Older rows need `hermes sessions adopt` | 6.2 |
| Streaming text, tools, stop | Supported | 6.3, 7 |
| Lost-ack reconciliation | Supported (`submission_id`, `prompt.receipt`) | 6.3 |
| Approval, clarify | Supported | 8 |
| sudo/secret prompts | Declined by the app in P0 | 8 |
| Image in/out | Supported | 9 |
| Documents in/out | Supported, 16 MiB upload, delivered as file reference | 9.1 |
| Voice note | Partial. Transcript plus optional audio file. Model does not receive audio | 9.3 |
| Returned audio playback | Supported (`MEDIA:` + stream, or `/api/audio/speak`) | 9.2, 9.3 |
| Video | Transfer and playback only | 9.4 |
| Slash commands | Catalog supported, execution limited to a safe subset | 6.1 |
| Model picker (P1) | Supported (`model.options`, `session.mutate model`) | 6.1 |
| Local notifications while connected | Supported for subscribed sessions; other sessions via `sessions.changed` + `session.active_list` | 7 |
| Background push (P1) | Not in core. An `ntfy` platform plugin ships in the tree (`plugins/platforms/ntfy`) | SRC |
| Cron output (P1) | Written into the session as notes when no viewer is attached; `cron.changed` signal | SRC `gateway/session_cron.py:65-69` |
| Per-device revocation | Not supported upstream | 3.3 |

### Companion or adapter needed?

**No.** Every P0 capability maps to the native gateway. The community `hermes-mobile` adapter is only a catalog entry here (`plugin-catalog/hermes-mobile.yaml`, external repo, license not present in this checkout). It runs its own WebSocket server and registers a separate `mobile` messaging platform, so its conversations would be a separate inbox, not Desktop sessions. It is not installed and should not be.

## 13. Open verification items (Phase 0 is not closed until these pass)

| # | Test | Status |
|---|---|---|
| V1 | Native PKCE sign-in with the `basic` provider against the Webapp | **PASS** (owner run). Password provider works through the native flow. Token keys `access_token, refresh_token, token_type, expires_at, provider, user_id`, access lifetime 12 h. Code is single use (second exchange 400). Refresh 200, bad refresh token `401 {"error":"session_expired"}`. The Desktop comment saying password providers are rejected does not apply here |
| V2 | WS dial with a login-minted profile ticket, rejected upgrade | **PASS**. Ticket `{ticket, ttl_seconds: 30}`, unknown profile `404`. Socket opens with `session_authority: true`. A reused or invalid ticket is rejected as **HTTP 403 on the upgrade**, not as a WebSocket close code, so the app cannot tell 4401 from 4403 and treats 403 as "mint a new ticket once, then check auth". Tailscale Serve is up and `/api/status` answers over HTTPS from Windows and WSL. The script output pasted by the owner does not show which base URL that run used, so the WS upgrade through Serve is confirmed on the phone in Phase 1 |
| V3 | `stored` session listing as a login | **PASS**. 41 rows, sources `cli, gui, local, telegram` |
| V4 | `/api/chat/file-upload` + `file.attach staged_upload` | **PASS**. Upload returns `{ok, path, size, staged_upload:{...}}`. The server renames the file `web-<hex>-<name>`. `file.attach` returns `{attached, name, ref_path, ref_text: "@file:...", uploaded}` |
| V5 | `session.create` (`gui`) + `prompt.submit` + streamed reply | **PASS** on `default`. Owner named one test profile, so the second profile is covered by the read-only probe and the isolation refusal only. Desktop visibility not checked by eye yet |
| V6 | Idempotent resubmit, `prompt.receipt`, disconnect mid-turn, replay | **PASS** |
| V7 | Approval: deny, allow once, answered elsewhere, pending after reconnect | **PASS** |
| V8 | Image in, `MEDIA:` file out, download | **PASS**. `/api/fs/download` returned the exact 15 bytes with `content-disposition: attachment; filename=...`. Same request with another profile: `404 Session not found`. Without bearer: 401 |
| V9 | `/api/audio/speak` then `/api/audio/transcribe` in mp3, AAC and ogg/Opus | **PASS** in all three. Speak returns `audio/mpeg` (provider `edge`), transcribe provider `local_command`. Transcripts differ slightly by format ("Her mob" for AAC), so the app shows the transcript for review before sending |
| V10 | Submit into a resumed Telegram conversation | Not run. It needs a throwaway Telegram chat the owner picks. Until then messaging sessions are read-only in the app |

Still to observe on a real phone in Phase 1: what OkHttp reports for a rejected upgrade, and the Custom Tab loopback redirect on Android.

## 15. Live corrections from V5 to V8 (2026-11-26, `default`, loopback)

Sanitized frame captures: `tools/phase0/captures/v5..v8_default.jsonl`. These are the protocol fixtures.

Sessions:

- `session.create` with `{request_id, source:"gui", title, client}` works. The snapshot also carries `todo_state` and `pending_connection`. `info.source` is `gui`, `info.client` echoes the identity, `info.profile_name` is the profile name, `profile_id` is the profile's home path (not the name).
- `session.create.parameters` on this host: `accept_hooks, api_key, base_url, checkpoints, client, client_env, cwd, cwd_explicit, editor, follow_profile_config, ignore_rules, ignore_user_config, max_turns, model, pass_session_id, provider, reasoning, request_id, row_cwd, run_budget, safe_mode, service_tier, skills, source, title, toolsets, verbose, yolo`. Sources: `acp, cli, gui, oneshot, tool, tui`. The app sends only `request_id`, `source`, `title`, `client`.
- **`session.create` with a `title` that an existing session already has resumes that session instead of creating one** (SRC `gateway/session_controls.py:543`, `resolve_titled_session`; LIVE: both suite runs landed in the same `[hermob-test] V5 round trip` and `V7 approval` sessions, which is why those captures start at generation 2 and 3). The app never sends `title` on create. It creates untitled and lets the server title the chat, or renames afterwards with `session.mutate`.
- The session id is `local-` + sha256 of `[profile_id, principal, request_id]` (SRC `persistence/authority/bindings.py:46-49`). The same `request_id` from the same login gives the same session, so a retried create is idempotent and a new chat needs a fresh `request_id`.
- `session.transcript` paging (LIVE, `tools/phase0/probe_transcript.py`): with `order:"latest"` the first page holds the newest rows, rows inside a page are oldest first, `next_cursor` (a string) leads to older rows, and `reset: true` marks the first page. `limit` counts stored rows, so a page can hold fewer or more display rows than asked. Tool rows carry no `row_id`.
- `session.resume` with `omit_messages: true` returns the snapshot without `messages` and `last_sequence: 0` for an idle session.
- A new session shows in `session.list scope:live` at once. It was not in the first 5 `stored` rows right after its first turn. The app merges both lists by `session_id`.
- `session.info` and the snapshot `info` contain `system_prompt` and a masked `credential_hint`. The app must not persist or log `info` wholesale. Keep only the fields it displays.
- `session.transcript` rows: `{role, text, timestamp, row_id, row_kind:"message", display_metadata?:{submission_id, ...}}`. Tool rows: `{role:"tool", name, context, content, tool_call_id, args, timestamp, row_kind}` (no `row_id` seen on the tool row). Result keys: `rows, next_cursor, reset, session_id`.
- `session.resume` snapshot `messages[]` use a different shape from transcript rows: `{role, content, finish_reason, message_uid, row_id, timestamp, _db_persisted}`. The app renders history from `session.transcript`, not from snapshot `messages`.
- `session.mutate rename` returns `{session_id, revision, execution_generation, operation, title}`. A stale `expected_revision` gives `4001 revision_conflict` with `data.revision` and `data.execution_generation`. One call out of two returned `-32603 internal error` without changing the revision (gateway log: crash in `gateway/session_mutations.py:113`). The app treats `-32603` on mutate as "not applied, re-read and let the user retry".

Turns:

- `prompt.submit` returns `status:"queued"` with `execution_generation: null`. The generation arrives on the events.
- Same `submission_id` and payload after completion returns the same `admission_id` with `status:"terminal", outcome:"completed"`. A different payload returns `4001 admission_conflict` with `data.field:"request_id"`.
- `prompt.receipt include_result:true` adds `result` (`final_response`, `completed`, `failed`, `interrupted`, `persisted_turn`, token counts, cost estimate) and `usage`.
- `session.interrupt` with an old generation: `4001 stale_generation`. With the current generation on an idle session: success, `execution_state:"idle"` (not an error).
- A turn finished on the server with no client attached (socket aborted after the first delta).

Events:

- Envelope keys: `type, session_id, seq, replay_epoch, authority_epoch, execution_generation, admission_id, payload`. `seq` starts at 1 per session and was strictly increasing.
- Order seen for a plain reply: `session.info`, `message.start`, `session.info`, `agent.step`, `thinking.delta`..., `message.delta`..., `session.usage`, `session.info`, `message.complete`. Global `sessions.changed` and `platforms.changed` interleave and have no session `seq`.
- Event types not in the section 7 table: `agent.step`, `session.usage`, `platforms.changed`. Ignored by the app unless needed.
- `message.complete.payload`: `text`, `content` (same value), `status`, `outcome`, `admission_id`, `usage`, `persisted_turn:{row_ids, user_row_id, user_row_ids, final_assistant_row_id, complete, submission_id}`. `persisted_turn.submission_id` ties the turn to the local pending message.
- `message.delta.payload`: `text, turn_id, segment, offset`.
- `tool.start.payload`: `tool_id, name, context, tool_call_id, tool_name, args`. `tool.complete.payload` adds `is_error, result` (a JSON string), `duration_s, inline_diff, image_path`. There is no `result_text` or `summary` on this wire. `tool.generating` precedes `tool.start`.

Replay:

- The `replay_epoch` to send in `session.events.since` is the **session's** (from the snapshot and from every session event). It differs from the `replay_epoch` in `gateway.ready`.
- Result keys: `events, count, latest_seq, last_sequence, epoch, replay_epoch, truncated, snapshot_required, open_requests`. Replayed entries have the same shape as the `params` of a live event. 34 missed events came back contiguous from `last_sequence + 1`.
- A wrong epoch returns `snapshot_required: true, truncated: true, count: 0`.

Approval:

- `approval.request.payload`: `kind:"approval", prompt_id, execution_generation, command, description, choices` (4 entries on this host), `timeout_s`. This host has `approvals.timeout: 60`, so 60 s, not the 300 s default.
- `approval.respond` returns `{status:"resolved", prompt_id}`. Deny left the target untouched and the agent got a "denied by user" tool error. `once` ran the command.
- Two subscribed sockets both receive the request. After one answers, the other receives `approval.settled {prompt_id, execution_generation}`. A late answer returns `already_resolved`, even with an invalid choice.
- A socket that resumes while the approval is pending gets it in snapshot `prompts[]` (same fields as the event payload). `open_requests` was empty.

Media:

- `image.attach_bytes` returns `{attached, path, mime, name, count, remainder, text, bytes}`. The model saw the image (answered its colour).
- **It does not check the bytes on this wire.** 12 bytes of plain text were accepted and stored as `image/png`. The app must validate type and size before sending and must not rely on the server to reject bad images.
- A `gui` session's reply carried `MEDIA:/tmp/hermob-media-test.txt` on its own line at the end of the text, after the agent wrote the file with `write_file`.

## 16. Additions from the app build (2026-11-27)

SRC items come from a read-only pass over the pinned source. LIVE items were seen from the Android app on the emulator against the real gateway, profile `default`.

Slash commands:

- `commands.catalog` result `pairs` is a list of `[key, description]` string pairs, keys start with `/` (SRC `tui_gateway/command_discovery.py:135-138,196`). LIVE: the app's picker listed `/heartbeat`, `/help`, `/hermes-agent` for the prefix `/he`.
- `command.dispatch {name, arg?, session_id?}`, `name` without the slash. LIVE: `/help` returned `type: exec` with markdown `output`. `/model` returned `4001 unsupported_command`. The canonical owner only returns `exec`, `send` or `skill` (SRC `gateway/session_commands.py:252,479,531-533`). For `send` and `skill` the client submits `message` as a normal prompt and shows `display` (SRC, Desktop `use-prompt-actions/slash.ts:405-520`). Not exercised live yet: `send` and `skill`.
- Desktop tries `slash.exec {session_id, command}` first and falls back to `command.dispatch`. The app uses `command.dispatch` only.
- LIVE: a `prompt.submit` whose text starts with `/` is treated as a command by the gateway itself. An unknown one is answered with a reply "Unknown command ..." and no model turn.

Clarify:

- `clarify.request` payload `{kind:"clarify", prompt_id, execution_generation, question, choices[], multi_select, timeout_s?}` (SRC `gateway/session_pending_controls.py:44-52`). LIVE: the card arrived with a question and two choices, one labelled "(Recommended)".
- `clarify.respond {session_id, execution_generation, prompt_id, answer}` returns `{status: resolved|already_resolved, prompt_id}`. LIVE: answering with a choice label resolved it and the agent continued. Empty `answer` means skipped (SRC `:102-103`). A multi-select answer is a JSON array of labels sent as a string (SRC `tools/clarify_tool.py:36-47`). Not exercised live: skip, free text, multi-select.

Session changes:

- `session.mutate` payloads: `rename {title}`, `archive {archived: bool}` (SRC `persistence/authority/runtime.py:66,344-356`). `expected_revision` comes from the snapshot `revision`, from `session.info` events and from the mutate result. LIVE: rename worked twice, archive worked and the chat left the list.
- `session.list` rows carry no `revision` and no `archived`, and there is no parameter to list archived chats (SRC `canonical_sessions.py:189-211`). The app cannot un-archive and says so before archiving.
- `sessions.changed` has an empty payload and is sent at most every 2 s (SRC `tui_gateway/change_watcher.py:461,478`). The app reloads the chat list on it.
- LIVE: the title of a new chat did not reach the app as a `session.title` event on the chat's own socket in one run. The app also reads the title from `session.list scope:live` after a `sessions.changed`.

History:

- A tool row in `session.transcript` has no error flag (SRC `tui_gateway/session_history.py:333-346`). The app shows history tool calls without a result.
- LIVE: the stored text of a user message that had attachments contains the file reference block and an `[Image attached at: ...]` line. The app shows that text as stored.

Media:

- `image.attach_bytes {session_id, content_base64, filename?}` needs a subscribed session, max 25 MiB (SRC `gateway/session_images.py:8-44`). `prompt.submit attachments` is exactly `[{path, mime}]`, max 10, path must be the one `image.attach_bytes` returned (SRC `gateway/session_ingress_media.py:132-163`). LIVE from the app: a png sent this way was seen by the model ("blue").
- `/api/chat/file-upload` returns `staged_upload {install_id, path, profile_home}`, cap 16 MiB, `413` when over, no file type check (SRC `web_routers/uploads.py`). LIVE from the app: a text file uploaded, attached with `file.attach`, and the agent quoted its first line.
- `/api/fs/download`: `403` for sensitive files, `404` for an unknown session, `409` for a live SQLite file (SRC `web_routers/files.py`). LIVE from the app: a 15 byte text file and a 168 byte png downloaded byte-exact into a cache folder keyed by gateway, profile, session and path.
- `/api/audio/transcribe`: 25 MiB cap, `400` when speech to text is off (SRC `web_routers/audio.py:89-149`). LIVE from the app: an AAC (ADTS) recording from the emulator microphone came back as text. The emulator has no real speech input, so the words were noise.
- `voice_turn: true` routes a prompt to the voice chat model (SRC `gateway/session_surface.py:29-52`). The app does not set it: the transcript is reviewed and sent as ordinary text.

Android behaviour that shapes the client:

- LIVE (API 37 emulator): the app process is frozen a few seconds after it leaves the screen and the socket goes silent. Notifications for a finished turn therefore need a foreground service while that turn runs. `session.info` reports `running: false` just before a turn starts, so only `message.complete` is taken as the end.

## 17. The hidden "Bot Chat" of a profile (2026-11-27)

Found because the owner's `animo` chat was missing from the app. `hermes -p animo sessions list` also printed "No sessions found" while `sessions stats` counted 3 sessions.

- Each profile can have one permanent chat titled exactly `Bot Chat`. It is the chat the Desktop "Bots" list opens. It is always hidden, so `session.list` with `scope: live` or `stored` never returns it (SRC `apps/desktop/src/AGENTS.md` "Bot Mode", `persistence/conversation/sessions.py:137`). LIVE: `animo` returned 0 rows in both scopes.
- Lookup: `session.list {title: "Bot Chat", include_hidden: true}`. With `title` the gateway refuses `scope`, `workspace` and `picker` (`invalid_params`, SRC `gateway/session_controls.py:616-623`). Reply `{sessions: [row], scope: "stored"}` or an empty list. LIVE row keys: `id, message_count, resolved_id, root_title, running, session_id, source, started_at, title`. No `preview`, no `last_active_at`.
- Identity is `root_title == "Bot Chat"`, or `title == "Bot Chat"` when there is no `root_title` (SRC `canonical-chat.ts:201-206`). LIVE: on `animo` the row's own `title` was not "Bot Chat" (a long chat compressed into a newer segment), on `default` and `buni` it was.
- `running` in this reply means "mounted on the gateway", not "a turn is in progress" (SRC `session_controls.py:651`). The app ignores it.
- `session_id` is the live tip. `session.resume {session_id}` + `session.transcript` work as for any local chat. LIVE from the emulator on `animo`: history shown, composer enabled. No message was posted into it by the tests.
- The app shows it first in the profile's chat list as "Main chat with <profile>". It never creates one (Desktop's create path has fork guards the phone does not reproduce) and offers no rename or archive for it, because the title is the identity and archiving retires it.
- Other hidden rows are not listed, same as Desktop.
- Probe: `tools/phase0/probe_hidden.py <profile>` (read-only, prints ids, sources and counts).

## 14. Evidence

- Read-only probe: `tools/phase0/probe_readonly.py`. Sends `client.capabilities` (identity only), `gateway.ping`, `runtime.describe`, `profiles.list`, `session.list`, `session.active_list`, `commands.catalog`, `model.options` on native loopback tickets for `default` and `gamu`. It prints shapes only, never tickets, titles or message text.
- Commands run: `hermes --version`, `hermes profile list`, `hermes gateway status`, `hermes webapp --status`, `hermes gateway attach --json` (ticket consumed by the probe, never printed), `ss -ltnp`, `tailscale status`, `GET /api/status`.
- Write tests: `tools/phase0/run_loopback_suite.sh` runs `v5_roundtrip.py`, `v6_replay.py`, `v7_approval.py`, `v8_media.py` and keeps only sanitized captures.
- Server change made with owner approval: `webapp:` block appended to `~/.hermes/config.yaml` (backup `config.yaml.bak-hermob-20261126-194515`), `hermes gateway restart`.
- Not done: no `--start`/`--recover`, no Hermes source change, no plugin install, no bundle build, `.env` and `auth.json` not read.

## 18. Home dashboard reads (2026-11-27)

Both are reads. Neither changes a chat. Probes: `tools/phase0/probe_home.py`, `probe_usage.py`, `probe_live_ids.py`, `home_waiting_turn.py`.

### `session.active_list {}`

- Chats loaded in the gateway process for the socket's profile. SRC `tui_gateway/contracts/sessions.py` `SessionActiveItem`, `tui_gateway/session_registry.py` `_session_live_item`.
- Row keys (LIVE): `current, id, last_active, message_count, model, preview, session_key, source, started_at, status, title`.
- `id` equals `session.list` `session_id` (LIVE, animo: the same id came back from the live list and the Bot Chat title lookup). The app opens a live row directly.
- `status` (SRC `_session_live_status`): `waiting` when the chat is blocked on a server to client request (approval or question), `starting` while the agent is being built, `working` while a turn runs, else `idle`. The contract enum also lists `streaming` and `resuming`.
- LIVE on `default`, one approval turn: `idle` after create, `working` after submit, `waiting` for the whole time the approval was open (50 s), `working` after deny, `idle` after the turn.
- A mounted Bot Chat is listed here with `status: idle`. It is matched to the profile's main chat by id.
- The app treats `starting`, `working`, `streaming`, `resuming` as busy. Any other word draws nothing.

### `model.options {refresh: true}`

- Provider inventory. The app reads only the provider with `is_current: true` (fallback: the one whose `slug` equals the top-level `provider`), and of it only `slug`, `name`, `usage.windows[]`.
- Window keys: `label`, `used_percent`, `resets_at` (ISO with offset), `scope` (`account` or `model`). SRC `tui_gateway/contracts/config_free_tier_control.py` `ProviderUsageWindow`.
- LIVE: without `refresh` the Anthropic `usage` was `null`. With `refresh: true` it carried "Current session" and "Current week". So the app always sends `refresh: true`.
- LIVE: several profiles asked at the same moment came back with no `usage` for most of them. The app asks at most 3 profiles at a time. After the first round it asks one profile per login every 5 minutes (rotating) and shares the answer with the other profiles on that login. Two reads are the same login when the provider `slug` matches and the first window's `resets_at` is within 120 s (LIVE: `resets_at` wobbles by about a second between reads). Idle profiles get `session.active_list` once a minute, busy or waiting ones every 15 s.
- A provider on an API key pool reports `usage.accounts[]` with empty `windows`. The app shows "No plan limit reported", never a bar.
- A read without windows does not say which login it belongs to. The app gives it no card of its own.
- `session.account_usage {session_id}` returns the same numbers as display text lines. Not used: parsing display text would be guessing.

## 19. Gateway restart from the app (2026-11-28)

Added because `gamu` refused its main chat lookup and `session.resume` with `admission_conflict` after a compression that ran through Desktop the night before. The other profiles answered the same calls.

- Route: `POST /api/gateway/restart`, optional query `profile`. Answers `{ok: true, pid, name: "gateway-restart"}` at once and runs `hermes gateway restart --interrupt` in the background (SRC `hermes_cli/web_routers/actions.py:160-166`). `--interrupt` is the forced path: running turns do not block it, they are cut off.
- On a multi-profile host a served profile has no gateway of its own, the restart targets the one multiplexer (SRC `hermes_cli/web_server_gateway.py:583-597`). The app sends no `profile`.
- Repeated requests within the server's cooldown reuse the restart already started and still answer `ok: true` (SRC `hermes_cli/web_server.py:699-740`).
- The gateway serves the Webapp itself, so `/api/status` stops answering while it is down. `GET /api/actions/gateway-restart/status` exists but lives in the same process, so the app does not rely on it. The app polls `/api/status` every 1.5 s: gone then back = restarted, never gone within 45 s = not restarted, not back within 3 minutes = failed.
- App: Settings, "Connection check", one "Restart gateway" button per gateway, behind a confirm dialog that names the host and the consequences.
- LIVE (2026-11-28, emulator, with the owner's go-ahead): the route accepts the native bearer. The app reported "back" 98 s after the confirm. The stored sign-in survived, all 10 links showed connected again without any action, and `gamu` opened its main chat afterwards (the `admission_conflict` was gone). One run only. Not checked: a restart while a turn is running.
