# Hermes Mobile — Product Requirements Document

> Native Android companion for self-hosted Hermes Agent.  
> Version: 1.0 · Status: proposed implementation baseline · 26 November 2026  
> Audience: AI coding agent, Android engineer, backend/infrastructure engineer  
> Working title only; independent client, not an official Nous Research product.

## 0. Instructions for the implementing AI agent

Read this entire PRD before coding. Treat P0 as release-blocking, P1 as subsequent release scope, and P2 as optional. Requirements describe product behavior; they are not guarantees about the installed Hermes server's API. The actual server version, Linux distribution, networking mode and profile list are unknown. Do not assume examples are real configuration values.

1. Start with Phase 0 integration discovery. Inspect the installed Hermes release/commit and matching upstream Desktop and gateway code. Produce `docs/integration-contract.md` with verified method names, parameters, auth flow, event schemas, capability matrix, actual profile routing, media path, reconnect semantics and evidence (sanitized fixtures/tests). Pin the tested upstream revision. Never invent upstream endpoints or copy a schema from a different release without checking it.
2. Prefer existing Hermes functionality. Do not create another agent runtime, install an LLM on Android, duplicate Hermes memory, access its SQLite files directly, or modify Hermes core as the default solution. Do not silently change server configuration or upgrade it.
3. Implement an Android transport interface, backed by the verified Hermes protocol. If an essential feature cannot be achieved natively, document the gap and propose a narrowly scoped companion component; keep Hermes authoritative. Do not present unsupported capabilities as working.
4. Build and test with two distinct real profiles, a real Hermes server in WSL, an Android emulator and a physical Android device. Fixtures alone are insufficient to claim integration success. Never include real credentials in fixtures, logs, screenshots or git.
5. Work in vertical slices; maintain `README.md`, `AGENTS.md`, `docs/architecture.md`, `docs/integration-contract.md`, `docs/server-setup-wsl.md`, `docs/security.md` and `docs/test-plan.md`. At each milestone report implementation, test evidence, limitations and outstanding decisions. Do not mark features done on the basis of static UI only.

## 1. Product summary

Hermes Mobile is a chat-first Android client that connects securely to an existing Hermes Agent deployment on a Windows PC running WSL2. A user selects a server and a real Hermes profile, opens or resumes conversations, sends rich messages, monitors agent work, responds to interactive requests and receives generated files. The PC owns execution, model credentials, tools, skills, memory, and session history. The phone is the remote control and messaging experience.

### 1.1 Goals

- One mobile app for multiple Hermes profiles, without a Telegram bot per profile.
- Telegram-like ease of communication, including text, photos, documents, voice notes, video and native attachment previews.
- Desktop-like agent behavior: real sessions, streaming, activity, cancellation and approvals, where supported by the connected release.
- Seamless handoff between Android and Desktop for gateway-owned, resumable sessions, without duplicated execution.
- Secure personal-server access over private networking, including away from home.
- Graceful offline, reconnect, long-running tasks and server-unavailable behavior.

### 1.2 Non-goals

- No social messaging network, contacts, public groups or phone-number sign-up.
- No cloud account or hosted message database required for core chat.
- No Android-hosted Hermes runtime, new LLM orchestration or alternate memory system.
- No full Desktop IDE, unrestricted shell, file manager, arbitrary remote server administration or editing of API keys in P0.
- No guarantee that unrelated Telegram, cron, old WebUI or foreign sessions are writable. Expose history/resume only as the upstream server permits.
- No automatic public exposure of WSL or unauthenticated remote access.

### 1.3 Primary user and jobs to be done

A single self-hosted Hermes operator with multiple specialized profiles (e.g. Personal, Developer, Researcher). They want to send a request from their phone, switch agent without losing the running task, review output, approve an action when needed, and later continue on Desktop. Family/team multi-tenancy is not assumed; Hermes profile separation under one OS account is not an adversarial security boundary.

### 1.4 Product metrics (local QA, not telemetry)

- 100% of profile isolation and authentication acceptance tests pass.
- No duplicate agent execution in tested reconnect/retry and lost-ack scenarios; unknown outcomes are surfaced, never blindly retried.
- At least 99/100 successful normal send/receive cycles on a healthy private network in a controlled soak test.
- Cached conversation opens within 1 second p95; foreground startup to interactive UI within 2 seconds p95 on a documented mid-range test phone (network response excluded).
- Received stream updates rendered within 150 ms p95 on the test phone, excluding network and model generation.
- Foreground reconnect starts within 2 seconds of network restoration when Android reports connectivity; backoff applies thereafter. Report actual measurements rather than promise server latency.

## 2. Scope and release priorities

| Capability | Priority | Definition |
|---|---|---|
| Server connection and secure sign-in | P0 | One or more saved self-hosted connections; one active server in the UI |
| Profile discovery/switching | P0 | Real server profiles, no manually fabricated agent identities |
| Sessions/history | P0 | List, create, resume supported history, rename/archive where supported |
| Rich text chat | P0 | Markdown, code, tables, links, streaming, copy/share, stop |
| Media and files | P0 | Send/receive images and documents; voice notes/audio and video as described below |
| Agent activity | P0 | Working/streaming/tool state, actionable approval/clarify, interruption |
| Offline cache and recovery | P0 | Read cached data; persisted drafts; reconcile sends and active turns |
| Notifications | P0/P1 | P0 local when observable; P1 reliable background delivery via optional push or verified adapter |
| Slash commands/model picker | P0/P1 | P0 supported command catalog; P1 model selection if supported |
| Search and organization | P0/P1 | P0 local session search; P1 remote full text, pinning, tags |
| Scheduled output/cron | P1 | Receive via explicitly verified delivery route; management optional |
| Profile admin, biometric lock, richer artifacts | P1 | Secure, scoped, opt-in |
| Voice conversation, group agent chat, widgets, share target | P2 | Only after core stability |

