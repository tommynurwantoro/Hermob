# Home dashboard design

Date: 2026-11-27. Status: waiting for owner approval.

## Intent

The owner opens Hermob to do two things: see which agents are running, and jump straight into a chat.
Today home is a list of gateways, and a chat is three taps away (gateway, profile, chat). The new home
is a dashboard for one gateway that answers "what is going on" at a glance and opens an agent's main
chat in one tap.

## Goals

- Claude subscription limit visible on home (session and week, percent used, reset time).
- One tile per agent (profile). Tap opens that agent's main chat.
- The owner can reorder the tiles. The order sticks.
- A busy agent is visible without opening it.
- Chats that wait for the owner are listed on home.
- The last few chats across agents can be reopened from home.

## Non-goals

- Token or dollar cost totals, cron jobs, model switching.
- Syncing tile order or faces to Desktop or another phone.
- Creating, renaming or archiving a main chat ("Bot Chat") from the phone. Unchanged from contract section 17.
- A tablet layout.

## Anti-goals

- A number or status on home that is guessed. If the gateway did not report it, the app shows
  "unknown", never a made-up gauge.
- Any change to the Hermes install. All calls are reads the gateway already offers.
- Home that feels slow because it waits for the slowest agent. Each part fills in on its own.

## Constraints

- No invented endpoints. Everything below was read in the Hermes source and called on the owner's
  gateway on 2026-11-27 with `tools/phase0/probe_home.py` and `tools/phase0/probe_usage.py`.
- One WebSocket per profile. Never send `profile` on an RPC.
- No mock data in production.
- Existing look: `HermobColors`, `Chunky`, `Card`, `Pill`, `Dot`, `AgentAvatar`, `Mascot`, Nunito. Light and dark.
- English and Indonesian strings.

## The page

```
 (mascot) Hermob                 (gear)
 ┌ Claude limit ──────────────────────┐
 │ Session  ███░░░░░  9%   resets 2h  │
 │ Week     █████░░░ 17%   resets Wed │
 │ updated 3 min ago                  │
 └────────────────────────────────────┘
 Needs you (1)
 │ (face) gamu · "Trip plan"        > │
 Agents                        [Edit]
 (animo)   (buni)   (gamu)   (default)
  ● busy
 Continue
 │ (face) animo · "Trip plan" · 2h  > │
 │ (face) buni  · "Notes" · 1d      > │
```

Order top to bottom: header, limit card, Needs you (hidden when empty), Agents, Continue (hidden when empty).
The page scrolls. Pull down refreshes everything.

### Limit card

- Source: `model.options {refresh: true}` on one connected profile. In the result, take the provider
  with `is_current: true` and read `usage.windows[]`: `label`, `used_percent`, `resets_at` (ISO), `scope`.
- Seen live for the owner: two windows, "Current session" 9% and "Current week" 17%, both `scope: account`.
  Hermes can also report "Opus week" and "Sonnet week" (`scope: model`). Draw every window returned, in order.
- One bar per window: label, percent used, time until reset in short form. Bar turns sun at 75%, danger at 90%.
- Without `refresh: true` the same call returned `usage: null` (empty cache). So the app always asks with
  `refresh: true`, at most once every 5 minutes, plus on pull to refresh.
- "updated X min ago" under the bars, from the time the app got the answer.
- Agents on a different login: group profiles by the current provider `slug` plus the window values. One
  card per distinct group, titled with the provider name and, when there is more than one card, the agents
  it covers. For the owner today this is one card.
- No windows (API key login, provider without limits, or `usage.accounts` with empty windows): the card
  says "No plan limit reported for <provider>" in one line. No bar.
- Call failed or agent offline: keep the last numbers greyed with their age. Nothing cached: one line "Limit unavailable".
- Card title uses the provider `name` from the gateway ("Anthropic"), not a hard-coded "Claude".

### Agent tiles

- Grid, 4 per row on a phone, wraps to more rows. Each tile: face (56dp), name under it, one line.
- Status dot on the face:
  - brand, pulsing: at least one live chat of that agent has status `working`, `streaming`, `starting` or `resuming`
  - sun: at least one live chat has status `waiting`
  - none: connected and idle
  - grey face at 50%: not connected
- Source: `session.active_list {}` per profile. Each row has `id`, `status`, `title`, `last_active`,
  `message_count`, `source`, `session_key`. Seen live: animo returned its mounted main chat with `status: idle`.
- Refresh: on entering home, on the gateway's global `sessions.changed` event for that profile
  (debounced 1s), and every 15s while home is visible as a safety net.
- Tap: open that agent's main chat (existing hidden "Bot Chat" lookup, contract section 17).
  If the agent has no main chat yet, open its chat list. The app still never creates one.
- Long press: menu with "All chats", "Change face".
- Default order: the order the gateway returns profiles. New agents land at the end. Removed agents drop out.

### Edit mode

- "Edit" in the Agents header switches to edit mode; the button becomes "Done".
- In edit mode tiles wiggle-free (no animation needed), show a drag handle look, tap does nothing,
  drag moves a tile, others make room.
- Order saved on "Done" and on each drop, in SharedPreferences, keyed by connection id, as a list of profile names.
- Back press leaves edit mode first.

### Needs you

- Rows for live chats whose `status` is `waiting`, across all agents: face, agent name, chat title. Tap opens that chat.
- `waiting` has not been seen live yet (no chat was waiting during the probe). First build step is to
  confirm on profile `default` that a chat with a pending approval reports `waiting` in `session.active_list`.
  If it does not, this section becomes "Running now" (chats with a working status) and the sun dot is dropped.
  Decided fallback, no further question needed.

### Continue

