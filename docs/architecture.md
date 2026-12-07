# Hermes Mobile: Architecture

Status: strategy approved 2026-11-26, Phase 1 skeleton started (`app`, `core:model`, `core:protocol`). Wire details live in `integration-contract.md`. This document covers how the app is built around them.

## 1. Topology

```mermaid
flowchart LR
    subgraph Phone[Android]
      UI[Compose UI] --> VM[ViewModels]
      VM --> Repo[Repositories]
      Repo --> DB[(Room cache + ledger)]
      Repo --> T[HermesTransport]
      T --> Auth[Auth: bearer + refresh]
      T --> WS[WS pool: one socket per profile]
      T --> HTTP[REST: upload, download, audio]
    end
    WS & HTTP & Auth -->|HTTPS/WSS over tailnet| TS[Tailscale Serve, TLS]
    subgraph PC[Windows PC, WSL2 Ubuntu-22.04]
      TS -->|http 127.0.0.1:9120| GW[Hermes gateway: Webapp listener + session authority]
      GW --> P1[default] & P2[gamu] & P3[8 more profiles]
      GW --- TG[Telegram, cron, Desktop: unchanged]
    end
```

- No companion service, no adapter plugin, no Hermes code changes.
- The phone holds no model keys and runs no agent.
- The only server-side change is enabling the gateway's existing Webapp listener behind Tailscale Serve (`integration-contract.md` 2.2). It needs operator approval.

## 2. Design rules that come from the contract

| Rule | Why |
|---|---|
| One WebSocket per active profile, opened with a profile-bound ticket, and no `profile` param on any RPC | A signed-in socket has host scope: the server would route a request that names another profile (verified live). The ticket only fixes which profile answers a request that names none. So the encoder refuses `profile`, and each socket's bound profile is checked with `runtime.describe` after connect |
| Every key is `(connectionId, profileId, sessionId)` | Session ids are only unique inside a profile on one gateway |
| Every outbound prompt has a persisted `submission_id` before it is sent | Idempotent admission. A retry with the same id cannot run the turn twice |
| The transcript is the truth, events are a cache | Replay retention is 512 frames per session, in memory, lost on gateway restart |
| Feature flags come from `runtime.describe.capabilities` and a successful call | Never from the version string |
| Download paths come only from transcript `MEDIA:` references of the same scope | `/api/fs/download` would serve almost any file the OS user can read |
| Sessions are created with `source: "gui"` and `client.kind: "mobile"` | `gui` is what makes the agent emit `MEDIA:` file references. The client identity stays honest |
| Unknown events and fields are ignored, unknown server requests get `-32601` | The contract has 79 event types and 16 server request kinds, most are Desktop-only |
| The socket is owned by an app-scoped component, not a screen | Leaving a chat must not drop the subscription or cancel a turn |

## 3. Modules

Starts as Gradle modules for the `core` layer and packages for features. Split features into modules only if build time or boundaries demand it.

```text
hermes-mobile/
├── app/                      # Application, navigation, DI wiring, build variants
├── core/
│   ├── model/                # Scope keys, domain types, typed failures. Pure Kotlin
│   ├── protocol/             # JSON-RPC codec, canonical DTOs, event decoding, MEDIA parser. Pure Kotlin + fixtures
│   ├── network/              # OkHttp, auth (PKCE, refresh), ticket mint, socket lifecycle, REST endpoints
│   ├── transport/            # HermesTransport implementation: maps domain calls to protocol + network
│   ├── database/             # Room entities, DAOs, migrations, admission ledger
│   ├── security/             # Keystore-backed credential store, redaction
│   ├── media/                # Upload/download streaming, recorder, Media3 playback, cache LRU
│   └── ui/                   # Theme, markdown renderer, shared components
├── feature/                  # connections, profiles, chats, chat, activity, settings (packages first)
├── tools/phase0/             # Read-only probe and later verification scripts
├── docs/
├── AGENTS.md
├── PRD.md
└── README.md
```

No `server/` directory. Phase 0 found no gap that needs one.

Dependency direction: `feature -> core/ui, core/model` and repositories; `transport -> protocol, network, model`; `protocol` and `model` depend on nothing Android. Compose code never touches `network` or `protocol`.

## 4. Layers

### 4.1 Protocol (`core/protocol`)

