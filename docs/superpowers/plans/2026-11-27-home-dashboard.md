# Home Dashboard Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the gateway list home with a dashboard: plan limit card, "Needs you", reorderable agent tiles that open the main chat, "Continue".

**Architecture:** Parsing and pure rules live in `core/protocol` (`Home.kt`) with unit tests. A `HomeController` in the app holds one retained `ProfileLink` per profile and exposes Compose state per part, so each part fills in on its own. `AppViewModel` owns navigation; `HomeScreen.kt` draws.

**Tech Stack:** Kotlin, Jetpack Compose, kotlinx.serialization JSON, existing `ProfileLink` / `GatewayRepository`. No new library.

**Spec:** `docs/superpowers/specs/2026-11-27-home-dashboard-design.md`

## Global Constraints

- No invented endpoints. Only `session.active_list {}`, `model.options {refresh: true}`, `session.list` (existing forms).
- Never send `profile` on an RPC. One socket per profile.
- No mock data in production code.
- A status or number the gateway did not report is shown as unknown, never guessed.
- The app never creates, renames or archives a "Bot Chat".
- Strings in English and Indonesian. No em-dashes in copy.
- No git commits (owner has not asked for any). Build with scratchpad `build2.sh test assembleDebug assembleRelease lintDebug`.
- Limit refresh: at most once per 5 minutes per profile, plus pull to refresh. Live refresh: `sessions.changed` debounced 1s, and every 15s while home is visible. Links released 30s after home is left.

## Findings that replace open points in the spec (2026-11-27, read-only)

- `waiting` is confirmed in Hermes source (`tui_gateway/session_registry.py` `_session_live_status`): the chat is blocked on a server to client request (approval or question). Other words: `starting`, `working`, `idle`. Not yet seen live.
- `session.active_list` row `id` equals `session.list` `session_id` (`tools/phase0/probe_live_ids.py`, animo). Rows carry `source`, so read-only is derived the same way. Live rows open directly.

## Review Focus

1. Profile list fails while offline with a saved copy: tiles still show, greyed, and tap opens the cached main chat.
2. An agent that appears or disappears on the gateway after an order was saved: new at the end, gone ones dropped, no crash.
3. `usage` missing, `usage.windows` empty, or `usage.accounts` only: "No plan limit reported", no bar.
4. `used_percent` outside 0..100 or `resets_at` unparsable or in the past: bar clamped, reset text omitted.
5. Tile tapped twice quickly, or tapped while its lookup runs then another tile tapped: only the last tap navigates.

---

### Task 1: Protocol parsing and rules

**Files:** Create `core/protocol/src/main/kotlin/app/hermob/core/protocol/Home.kt`; Test `core/protocol/src/test/kotlin/app/hermob/core/protocol/HomeTest.kt`

**Produces:**
- `enum class LiveState { WAITING, WORKING, IDLE, UNKNOWN }`
- `data class LiveChat(sessionId, title: String?, source: String?, status: String, lastActiveAt: Double?, messageCount: Long)` with `val state: LiveState`, `fun toSessionRow(): SessionRow`, `companion fun listFromResult(JsonObject): List<LiveChat>`
- `data class UsageWindow(label: String, usedPercent: Double, resetsAt: String?, scope: String?)` with `val fraction: Float` (clamped 0..1) and `fun resetsAtEpochSeconds(): Long?`
- `data class PlanUsage(slug: String, name: String, windows: List<UsageWindow>)` with `val groupKey: String`, `companion fun fromModelOptions(JsonObject): PlanUsage?` (current provider, null when none is current)
- `object HomeRules { fun dot(states: List<LiveState>): LiveState?; fun mergeOrder(saved: List<String>, current: List<String>): List<String>; fun move(order: List<String>, from: Int, to: Int): List<String> }`
- `Requests.modelOptionsRefresh(): JsonObject`

- [ ] Tests: live list parse (status words incl. unknown word, row without id dropped); `dot` precedence (waiting over working, all idle gives null, unknown only gives null); `mergeOrder` (new at end, removed dropped, empty saved keeps gateway order); `move` bounds; usage parse of the live shape, null usage, accounts-only, percent 140 and -3 clamp, bad date gives null; `groupKey` equal for 9% and 10% with the same reset minute.
- [ ] Implement, run `test`, all green.

### Task 2: Settings storage

**Files:** Modify `app/.../data/AppSettings.kt`

**Produces:** `agentOrder(connectionId: String): List<String>`, `setAgentOrder(connectionId: String, names: List<String>)`, `forgetAgentOrder(connectionId: String)`, `lastGateway(): String?`, `setLastGateway(id: String?)`. Order stored as one string joined with `\n` in prefs file `home`.

### Task 3: HomeController

**Files:** Create `app/.../ui/HomeController.kt`

**Produces:**
- `sealed interface MainChat { Unknown; Loading; None; data class Known(row: SessionRow); Failed }`
- `data class AgentState(connected: Boolean?, live: List<LiveChat>, main: MainChat, recent: List<SessionRow>, tapError: Boolean)`
- `data class LimitRead(usage: PlanUsage?, atMillis: Long, stale: Boolean)`
- `class HomeController(scope, container, repository, connectionId, onOpen: (ProfileRow, SessionRow?) -> Unit, onOpenList: (ProfileRow) -> Unit)` with state `profiles`, `loading`, `error: UiError?`, `refreshing`, `agents: Map<String, AgentState>`, `limits: Map<String, LimitRead>`, and `setVisible(Boolean)`, `refresh()`, `tap(profile)`, `move(from, to)`, `dispose()`.

### Task 4: Navigation

**Files:** Modify `AppViewModel.kt`, `Screens.kt`, `ChatScreen.kt`

- `Screen.Connections` becomes `Screen.Home`. `Screen.Chat` gains `fromList: Boolean`. Chat back: list when `fromList`, else home. Sessions back: home. Profiles back: settings. Settings gains a "Gateways" section (cards open the existing gateway page, plus "Add gateway"). Sign-in success lands on home for that gateway. Chat header gains an "All chats" action.
- `homeGateway: ConnectionId?` = last used when still saved, else the first saved.

### Task 5: Home screen

**Files:** Create `app/.../ui/HomeScreen.kt`; strings en + in.

- Limit cards, Needs you, Agents grid (4 columns) with Edit and drag, Continue, gateway switcher for two or more, pull to refresh, hero when no gateway.

### Task 6: Verify and document

- [ ] `build2.sh test assembleDebug assembleRelease lintDebug`: 0 failures, lint 0 errors.
- [ ] Emulator: screenshots light and dark; reorder, restart, order kept; each tile opens the right main chat; long press menu; airplane mode.
- [ ] `docs/integration-contract.md` new section with the two calls; `docs/implementation-checklist.md` entry; copy APK to Downloads.