P0 voice/video/media parity is an explicit product goal. If the installed native gateway lacks one of these, complete a tested compatible integration or report it as a release blocker; an attractive UI with a disabled microphone does not satisfy the requirement. Unsupported STT/vision/TTS providers must be explained separately from transport capability.

## 3. Architecture and integration decision

### 3.1 Recommended topology

```mermaid
flowchart LR
    A[Android app: Compose UI] --> B[Repositories + local cache]
    B --> C[Hermes transport adapter]
    C -->|HTTPS / WSS over private network| D[Private ingress / TLS proxy if needed]
    subgraph PC[Windows PC / WSL2 Linux]
      D --> E[Hermes gateway / compatible remote backend]
      E --> F[Default profile]
      E --> G[Named profile A]
      E --> H[Named profile B]
      F --> I[Hermes runtime + per-profile session store]
      G --> I
      H --> I
      J[Optional scoped mobile adapter] -. messaging-only gaps .-> E
    end
```

One machine gateway can serve several profiles on supported releases; standalone profiles may need their own endpoint. Treat each gateway/profile association as explicit. The diagram describes routing, not physical sharing of profile storage. Keep provider credentials and all agent execution on the PC.

### 3.2 Integration alternatives

| Option | Role | Trade-off |
|---|---|---|
| Native Hermes gateway JSON-RPC + authenticated remote HTTP | Preferred | Closest to Desktop session semantics and tool/approval events; versioned protocol and auth details need validation |
| Community `hermes-mobile` marketplace plugin | Conditional | Rich messaging, voice/files/cards, scheduled delivery; validate trust, profile-specific routing, conversation identity, history, replay and session parity before adopting |
| OpenAI-compatible API server | Not primary | Useful for simple prompt/run workflows; not a substitute for complete Desktop-like profile/session behavior |
| Custom companion bridge | Last resort | Only when a verified gap cannot be solved through supported upstream interfaces; extra deployment and security burden |

Do not automatically send the same prompt through two transports. If a mobile-platform session cannot be mapped to an existing Desktop session, present it as a distinct inbox/session with clear labeling. If adding a bridge, prefer a small stateless authenticated proxy or scoped media/event adapter with a documented contract, not a second agent. No direct database writes. Never parse arbitrary model-generated shell paths as trusted download permissions.

### 3.3 Verified upstream starting points (not complete contracts)

Current upstream documentation describes `/api/ws` and `hermes-gateway-v1` for the shared gateway, JSON-RPC session/prompt operations, single-use tickets for native attach, and authenticated remote dashboard/Webapp access. Exact remote authentication and profile binding vary by release; the local `hermes gateway attach --json` CLI is not a remote Android auth API. Some remote deployments support a provisioned session token; it grants broad dashboard access and must be treated as a password. Use the matching upstream remote Desktop client flow. Do not expose a loopback native ticket issuer over the internet.

Candidate RPC methods documented upstream (verify against installed version and granted capabilities):

| Purpose | Candidate RPC |
|---|---|
| Discovery | `runtime.describe`, `profiles.list`, `gateway.ping` |
| Sessions | `session.list`, `session.create`, `session.resume`, `session.history`, `session.info`, `session.transcript`, `session.mutate` |
| Turn submission/control | `prompt.submit`, `prompt.receipt`, `prompt.cancel`, `session.interrupt` |
| Reconnect/replay | `session.events.since`, `session.active_list` |
| Attachments | `file.attach`, `image.attach_bytes` (legacy variants may exist) |
| Commands/models | `commands.catalog`, `command.dispatch`, `model.options` |
| Interactive requests | JSON-RPC server-to-client requests for `approval` and `clarify`; `approval.respond`/`clarify.respond` only for their documented flows |

Example event names documented upstream include `message.delta`, `message.complete`, `tool.start`, `tool.generating`, `tool.complete`, lifecycle and errors. The client must understand server-originated JSON-RPC requests as distinct from notifications, match IDs, and advertise supported request handlers exactly as required by the pinned protocol. Never claim to handle secret/sudo/terminal requests unless actually implemented; follow the upstream unsupported/withdrawn response behavior.

Read `runtime.describe` before creating a session. Set client label/source only if advertised. Do not impersonate Desktop to bypass a permission policy. Fresh auth tickets are required when appropriate; never reuse a consumed one. Verify authenticated HTTP and actual WebSocket separately. Reconcile using documented receipts, replay cursors and transcript snapshots; do not assume all older releases support these.

### 3.4 Internal Android abstraction (proposed app code, NOT upstream API)

```kotlin
interface HermesTransport {
    suspend fun connect(connectionId: String): ServerCapabilities
    suspend fun discoverProfiles(): List<RemoteProfile>
    suspend fun listSessions(scope: ProfileScope, cursor: String?): SessionPage
    suspend fun createSession(scope: ProfileScope): RemoteSession
    suspend fun loadSession(scope: SessionScope): SessionSnapshot
    suspend fun stageAttachment(scope: SessionScope, input: AttachmentInput): AttachmentRef
    suspend fun submit(scope: SessionScope, draft: OutgoingMessage): SubmissionReceipt
    suspend fun reconcile(scope: SessionScope, pending: PendingSubmission): Reconciliation
    suspend fun interrupt(scope: SessionScope, turnId: String?)
    suspend fun answerRequest(scope: SessionScope, requestId: String, answer: InteractiveAnswer)
    fun events(scope: ProfileScope): kotlinx.coroutines.flow.Flow<TransportEvent>
    suspend fun download(scope: SessionScope, attachmentId: String): DownloadHandle
    suspend fun disconnect(connectionId: String)
}
```

Names/types here are implementation targets. The mapping to actual HTTP/RPC schemas belongs in the integration contract. Domain operations return typed `Unsupported`, `AuthRequired`, `Offline`, `UnknownOutcome` and other explicit failures. Feature flags reflect upstream capability plus successful auth/scope checks, not a hardcoded version guess.