- The 3 most recent chats across all agents by last activity, main chats excluded (the tiles cover them).
- Source: the stored chat list the app already loads per profile (`session.list`), first page only.
- Row: face, agent name, chat title, relative time. Tap opens the chat.

### Header

- Mascot, "Hermob", gear for Settings.
- With two or more gateways: the gateway name becomes a dropdown under the title to switch. With one, nothing extra.
- Small text under the title only when something is wrong: "Offline", "Reconnecting", "Sign in again" (tap to sign in).

## What moves

- Gateway list, add and remove: into Settings, new section "Gateways" at the top.
- No gateway yet: the existing first-run hero (big mascot, "Add gateway") stays as home.
- Profile list screen: removed from the main path. Its face picker stays reachable from the tile long press
  and the chat list header.
- Chat list per agent: reached from tile long press, and from a new list button in the chat header
  (so main chat, then all chats, is two taps).
- Notification taps: unchanged, they open the chat; back goes to home.

## Approaches considered

| Decision | Options | Picked | Why |
|---|---|---|---|
| Limit source | A `model.options` numbers. B `session.account_usage` text lines | A | Real numbers for bars, and no chat id needed. B gives display text only; parsing it would be guessing. B stays unused for now. |
| Waiting status | A `session.active_list` status word. B resume each running chat and read `pending_approval`. C only chats open on this phone | A | One light read per agent. B mounts chats as a side effect. C misses work started from Desktop or Telegram. |
| Connections | All agents connected while home is visible. Or poll one at a time | All connected | Dots stay true. Cost: a few idle sockets while the app is open. |
| Tile tap | Main chat always. Or running chat first | Main chat | Owner's call. Needs you and Continue cover the other chats. |
| Reorder | Edit mode with drag. Or long-press drag | Edit mode | Long press is used for the tile menu, and edit mode avoids accidental moves. |

## Left to the builder

- State shape. Suggested: a `HomeController` owned by `AppViewModel`, holding per-profile link state,
  live rows, recent rows, and the limit snapshot, each as its own Compose state so parts fill in separately.
- Protocol parsing for `session.active_list` and `model.options` goes in `core/protocol` with unit tests
  built from the probe output (sanitised, no titles or previews).
- Whether to reuse the existing `ProfileLink` per profile or add a lighter read-only link. Reuse unless it forces a chat to open.
- Drag and drop: `Modifier.pointerInput` with `detectDragGesturesAfterLongPress` or plain drag in edit
  mode, own code. No new library unless own code proves flaky.
- Connections close when home is left for more than a short grace period (suggest 30s) and the app is not in a chat of that profile.
- Add the two calls to `docs/integration-contract.md` as a new section, with the live findings.

## Calls made after the builder review (designer's calls, not owner decisions)

1. **Limit: every profile, not one.** `model.options {refresh: true}` runs on each connected profile, capped
   at once per 5 minutes per profile. This replaces "on one connected profile" above. Group by provider
   `slug` plus the first window's `resets_at` rounded to the minute (the same login has the same reset
   instant; percent values are not part of the key, so 9% vs 10% never splits a card). A group shows the
   newest read. If this still splits one login into two cards in practice, fall back to grouping by `slug` alone.
2. **Opening a chat from an `active_list` row.** First build step, read-only on `default`: confirm the row
   `id` equals a `session_id` (or `resolved_id`) from `session.list`. Animo's live `id` had the same
   `local-...` form as stored ids, which suggests yes, but it is unconfirmed. The app opens a row only
   through a matching `session.list` row (so read-only still comes from that row's `source`). A live row
   with no match is shown but not tappable.
3. **Main chat in `active_list`.** Home resolves each profile's main chat id up front with the hidden
   lookup and matches live rows by id. A matching row is titled "Main chat" and opens in main-chat mode
   (`botChat = true`).
4. **Back.** `Screen.Chat` gets an origin. Opened from a tile, Needs you, Continue or a notification: back
   goes home. Opened from an agent's chat list: back goes to that list, and back again goes home.
5. **Dot precedence.** `waiting` wins over the working group. A status word the app does not know draws
   no dot (connected, state not claimed) and is logged once.
6. **Tile tap before the main chat is known.** Home runs the lookup for all profiles when it loads and
   reuses the cached answer. Tap while the lookup is still running: tile shows a spinner and opens when
   it lands. Lookup failed and nothing cached: short error on the tile ("Can't reach <agent>"), no
   navigation. Only a successful lookup with zero rows opens the chat list.
7. **Which gateway is home.** The last one used, stored in `AppSettings`. First run after the update: the
   first saved gateway.
8. **Continue source.** Home fetches `session.list` stored scope with limit 20 per profile, cached like the
   chat list. Read-only platform chats are included with the lock mark. Chats already under Needs you
   and main chats are left out.
9. **Small ones.** Tile label is the profile's display name when the gateway gives one, else its name.
   Saved order is deleted when its gateway is removed, like faces.

## Verification

- Unit tests: parsing of both calls, status to dot mapping, order merge (saved order plus new and removed agents), limit grouping.
- Emulator: screenshots light and dark; reorder then restart keeps the order; tile opens the main chat for
  animo, buni, gamu, default; an agent with no main chat opens its chat list; airplane mode shows greyed tiles and aged limit.
- Live on `default` only: one turn that triggers an approval, to confirm `waiting` and the Needs you row.
- Not coverable here: the physical phone.

## Changed after the build (2026-11-27 audit)

- Same login: provider `slug` plus first-window `resets_at` within 120 s, not rounded to the minute.
- Limit: after the first round, one agent per login is asked every 5 minutes and the answer is shared.
- Status poll: every 15 s only for busy or waiting agents, once a minute for idle ones.
- A profile socket closes 10 s after the last screen stops using it.