- `JsonRpcFrame`: sealed type for request, response, error, event notification, server request. Decoded with kotlinx.serialization, `ignoreUnknownKeys = true`.
- Canonical DTOs only for the methods in `integration-contract.md` section 6.
- `GatewayEvent` decoder: known types to typed payloads, everything else to `Unknown(type, raw)`.
- `MediaReferenceParser`: extracts `MEDIA:` lines from reply text. Pure function, heavily tested, including hostile input.
- Fixtures are sanitized captures from the real gateway (V5 to V8). No hand-invented frames.

### 4.2 Network (`core/network`)

- `AuthClient`: status probe, native PKCE sign-in (Custom Tab + loopback listener), token exchange, refresh with a single-flight mutex.
- `TicketClient`: mints a fresh profile-bound ticket per dial. Tickets are never stored or logged.
- `GatewaySocket`: one OkHttp WebSocket. Handles `gateway.ready`, capability handshake, request/response correlation with timeouts, 15 s ping, 45 s liveness, server-request dispatch.
- `ConnectionSupervisor`: per-profile state machine `disconnected -> probing -> authenticating -> connecting -> ready -> reconnecting`. Backoff 1, 2, 4, 8, 16, 30 s with jitter. Paused while Android reports no network. Stops on `auth_required`.
- A logging interceptor that redacts `Authorization`, cookies, tickets, query strings and bodies.
- Release builds allow HTTPS/WSS only. No custom trust manager anywhere.

### 4.3 Transport (`core/transport`)

Implements the PRD's `HermesTransport` interface. Returns typed results: `Ok`, `Unsupported`, `AuthRequired`, `Offline`, `UnknownOutcome`, `Refused(reason)`.

Mapping, one line each:

| Domain call | Wire |
|---|---|
| `connect` | `GET /api/status`, sign-in or refresh, `GET /api/auth/providers` |
| `discoverProfiles` | `profiles.list` on any ready socket |
| `listSessions` | `session.list` (`live` then paged `stored`) |
| `createSession` | `session.create` with a persisted `request_id` |
| `loadSession` | `session.resume`, older pages via `session.transcript` |
| `stageAttachment` | image: `image.attach_bytes`; other: `POST /api/chat/file-upload` + `file.attach` |
| `submit` | `prompt.submit` with `submission_id` |
| `reconcile` | resend same `submission_id`, else `prompt.receipt` |
| `interrupt` | `session.interrupt` with current `execution_generation`; queued prompt: `prompt.cancel` |
| `answerRequest` | `approval.respond` / `clarify.respond` |
| `events` | per-profile flow of decoded, scope-stamped events |
| `download` | `GET /api/fs/download` or `/api/files/stream` |

A `FakeHermesTransport` exists for previews and unit tests only. It is not reachable from the release variant.

### 4.4 Data (`core/database`)

Room, with the entities from PRD 6.1. Notes specific to this server:

- `Session` stores `revision` and `execution_generation`. `session.mutate` and `session.interrupt` need them.
- `SyncState` stores `(replay_epoch, last_seq)` per session.
- `PendingSubmission` stores `submission_id`, payload hash, `admission_id` once known, and state. It is written in the same transaction as the pending message row, before any network call.
- `Message` ordering uses the server row order and `row_id`, then `seq` for live rows. Timestamps are display only.
- Credentials are not in Room. Tokens live in a Keystore-encrypted store, excluded from backup.

### 4.5 State and UI

Unidirectional: repository flows to ViewModel `StateFlow` to Compose. Reducers for the message timeline are pure functions of `(state, event)` so out-of-order and duplicate frames can be unit tested.

## 5. Key flows

### 5.1 Send

1. Persist message (pending) + `PendingSubmission(submission_id)` in one transaction.
2. Stage attachments. Failure keeps the draft.
3. `prompt.submit`. On result mark `admitted` with `admission_id`.
4. On timeout or socket loss mark `unknown_admission`. Do not resend automatically from the UI layer.
5. On reconnect the supervisor reconciles: resend with the identical `submission_id` (safe, idempotent), then `prompt.receipt`. If still unresolved the bubble shows "Delivery uncertain" with manual actions.

### 5.2 Reconnect

Follows `integration-contract.md` section 10. A connection generation counter is bumped on every dial. Frames tagged with an older generation are dropped.

### 5.3 Profile switch

Switching changes which profile's repositories the UI observes. It does not close the previous profile's socket while that profile has a running or waiting turn. Idle sockets close after a grace period. Drafts, uploads and sends capture their scope at creation and never read "current profile" later.