### 3.5 Connection and message sequences

```mermaid
sequenceDiagram
    participant U as User
    participant M as Android
    participant G as Hermes gateway
    U->>M: Add server and authenticate
    M->>G: Discover auth and establish authorized connection
    G-->>M: Capabilities and permitted scope
    M->>G: Discover profiles
    U->>M: Select profile and session
    M->>G: Bind correct profile; resume or create session
    G-->>M: Session and transcript snapshot
    U->>M: Send message / attachment
    M->>M: Persist draft + stable client message ID
    M->>G: Stage media then submit prompt
    G-->>M: Verified admission/receipt when supported
    loop Agent running
      G-->>M: Text delta, tool events, optional request
    end
    opt Approval / clarify
      U->>M: Explicit decision
      M->>G: Respond to exact request
    end
    G-->>M: Terminal state and authoritative transcript
    M->>M: Reconcile cache and render result
```

If disconnected between submit and receipt, check receipt/history/active turn before allowing resubmission. Never infer non-admission from a timeout. Preserve the original local ID and correlation mapping until resolved. When upstream cannot prove status, display “Delivery uncertain — check session” and require explicit user decision. Interrupt applies only to selected session/turn; switching screens never cancels implicitly.

## 4. UX and information architecture

### 4.1 Design principles

Native Material 3 with a clean Telegram-inspired message-first layout, not a clone of Telegram branding. Light/dark themes, dynamic colors optional, minimum 48dp touch targets, accessible contrast and scalable type, screen-reader labels, edge-to-edge with proper keyboard/insets. Default locale follows system; provide English and Indonesian resources. No hidden profile routing; active profile is always visible on chat header and approval cards.

### 4.2 Navigation and screen inventory

- **Onboarding / Add server:** server name, HTTPS URL, auth mechanism discovered from server, test connection, sign in, optional QR for nonsecret connection metadata. No public relay default. Show reachable vs authenticated vs chat-ready independently.
- **Chats (home):** profile switcher at top, profile avatar/accent, search, conversation list with snippet/time/state, new chat FAB, unread count if locally known. Optional “All profiles” grouped view P1. New chat always belongs to explicit profile.
- **Profile picker:** actual server-discovered profiles, current profile indicator, availability, retry/refresh. Rename/avatar aliases stored locally only unless explicit upstream admin action.
- **Chat detail:** back, profile name, session title, connection/agent status, overflow actions; message timeline, tool cards, jump to latest, sticky composer; no forced scroll while reading older messages.
- **Attachments:** bottom sheet for camera, photos, files, voice, video; preview and caption, size error, progress and cancel; full-screen image/video viewer, document card and save/share actions.
- **Activity / tasks:** running, waiting for input, completed, failed or unknown turns; tap into exact session. P0 surface may be a filter in Chats; dedicated tab P1.
- **Settings:** servers, connection diagnostics, theme, locale, cache/storage, notifications, privacy, about/version. Logout/remove server clearly distinguishes local removal from server deletion.

### 4.3 Wireframe (schematic)

```text
CHATS                         CHAT DETAIL
┌────────────────────────┐    ┌────────────────────────┐
│ Hermes Mobile      [+] │    │ ← Developer    [⋮]     │
│ [Developer ▾]   Online │    │ API refactor · Online  │
│ [ Search chats       ] │    ├────────────────────────┤
│ ● API refactor    2m   │    │          Fix the API   │
│   Running • tool use   │    │          error.        │
│ ○ Project planning     │    │ [Working: inspecting]  │
│ ○ Bug investigation    │    │ Found the issue ...    │
│                        │    │ [Code block] [Copy]    │
│                        │    │ [report.pdf] [Save]    │
│                  [+]   │    │ [Approval required]    │
│ Chats  Activity Settings│   │ [Deny] [Allow once]    │
└────────────────────────┘    │ [+] Message... [Mic/➤] │
                              └────────────────────────┘
```

### 4.4 Composer behavior

Multiline input with drafts per session, visible attachment chips, slash-command suggestions from verified catalog, send disabled during invalid input/upload when required. A new unsaved chat draft belongs to a unique local draft ID scoped to profile. Provide explicit queue behavior when agent busy if supported; otherwise explain wait/interrupt. Never silently steer a running turn. Voice note press/hold or tap-to-record, visible elapsed time, cancel, playback before send; request mic permission only on use. Preserve user text on failures.

### 4.5 Rich content requirements

| Content | Send | Receive/render |
|---|---|---|
| Text, Unicode, emoji | Composer | Bubbles; select/copy/share |
| Markdown | Plain input | Headings, bold, lists, quotes, fenced code with copy, tables horizontally scrollable, safe links |
| Image | Android Photo Picker/camera | Thumbnail, zoom viewer, save/share; no automatic external fetch by default |
| Documents/files | Storage Access Framework | Filename, MIME, size, progress, safe external viewer/download |
| Voice note | Record, preview, cancel, send | Waveform or progress, playback/speed, transcript when supplied; actual STT depends on server |
| Audio | Select file | Inline player via Media3; pause/resume |
| Video | Picker, bounded upload | Thumbnail/player, fullscreen, download fallback |
| Agent artifact | N/A | Origin-scoped attachment card, preview appropriate MIME, export/share |
| Tool activity | N/A | Collapsible concise tool name/state/duration; sanitized output, no raw secret data |
| Approval/clarify | Explicit user answer | Native interactive card, session/profile, expiry, result |

Never execute HTML/JS or embed an unrestricted WebView. Render math optionally in P1 with a safe renderer. Do not fabricate delivery/read indicators; use only confirmed semantics. For voice use a server-supported format, e.g. WAV/OGG if the verified adapter supports it; Android codecs/transcoding must be tested. Video analysis is distinct from video transfer and requires server tool support. For images/documents, show clear failure if server provider cannot process input.

