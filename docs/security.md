# Hermob: Security Notes

What the app protects, how, and what it does not. Status words: **tested** (automated test or device run, see `implementation-checklist.md`), **built** (in the code, not separately proven).

## What is at stake

A signed-in phone can do what the Hermes desktop app can do on that computer: run commands, read files. The tokens on the phone are remote-control credentials for the host, for every profile. The gateway has no per-device revocation: to cut off a lost phone, change the dashboard password (that ends its refresh) and restart the gateway if in doubt.

## Transport

- HTTPS and WSS only. `http://` addresses are refused in every build variant, cleartext is off in the manifest and the network security config. **tested** (emulator, unit test)
- System trust store only. No custom trust manager, no hostname verifier, no certificate pinning override. An untrusted certificate is a TLS failure and nothing is sent to that server, including the bearer. **tested** (`TlsRejectionTest`)
- Redirects are not followed, so a bearer cannot be carried to another origin. **tested** (`HermesHttpTest`)
- The WebSocket ticket travels as a subprotocol entry, never in a URL. It lives 30 s and is single use.
- A gateway that reports no sign-in requirement is refused. **built**

## Credentials on the phone

- Tokens are stored in one file under `noBackupFilesDir`, encrypted with AES-GCM under a key generated in the Android Keystore. **tested** for persistence across reinstall-in-place; the encryption itself is **built**
- Backup and device transfer are off for every storage domain (`allowBackup=false`, data extraction rules).
- The password is typed only into the gateway's own page in the browser (Custom Tab). The app never sees it.
- The app writes no logs. `Tokens` and `SavedConnection` print as "redacted". There is no HTTP logging interceptor.
- No analytics, no crash reporting, no third-party SDK.

## Profile and session isolation

The gateway does **not** refuse a request that names another profile on a signed-in socket (found live in Phase 0). Isolation is therefore the app's job:

- One socket per profile, opened with a ticket minted for that profile. After it opens, `runtime.describe` must match the profile's path or the socket is dropped. **tested** on device for the normal case
- `JsonRpc.request` refuses to encode any `profile` parameter, and no request builder has one. **tested** (unit tests)
- Every cached row is keyed by gateway + profile + session. Queries never match on a session id alone. `ChatStore` is constructed with its scope and cannot be asked for another one.
- Search looks only at the chat list of the profile on screen.

## Files

- Downloads: `/api/fs/download` serves almost any path the host user can read. The app only ever requests a path that a reply in the same chat announced with a `MEDIA:` line (`ChatController.loadMedia` checks this), and always sends that chat's profile and session id. The `MEDIA:` parser rejects relative paths, `..` segments and control characters. **tested** (parser tests; device run for the normal case). The path is never typed by the user.
- Local file names are reduced to a safe last segment. Files land in a cache folder derived from a hash of gateway, profile, session and path. **tested**
- Pictures are decoded only when their first bytes are a known image type, whatever the name says.
- Nothing downloaded is opened or run automatically. Android packages and scripts get no "Open" button, only Save and Share.
- Sharing uses a `FileProvider` limited to the two cache folders, one file per grant.
- Uploads are copied into the app's cache first, checked for size (10 MiB images, 16 MiB other files, 5 per message) and images are verified by their first bytes, because the gateway stores whatever bytes it gets as an image. **tested** for the sniffing, device run for the normal case

## Content from the agent

- Replies are rendered as native text. No WebView, no HTML, no script. Raw HTML stays visible as text. **tested**
- Only `http`, `https` and `mailto` links are links. Tapping one shows the full address and asks before opening it. Images in Markdown are never fetched.
- Approvals and clarify answers are sent only from a tap on a card that shows profile and chat. The phone offers "Deny" and "Allow once" only. `sudo` and `secret` requests from the server are declined with `-32601`.
- A prompt whose delivery is unknown is resent only with the same `submission_id`, which the gateway treats as the same admission. **tested** on device

## Notifications

- Off until the user turns them on. Text is generic ("a reply is ready") plus the profile name. Never a message, a command or a chat title. No action buttons.
- The tap carries gateway id, profile and session id. The view model checks that the gateway is still saved and the profile still known before it opens anything. `MainActivity` is exported (it is the launcher), so another app could send the same intent: the worst it can do is open a chat the user already has.
- The foreground service runs only while a turn started from the phone is in progress, shows an ongoing notification, and stops after 15 minutes at most.

## Known gaps

- Not tested on a physical device. No instrumented tests.
- No app lock (biometric) yet. Anyone holding the unlocked phone has the app's access.
- No screenshot protection (`FLAG_SECURE`) on chat screens.
- Oversized frame handling is not tested.
- The cached chat copies in Room are not encrypted beyond Android's file-based encryption. "Clear saved copies" and "Remove this gateway" delete them.
- Removing a gateway deletes local data only. The sign-in stays valid on the host until it expires or the password changes.