### 5.4 Approval

Card state machine `pending -> responding -> settled | expired | already_settled`. The respond call carries the `prompt_id` and `execution_generation` from the event. `*.settled`, `request.cancel` or `already_resolved` disables the card. No approve action in notifications.

## 6. Stack

| Concern | Choice | Note |
|---|---|---|
| Language/UI | Kotlin, Jetpack Compose, Material 3 | |
| DI | Hilt | Multi-module graph with app-scoped socket owners justifies it |
| HTTP/WS | OkHttp | |
| JSON | kotlinx.serialization | |
| Storage | Room, DataStore, Android Keystore (AES-GCM) | |
| Media | Media3, Photo Picker, SAF, Coil with an authenticated fetcher | |
| Background | WorkManager for downloads/maintenance only | No permanent socket service |
| Tests | JUnit, coroutines-test, MockWebServer, Room migration tests, Compose UI tests | |

minSdk 26, compileSdk 37.2, targetSdk 37. Pinned in `gradle/libs.versions.toml` from the stable releases on 2026-11-26: AGP 9.5.3 (built-in Kotlin, no `kotlin-android` plugin), Kotlin 2.4.21, Gradle 9.9.2, Compose BOM 2026.11.01. Hilt, Room, OkHttp and Media3 get pinned when their module is created.

`core/protocol` reads JSON through lenient accessors on `JsonObject`, not `@Serializable` DTOs, so a missing, null or wrongly typed field reads as absent and never throws.

## 7. Server deployment (proposed, not applied)

- Tailscale already runs inside WSL and the phone is on the tailnet. Topology A from PRD 10.2 applies with no Windows port forwarding.
- `tailscale serve` terminates TLS with the machine's `ts.net` certificate and forwards to the Webapp on loopback. Not Funnel.
- The existing password provider (`dashboard.basic_auth`) is reused for sign-in.
- Full steps and rollback go in `docs/server-setup-wsl.md` once approved.

Observation, not a change request: the standalone dashboard is currently bound to `0.0.0.0:9119` over plain HTTP. It is password gated, but it is reachable on every interface WSL has. Worth a look independently of this project.

## 8. Limitations carried into the product

- A login is owner-level access to the whole host. No per-device revocation.
- Voice notes are transcribed server side and sent as text. The model does not hear audio.
- Video is transfer and playback only.
- Non-image uploads are capped at 16 MiB and reach the agent as a file reference.
- No push. Notifications are local and only while the app holds a connection. P1 option: the bundled ntfy platform plugin.
- Old pre-gateway chats are read-only until adopted on the host.
- Slash commands: full catalog is visible, only a safe subset executes over this wire.
- If the PC sleeps or WSL stops, the app is offline. WSL keep-alive and boot behaviour still need testing.

## 9. Build environment

Neither Windows nor WSL has a JDK, Android SDK, adb or Android Studio installed. Phase 1 cannot start without them. Proposed: JDK and Android command-line tools inside WSL for builds and unit tests (the repo lives on the WSL filesystem, and Gradle over a `\\wsl.localhost` path from Windows is slow and fragile), plus Android Studio on Windows for the emulator and `adb` to the physical phone. This is an operator decision.

## As built (2026-11-27)

Where the code differs from the plan above, the code is the truth:

- Modules: `core:model`, `core:protocol` (also holds the chat reducer, the Markdown parser and media type rules), `core:network`, `app`. The other planned modules were not split out.
- Wiring is manual in `AppContainer` (no Hilt). Navigation is a sealed `Screen` held by `AppViewModel` (no Navigation library).
- `ProfileLink` is the connection supervisor: one per (gateway, profile), app scoped, reference counted by the screens that need it, reconnects by itself using `NetworkMonitor`.
- `ChatController` owns one open chat: restore from Room, resubscribe and replay after every reconnect, the pending ledger, attachments, slash commands, cards, rename and archive, and the only entry point for downloads.
- Storage: Room (`HermobDatabase`, schema 3 exported) for the ledger, drafts and cached copies. Tokens in a Keystore-encrypted file. Preferences in `SharedPreferences`. Downloaded and outgoing files in the cache directory.
- Media playback uses the platform `MediaPlayer` and `VideoView` on a downloaded copy, not Media3 over the stream route.
- `TurnWatchService` is a `dataSync` foreground service that runs only while a turn started from the phone is in progress and notifications are on.