Media limits: proposed client defaults 10 MiB image/audio, 16 MiB document/video, maximum 5 attachments per message, always clamp to actual server caps and count limits. These are product defaults, not upstream guarantees. Stream disk/network I/O, avoid loading large files in memory, use safe filenames and MIME allowlists; no base64 logging. Use server-required chunking if available, temporary files, integrity checks where supported, cancellable uploads, no orphan references. Never automatically install APKs or run downloaded artifacts. If server returns an absolute path, resolve only via the authenticated profile/session-aware file API, not arbitrary path access.

## 5. Functional requirements and acceptance criteria

All P0 rows are mandatory for the defined release; upstream-dependent failures must be explicit and not silently bypassed. Each requirement should map to a test ID in the test plan.

| ID | Priority | Requirement | Acceptance criteria |
|---|---|---|---|
| CON-01 | P0 | Add/test/edit/remove named server connection | Valid private HTTPS endpoint connects; incorrect URL, invalid certificate, unavailable server, denied auth, and WS failure have distinct messages. Removing connection does not delete server data. |
| CON-02 | P0 | Secure authentication | Valid credential works; expired/revoked credential prompts reauth; no credential in URL/logs except a strictly required upstream handshake with redaction and TLS; failed cert verification is never bypassed. |
| CON-03 | P0 | Persist server selection | Restart restores last connection/profile only after revalidation; no unexpected fallback to default profile. |
| PRO-01 | P0 | Discover profiles | Two existing named profiles plus default if exposed are discovered from server. Missing or unavailable profile is labeled rather than silently mapped to another. |
| PRO-02 | P0 | Switch profile | History, draft, attachment upload and send remain scoped to original profile. Rapid A→B→A switching never leaks content or sends to the wrong profile. |
| PRO-03 | P0 | Standalone profile handling | If discovered but served separately, show unavailable until correct authorized endpoint is configured; never route to default. |
| SES-01 | P0 | Session list and create | A new session returns a real server ID. Refresh and restart retrieve same server session, including paginated history without duplicates. |
| SES-02 | P0 | Resume eligible session | Android continues a gateway-owned Desktop session; Desktop sees resulting exchange. If session is foreign/read-only, show reason and do not auto-import or fork. |
| SES-03 | P0 | Organize session | Rename/archive only using verified method, with confirmation for destructive actions; unsupported action hidden. Local pin/alias must be labeled local. |
| MSG-01 | P0 | Send text and stream result | Text appears immediately as pending, confirmed when server acknowledges; final output matches server transcript. Preserve Unicode and Markdown. |
| MSG-02 | P0 | Reconcile interrupted network | Lose network before/after admission; reconnect reconstructs turn and deduplicates; unresolved admission remains unknown, no auto-resend. |
| MSG-03 | P0 | Cancel selected run | Stop action affects only targeted session. UI waits for server terminal state, handles already-completed and denied races. |
| MSG-04 | P0 | Concurrent session activity | Run agent A; switch to B and start another supported session. A remains associated with A, including late deltas and cards. If server serializes, expose queue. |
| MSG-05 | P0 | Drafts, copy/share and local search | Drafts survive app restart, search filters cached titles/snippets, copy code preserves exact content; no cross-profile search result by default. |
| MED-01 | P0 | Image/document upload and download | Send a photo and PDF; agent receives real content/reference, not Android-only URI. Download generated PDF/image and verify bytes. |
| MED-02 | P0 | Voice notes and audio | Record, preview, send, and play returned audio; validate server-supported codec. If STT unavailable, display explicit status rather than claim transcript. |
| MED-03 | P0 | Video | Select/upload short supported video and play/download returned file; handle server analysis unsupported separately. |
| MED-04 | P0 | Safe media and artifacts | Cancel mid-upload/download, handle size/unsupported MIME, no arbitrary path traversal; cross-profile artifact request rejected by app and any companion's scope rules. |
| AGT-01 | P0 | Activity display | Distinguish queued, running, streaming, tool running, waiting, terminal and unknown states using actual events. No invented reasoning trace. |
| AGT-02 | P0 | Approval card | Actual server requests display command/description and origin; deny and allow-once reach correct upstream handler; no auto-approval. Duplicate/expired/settled requests cannot trigger another decision. |
| AGT-03 | P0 | Clarify questions | Supported options/text and cancellation reach exact request ID. Unsupported prompts withdraw/fail safely according to protocol. |
| AGT-04 | P0 | Slash command picker | Display live supported catalog or hide if unavailable; do not submit management commands without clear intent/confirmation. |
| OFF-01 | P0 | Offline read and drafts | Airplane mode shows last synced cache and offline banner, permits draft edits, does not falsely report successful send. |
| OFF-02 | P0 | Recovery | App force-stop, network change, gateway restart and ticket expiry do not lose confirmed history. If replay unavailable, reconcile from snapshot and display remaining uncertainty. |
| NOT-01 | P0 | Observable notifications | With permission and observable event, local notification deep-links to exact session. Do not promise reliable background delivery. No content in lockscreen by default. |
| NOT-02 | P1 | Reliable background notifications | Optional push mechanism tested with app not running, token rotation, notification permission denial, and duplicate handling. Agent itself stays on server. |
| CRON-01 | P1 | Proactive agent output | Verified scheduling/delivery route sends an actual cron result and attachment to correct profile/device. Do not assume desktop session and messaging inbox are identical. |
| SEC-01 | P0 | Local data protection | Credential store uses Android Keystore-backed encryption; secrets excluded from backups/logs. Clear-cache and logout remove intended device data. |
| SEC-02 | P0 | Security validation | Reject insecure certificates, unauthorized network access and malformed frames; test cross-scope access, attachment traversal and untrusted links. |
| UI-01 | P0 | Accessible native experience | Dark/light, keyboard/insets, font scaling, screen reader labels, rotation, loading/empty/offline/error states tested. |

## 6. Data, state and synchronization

### 6.1 Source of truth

Hermes is authoritative for profiles, sessions, messages, agent execution, attachments and actual approvals. Android Room is a cache plus local UI metadata/drafts and an admission reconciliation ledger; it is not an independent chat history on the server. Every data record and async request carries connection + profile + session scope where applicable. IDs may collide across gateways or profiles; never use a raw session ID as a globally unique key.

Suggested entities (internal app schema; exact upstream fields mapped in adapter):

| Entity | Key / significant fields |
|---|---|
| ServerConnection | connectionId UUID, label, normalized base URL, authType, serverIdentity if advertised, lastSeen, capability cache; credentials stored separately |
| Profile | connectionId + profileId, serverName, localAlias, avatar, status, endpointRef, lastSync |
| Session | connectionId + profileId + sessionId, title, updatedAt, writable, origin, cachedStatus, historyCursor |
| Message | scope + canonicalMessageId (or temporary local ID), clientMessageId?, role, ordered content blocks, timestamp, server sequence if available, status |
| Attachment | scope + attachmentId, messageKey, mime, sanitized filename, bytes?, checksum?, local cache ref, transfer status; no credentials or permanent signed URL |
| PendingSubmission | scope + clientMessageId, payload ref/hash, createdAt, receipt/turnId?, state, lastAttempt; retained until reconciled |
| Draft | scope or localNewChatId, body, local attachment refs, updatedAt |
| AgentTurn | scope + turnId, state, last event cursor, tool summaries, terminal reason |
| InteractiveRequest | scope + requestId, kind, sanitized payload, expiry?, state; avoid persisting secrets |
| SyncState | scope, cursor/token, lastSyncAt, server instance generation if available |

Room migrations must preserve drafts/pending ledger. Use transactional upserts. Cache timestamps distinguish local creation and confirmed server time. Use stable sorting defined by upstream sequence/order rather than timestamp alone. On account/endpoint identity change, require explicit reconnect; do not show previous server history as newly authenticated history. Use cache LRU for media with proposed 256 MiB default; never delete outstanding uploads/drafts without confirmation.

### 6.2 State machines

```text
Connection: disconnected → probing → authenticating → connecting → ready
                         ↘ auth_required / incompatible / offline / error
ready → reconnecting → ready | auth_required | offline

Outbound: draft → staging → submitting → admitted → completed / failed / cancelled
                   ↘ failed      ↘ unknown_admission → reconciled / manual resolution

Turn: queued → running ↔ streaming / tool_running / waiting_for_input
     → completed | failed | cancelled | unknown

Interactive request: pending → responding → settled
                      ↘ expired / withdrawn / already_settled
```

Statuses are UI domain states, not claims that upstream names match. Only set `admitted` on reliable server confirmation. No automatic replay of side-effecting requests on reconnect. Retry reads with bounded exponential backoff (1, 2, 4, 8, 16, up to 30 seconds plus jitter), pause when connectivity unavailable, refresh auth/ticket as required. Only use actual protocol heartbeat/ping semantics. Avoid aggressive polling and repeated server-start attempts. On reconnect, fetch missing events if supported; otherwise refresh transcript + active state. Apply stream deltas in sequence and reconcile authoritative snapshots. Deduplicate IDs/events and reject late events whose connection generation/scope no longer matches, except events intentionally subscribed for background sessions.

### 6.3 Offline and lifecycle

- Offline P0: cache read, drafts, cached media, manual retry after verifying admission; no silent offline queue that later executes high-impact agent tasks. Pending unsent drafts stay visible.
- Use `ConnectivityManager`/network callbacks, structured coroutines, lifecycle-aware collection, cancellable UI subscriptions. Transport ownership must not be tied to a single chat screen. Connection pool bounded by server/profile needs; close unused sockets deliberately, never interrupt underlying turn implicitly.
- Android may suspend or kill processes, particularly during Doze. Agent tasks remain server-owned where verified; reconnect and reconcile when foregrounded. Do not promise continuous sockets or real-time notification under all OEM conditions.
- WorkManager for deferrable maintenance/download retries when appropriate, not a permanent WebSocket or guaranteed immediate push. Foreground service only for legitimate user-visible ongoing operation, with correct service type and Android-version restrictions. No battery optimization bypass as standard setup.

## 7. Notifications and proactive delivery

P0 is self-hosted and cloud-free for chat. Local notification only when app can observe a verified completion, approval or error event, including while a supported active operation is running. Use Android 13+ notification permission, channels for approvals/results/connection, unique immutable PendingIntents with exact session scope, per-profile mute; hide message text by default on lockscreen. On tapping, reauthenticate and verify current request before showing actions. Do not put approve buttons on the lockscreen.

P1 options require a decision and test: optional FCM (reliable platform push where available, requires Google infrastructure and sender credentials held server-side), or a supported self-hosted notification service such as ntfy/UnifiedPush with a compatible distributor. A push payload carries opaque connection/profile/session/event identifiers only, not transcripts or secrets. Authenticate fetch after tap. If neither is configured, label notification behavior foreground/best-effort. Scheduled Hermes cron output needs explicit destination mapping and confirmed transport delivery; do not assume default mobile socket gets cron events. No dependence on Telegram for core app.

## 8. Security and privacy

The connected Hermes agent can access tools, files and commands on the server. Treat server credentials as privileged remote-control credentials, not ordinary chat tokens.

- Default deployment: Tailscale/private VPN with restrictive ACL, plus HTTPS/WSS with normal certificate validation. LAN-only alternative requires trusted network, TLS, firewall, and auth. No router port forwarding, Tailscale Funnel, UPnP, or unrestricted public binding as defaults.
- Require server authentication even over VPN. For a personal installation, use a verified token provider or password flow only on trusted private network; prefer OAuth/OIDC with system browser and PKCE where the upstream supports it for broader access. Do not treat a deployment-wide session token as profile-scoped. Never expose a full-access dashboard token to untrusted users.
- Android secrets: Android Keystore-generated keys + authenticated encryption in private storage, no hardcoded tokens, no clipboard persistence or screenshots of credentials by default, backup exclusion, redact HTTP headers/tickets/query params and raw payloads. No telemetry, analytics or crash report uploads by default. Optional biometric app lock P1 (not a substitute for server auth).
- HTTPS/WSS only in release; debug cleartext may be explicitly restricted to local test endpoint in a separate build variant with no production credentials. Never trust all certificates, ignore hostname checks, or implement ad hoc TLS.
- Validate source URL, scheme, TLS, and same trusted origin for artifact transfer; do not follow redirects carrying credentials to other origins. Do not auto-fetch untrusted remote images/link previews. User opens external links with explicit action. Render Markdown as sanitized content; no remote script execution.
- All operations route with immutable originating scope. Profile separation in Hermes under one OS user is organizational, not sandboxing: a profile with terminal access can potentially access other profiles. For mutually untrusted users require separate OS users/VMs and separately authorized gateways; out of scope.
- Companion bridge, if any: explicit allowlist of RPCs, per-device revocable token, least-privilege scope checked server-side, no arbitrary shell/URL proxy/absolute file access, realpath + symlink/traversal controls for media, quotas/rate limits, bounded payload and audit metadata without content. Never infer authorization from a client-supplied profile string.
- Approval cards always display target profile/session and action. Deny or approve only from an explicit tap, using real server choices; no default allow, no auto-repeat; allow-always excluded from P0 UI unless specifically requested and safely verified. Never fabricate approval resolution. Unsupported sudo/secret prompts follow upstream withdrawal/error behavior.
- Device removal/logout: revoke credential server-side if supported; distinguish local logout from server revocation; provide documented credential rotation if shared token. Clear cached conversations/media and pending sensitive state on explicit erase. Keep model/provider keys exclusively on server.
- Review upstream plugin source/license and pin a commit before enabling community Mobile Adapter. Do not enable wildcard allowed users; use device-bound tokens/allowlist and verify exact routing. If plugin is unnecessary, do not install it.

## 9. Recommended technical stack (proposed)

| Layer | Technology |
|---|---|
| App | Kotlin, native Android, Jetpack Compose, Material 3 |
| Architecture | Unidirectional data flow, ViewModel, repositories, Coroutines + Flow; simple modular boundaries |
| HTTP/WebSocket | OkHttp, Kotlin serialization; typed JSON-RPC envelope with unknown-event tolerance |
| Persistence | Room, DataStore for nonsensitive preferences, Keystore-backed credential store |
| Dependency injection | Hilt (or lightweight manual DI if complexity is low; document selection) |
| UI/media | Coil with controlled authenticated fetcher; Android Media3; Photo Picker/SAF; AudioRecord/MediaRecorder with verified codec; safe Compose Markdown renderer |
| Jobs/notifications | WorkManager, NotificationManager/AndroidX; optional P1 push provider |
| Build | Gradle Kotlin DSL, version catalog, reproducible pinned dependencies; CI Gradle build and lint |
| Testing | JUnit, kotlinx-coroutines-test, MockWebServer WebSocket, Room migration tests, Compose UI tests, real-server E2E |

Proposed minSdk 26 (Android 8); validate dependency support and current targetSdk/Play requirements at implementation time. Use current stable toolchain versions verified by the coding agent, not guessed version numbers. Start with APK sideload for personal use; Play Store distribution optional. Use app ID such as `com.example.hermesmobile` only as a placeholder; owner decides final namespace/branding. Do not imply official affiliation.

### 9.1 Suggested repository structure

```text
hermes-mobile/
├── app/                         # Navigation, application, DI
├── core/
│   ├── model/                   # Scope, message blocks, typed states
│   ├── protocol/                # JSON-RPC codec, capability mapping, fixtures
│   ├── network/                 # HTTPS, WS, auth, connection lifecycle
│   ├── database/                # Room cache, ledger, migrations
│   ├── security/                # Credential storage, redaction
│   ├── media/                   # Upload/download, recording/playback
│   └── ui/                      # Theme, shared components
├── feature/
│   ├── connections/
│   ├── profiles/
│   ├── chats/
│   ├── chat/
│   ├── activity/
│   └── settings/
├── server/                      # Optional only after integration decision
├── docs/
│   ├── architecture.md
│   ├── integration-contract.md
│   ├── server-setup-wsl.md
│   ├── security.md
│   └── test-plan.md
├── README.md
└── AGENTS.md
```

Feature modules may start as packages to avoid overengineering; keep domain/protocol/transport separate and testable. Never make network calls directly from Compose UI. Use fake transport for previews and deterministic tests only; release production path must use real Hermes.

## 10. WSL2 deployment and connection runbook

### 10.1 Phase 0 inspection (read-only first)

Run inside the actual WSL distro as the Hermes owner (commands illustrative; check `--help` if unavailable):

```bash
hermes --version
hermes profile list
hermes status
hermes gateway status
hermes gateway attach --json
hermes webapp --status
ss -ltn
```

`gateway attach --json` may return ephemeral auth material: inspect privately and redact before logging/sharing. Do not use `--start` or `--recover` until operator authorizes process changes. Check whether the server uses gateway-owned Webapp, legacy `hermes serve`/dashboard, standalone profiles, or another architecture. Inspect matching upstream docs and source. Record only sanitized version, capability and routing evidence.

From Windows PowerShell, inspect `wsl -l -v` and the current WSL network configuration (NAT or mirrored mode, firewall). Determine whether Tailscale runs inside WSL, on Windows host, or neither. Test WSL lifecycle and boot behavior. Do not assume Android can access Windows localhost forwarding or that WSL NAT IP is stable.

### 10.2 Recommended private network topology

Preferred A: Tailscale directly in WSL if supported by host/network setup and authorized by owner. Configure gateway or TLS reverse proxy to be reachable only via approved tailnet path. Use Tailscale HTTPS/private Serve or an equivalent private TLS proxy only after validating WebSocket upgrades, Host/Origin guard and upstream auth. Do not use Funnel (public exposure).

Alternative B: Tailscale on Windows host; forward private ingress to WSL using verified mirrored networking or an explicit host-side reverse proxy/forwarder. Restrict Windows/Hyper-V firewall and tailnet ACL to approved devices. If NAT forwarding depends on the WSL IP, document refresh after reboot or use a more stable proxy/mirrored arrangement. Never assume `localhost` on Android reaches WSL.

If local-only LAN access is preferred, use trusted LAN address plus valid TLS and firewall. Avoid self-signed certificate bypass; provision trusted certs appropriately. The Android app stores stable server DNS/HTTPS URL, not changing WSL IP.

### 10.3 Hermes server setup (version-dependent; illustrative only)

For a release with gateway Webapp support, upstream documents `hermes config set webapp.enabled true` and `hermes gateway restart`; inspect supported `webapp.host`, `webapp.port`, auth provider and public URL configuration before enabling remote access. Webapp often defaults to port 9120; legacy dashboard often defaults to 9119. Ports are not fixed app assumptions. For legacy remote backend, docs describe `hermes serve` or dashboard server with authenticated remote bind; use installed CLI help and matched release docs to determine correct service. Do not create a duplicate owner/gateway on a profile already served.

For private-network token auth on supported releases, upstream documents `HERMES_DASHBOARD_SESSION_TOKEN`; provision a random secret in protected server storage, never in this repo or command history. Username/password provider is another option for private LAN/VPN if supported; follow upstream configuration and verify authentication is active. Do not use a token as an LLM key or assume a local attach ticket works remotely. No server config edit or restart without explicit operator consent.

For a community adapter fallback, review and pin the plugin; install only after approval, allocate non-conflicting ports/route mappings per actual deployment, and verify correct profile, allowlist and TLS. Upstream marketplace describes default loopback port 8787, token auth in first frame, media chunking and pairing. These are plugin-specific, not native Desktop protocol. Keep adapter private behind TLS proxy. Never enable permissive all-users mode in production.

### 10.4 Connectivity verification

1. From WSL, verify intended Hermes owner/service is ready and profiles listed; ensure existing Telegram/Desktop use remains intact.
2. From Windows, verify private route to WSL/ingress; confirm firewall rules restrict intended access.
3. From Android on home Wi-Fi and mobile data with Tailscale, verify trusted HTTPS and authenticated endpoint; check WS upgrade, profile discovery, send and reconnect. Test unauthorized device is blocked.
4. Verify restart behavior after Windows reboot/WSL shutdown. Configure systemd/user service or a documented Windows startup task to start the correct distro/service if needed; do not run duplicate service owners. PC must be awake, WSL running, and network available. If PC is off, Android shows offline, not fake completion.
5. Record exact operator steps, rollback commands, service status/log locations and a safe diagnostics checklist in `docs/server-setup-wsl.md`. Do not log secrets or raw chat.

## 11. Error handling and diagnostic UX

| Failure | User-visible message / action |
|---|---|
| DNS / timeout / offline | Server unreachable; check Tailscale, PC power and WSL/service status; retry |
| TLS/hostname error | Secure connection could not be verified; correct URL/certificate; no bypass |
| HTTP success but WS blocked | Server reachable, chat connection rejected; inspect auth ticket, reverse proxy upgrade, Host/Origin and version |
| Auth invalid/expired/revoked | Sign in again; no endless unauthorized retries |
| Profile not served / removed | Profile unavailable; refresh or configure correct gateway; do not switch automatically |
| Protocol unsupported | Explain server version/capability mismatch; show safe diagnostic details; never simulate success |
| Busy/queued | Show actual queue state; allow cancel if supported |
| Admission unknown | Check server session/receipt; explicit manual resolution; never auto-resend |
| Agent/provider error | Show sanitized error and recoverability; do not expose keys or raw trace |
| Attachment expired/oversized | Reattach/download again, show actual limits, retain draft |
| Approval expired/answered elsewhere | Refresh status; disable actions; never retry decision blindly |

Diagnostics page: connection URL (no secrets), server/version if known, HTTP/auth/WS state, last successful sync, capability flags, profile route, recent sanitized error codes and copy-safe report. Distinguish mobile transport vs model/provider issues. No full transcript export without explicit user action.

## 12. Implementation milestones and handoff gates

| Phase | Deliverables | Exit criteria |
|---|---|---|
| 0 — Integration spike | Version inventory, upstream source mapping, actual auth/profile/session/media tests, decision record | Two profiles and native session round trip proven; voice/video/download/approval paths verified or gap documented; no server migration without approval |
| 1 — Android foundation | Gradle project, modules, theme, navigation, credential store, transport codec, fake server | Build/lint/tests pass, invalid TLS rejected, real server HTTP + WS/auth test, profile list |
| 2 — Core chat | Session list/create/resume, rich text, streaming, stop, scoped drafts/cache | Real A/B profile isolation, Android↔Desktop session handoff, network loss and lost-ack tests |
| 3 — Rich chat & interactive agent | Image/file/audio/voice/video, artifact download, tool cards, approvals/clarify, command catalog | Real media round trips, actual interactive requests, no duplicate decisions or cross-scope files |
| 4 — Resilience & packaging | Offline/reconnect, lifecycle, notification P0, security QA, WSL runbook, release APK | All P0 tests pass; documented residual server limitations; install APK and physical-device tests |
| 5 — P1 enhancements | Reliable push, cron delivery, organization/search, optional model/admin and biometric controls | Separate acceptance evidence for each capability; opt-in dependencies disclosed |

No calendar estimate is committed. Scope and implementation effort depend on Phase 0 findings, especially media and remote session parity. Do not block all frontend work on unsupported optional capabilities, but do not release P0 claiming parity until mandatory criteria pass.

## 13. Testing strategy

- Unit: scope key equality, JSON-RPC requests/results/errors/notifications, server-initiated requests, unknown events, malformed/oversized frames, reducers for ordered/out-of-order deltas, media metadata and safe URL validation, state transitions, redaction and retry classification.
- Integration: MockWebServer authenticated HTTP/WS; ticket reuse rejection, reconnect/replay, lost ack before/after send, duplicate event delivery, delayed result from profile A while viewing B, cancel race, stale approval, credential rotation, redirect and invalid TLS, upload interruption, Room migrations.
- Real server: two distinct Hermes profiles with recognizable nonsecret test identities; new session in Desktop then resume on Android, create Android then resume Desktop; verify actual history and agent scope. Exercise text/Unicode/code, image/PDF, recorded voice, audio/video, artifact retrieval, approval deny/once on harmless test request, clarify; ensure existing Telegram integration is unaffected. Do not use destructive shell commands to test approval.
- Physical Android: Wi-Fi ↔ mobile data, Tailscale connect/disconnect, WSL shutdown/restart, process death, rotation, screen lock, battery saver/Doze, notification denied, media permission denied, large file and low disk, TalkBack and font scaling. Use test profiles and synthetic attachments.
- Performance: measure startup/cache/render targets on named device; soak with 100 controlled message cycles, bounded cost using test provider where possible, no real customer data. Document network/server latency separately from UI performance.
- Security: credential leak scan, Android backup rules, wrong profile/session/file IDs, malicious Markdown/links, directory traversal/symlinks on companion, unauthorized device, token revocation, TLS and firewall. Verify no secrets in crash/diagnostic reports.

## 14. Definition of done and delivery package

Release candidate includes:

- Android Studio/Gradle source repository; pinned build dependencies; debug and signed release APK (signing credentials supplied/retained by owner, never committed), AAB optional.
- README with build/install/onboarding; `.env.example` only if server component exists; exact WSL deployment and rollback instructions; capability/version matrix; architecture and integration contract; explicit license inventory and third-party attributions.
- Automated test suite and CI commands (`./gradlew assembleDebug`, `./gradlew test`, `./gradlew lint`, instrumented test command appropriate to project); real-device test report with sanitized evidence and screenshots.
- P0 acceptance table marked pass/fail with evidence; release notes listing known unsupported server/provider features; no mock production responses, fake success state, or credentials in repo.
- Working Android app that discovers actual Hermes profiles, preserves scope, resumes supported sessions, sends/receives rich messages, handles real approvals, recovers after disconnect and can be reached through private network from mobile data.

## 15. Open decisions and assumptions

| Decision | Proposed default / unknown |
|---|---|
| App name, namespace, icon, branding | Hermes Mobile placeholder; owner to decide final branding |
| Android stack | Kotlin + Compose, minSdk 26, APK sideload first |
| Server topology | Existing Windows PC + WSL2; distro/version/network mode not inspected |
| Networking | Tailscale private access + TLS recommended; exact installation and DNS unknown |
| Hermes release | Unknown; Phase 0 mandatory; match upstream release/commit |
| Transport | Native gateway first; adapter/bridge conditional on evidence; no automatic fallback |
| Authentication | Verified private-network upstream auth; token/password/OIDC depending on installed release |
| Session parity | Required for gateway-owned writable sessions only; Telegram/platform sessions need verified mapping |
| Background notifications | P0 observable local only; P1 push is optional and requires privacy/infrastructure decision |
| Profile management | Discover and select existing profiles in P0; server profile creation/config editing deferred |
| STT/TTS/vision/video | Existing server capabilities, provider setup and costs unknown; detect and display honestly |
| Device compatibility | Android phone primary; tablet polish P1; test actual phone(s) |

## 16. Upstream references

Reviewed 26 November 2026. Upstream documentation is rolling; verify against installed revision. These references are starting points, not a claim that the user's PC already exposes these interfaces.

1. Hermes Desktop — https://hermes-agent.nousresearch.com/docs/user-guide/desktop
2. Programmatic Integration (JSON-RPC, events, reconnect and client request handling) — https://hermes-agent.nousresearch.com/docs/developer-guide/programmatic-integration
3. Web Dashboard and remote authentication — https://hermes-agent.nousresearch.com/docs/user-guide/features/web-dashboard
4. Profiles — https://hermes-agent.nousresearch.com/docs/user-guide/profiles
5. Gateway Internals — https://hermes-agent.nousresearch.com/docs/developer-guide/gateway-internals
6. Multi-connection Desktop — https://hermes-agent.nousresearch.com/docs/user-guide/multi-connection-desktop
7. CLI commands — https://hermes-agent.nousresearch.com/docs/reference/cli-commands
8. Telegram messaging reference — https://hermes-agent.nousresearch.com/docs/user-guide/messaging/telegram
9. Deliverable mode — https://hermes-agent.nousresearch.com/docs/user-guide/features/deliverable-mode
10. Community Hermes Mobile Adapter listing — https://hermes-agent.nousresearch.com/marketplace/hermes-mobile
11. Hermes Agent source (inspect matching tag/commit, especially `apps/desktop`, `apps/shared`, `tui_gateway`, `gateway`) — https://github.com/NousResearch/hermes-agent
12. Android background work — https://developer.android.com/develop/background-work
13. Android Keystore — https://developer.android.com/privacy-and-security/keystore
14. Tailscale Serve — https://tailscale.com/kb/1312/serve

---

**First task for the coding agent:** implement only Phase 0 discovery and submit a verified integration decision before choosing a full implementation strategy. Then build a real end-to-end profile → session → text response vertical slice before polishing rich chat UI. Preserve the current Hermes server and existing integrations.
