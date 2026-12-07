<p align="center">
  <img src="docs/logo.svg" width="128" height="128" alt="Hermob logo">
</p>

<h1 align="center">Hermob</h1>

<p align="center">Your self-hosted Hermes Agent, on your Android phone.</p>

A native Android app (Kotlin, Jetpack Compose) that remote-controls a self-hosted [Hermes Agent](https://github.com/NousResearch/hermes-agent) gateway.

The agent, its tools, memory and history stay on your computer. The phone is a client of the gateway's own WebSocket and REST interface, the same one the Hermes desktop app uses. There is no companion server, no cloud relay and no telemetry.

> Hermob is an independent, unofficial client. It is not affiliated with or endorsed by Nous Research or the Hermes Agent project.

**Status:** pre-release (0.1.0). Needs Hermes Agent v0.23.4 or newer, and should work with the latest Hermes release. Tested on an Android emulator and one physical phone (Galaxy S23). No store listing. Evidence per feature and open items: [docs/implementation-checklist.md](docs/implementation-checklist.md).

## Screenshots

<p>
  <img src="docs/screenshots/home.png" width="200" alt="Home: plan limits and the list of agents">
  <img src="docs/screenshots/chats.png" width="200" alt="Chat list of one agent with search">
  <img src="docs/screenshots/chat.png" width="200" alt="Chat with tool activity and a file the agent attached">
  <img src="docs/screenshots/settings.png" width="200" alt="Settings: gateways, appearance, notifications, storage">
</p>

Home, chat list, a chat with tool activity and an attached file, settings. The gateway address in the last one is a placeholder.

## Features

- Add a gateway by HTTPS address and sign in on the gateway's own page in the browser (PKCE). Tokens are kept in a Keystore-encrypted file
- Agents (Hermes profiles) discovered from the gateway, one connection per agent, chats never mixed between agents
- Home with the provider plan limits the gateway reports, your agents, and recent chats
- Chat list with search, new chat, history paging, rename, archive
- Streaming replies with Markdown (tables, code blocks with copy, safe links), stop, tool activity
- Approval and clarify cards that always show which agent and chat is asking
- Slash commands from the gateway's live catalog
- Send photos and files, receive files the agent attaches (preview, open, save, share)
- Voice notes turned into text by the gateway's speech to text, reviewed before sending
- Offline reading of saved copies, drafts, and a ledger that delivers a message exactly once after a lost connection or a killed app
- Local notifications for a turn you started (no push service)
- Restart the gateway from Settings, behind a confirm dialog
- Light and dark theme, English and Indonesian

## Prerequisites

### On the Hermes host

Hermob does not install anything on the host and needs no plugin. It needs four things from your Hermes setup:

| # | What the host must provide | Why |
|---|---|---|
| 1 | Hermes Agent v0.23.4 or newer (the latest release should work) | The app uses the gateway interface as of v0.23.4. Older versions are not supported |
| 2 | The gateway Webapp listener turned on (`webapp.enabled: true` in `~/.hermes/config.yaml`) | This is the HTTP and WebSocket endpoint the app talks to |
| 3 | The sign-in gate turned on (a `webapp.public_url`, plus a dashboard username and password) | Hermob refuses gateways that do not ask for a sign-in |
| 4 | An HTTPS address the phone can reach, with a certificate Android trusts | Hermob refuses `http://` and untrusted certificates. We recommend Tailscale, see below |

Step by step, with checks and rollback: **[docs/server-setup.md](docs/server-setup.md)**.

### Recommended: Tailscale

We recommend [Tailscale](https://tailscale.com) to connect the phone to the host. It is the only setup Hermob was tested with, and it solves requirement 4 without opening anything to the internet:

- The gateway stays on your private tailnet. No port forwarding, no public address
- Tailscale Serve gives the gateway an `https://<your-node>.<your-tailnet>.ts.net` address with a certificate Android already trusts
- It works from mobile data and from other Wi-Fi networks, not only at home
- The free personal plan is enough

What to do:

1. Install Tailscale on the Hermes host and on the phone, and sign both in to the same tailnet
2. In the Tailscale admin console, turn on MagicDNS and HTTPS certificates
3. On the host, put the gateway behind Serve:

   ```bash
   sudo tailscale serve --bg --https=443 http://127.0.0.1:9120
   ```

4. Use the `ts.net` address as `webapp.public_url` in the Hermes config and as the gateway address in Hermob

Use Serve, not Funnel. Funnel would publish the gateway on the internet.

Another reverse proxy with a publicly trusted certificate should work in principle, but none was tested.

Quick check from the phone's network once the host is ready:

```bash
curl -s https://<your-gateway-address>/api/status
```

It must answer JSON that contains `"auth_required": true`.

There is no switch in the app to accept plain HTTP, a gateway without sign-in, or a certificate Android does not trust.

### On the phone

- Android 8.0 (API 26) or newer
- A browser with Custom Tabs support for the sign-in (Chrome works)
- A network path to the gateway. With the Tailscale setup that means the Tailscale app, signed in to the same tailnet

### Read this before you connect a phone

A signed-in phone can do what the Hermes desktop app can do on that computer: run commands and read files, for every agent. Treat it like an unlocked terminal on the host. The gateway has no per-device sign-out: to cut off a lost phone, change the dashboard password. Details: [docs/security.md](docs/security.md).

## Install

Download the signed release APK (`hermob-<version>-release.apk`) from the repository's Releases page and open it on the phone. Android asks once to allow installing from that source. Or install it over USB:

```bash
adb install hermob-0.1.0-release.apk
```

You can also build it yourself (next section). A self-built APK is signed with your own key, so it cannot update an install of the official one, and the other way round.

Then open Hermob, enter the gateway's HTTPS address, and sign in on the page that opens.

## Build

You need JDK 21 and the Android SDK (platform 37). Either open the project in Android Studio, or use the Gradle wrapper with `JAVA_HOME` and `ANDROID_HOME` set:

```bash
./gradlew test            # JVM unit tests
./gradlew lintDebug
./gradlew assembleRelease # app/build/outputs/apk/release/app-release.apk (minified, about 2 MB)
./gradlew assembleDebug   # debug build, installs next to the release one as app.hermob.android.debug
```

`tools/gw.sh` is a small wrapper that defaults both variables to a user-space toolchain under `~/android` (see [docs/server-setup-wsl.md](docs/server-setup-wsl.md) section 9).

### Signing a release

The repository holds no key. Create your own once and keep it safe, because updates must be signed with the same key:

```bash
keytool -genkeypair -keystore ~/hermob-release.jks -alias hermob -keyalg RSA -keysize 4096 -validity 10000
```

Then put a `keystore.properties` file in the project root (it is git-ignored):

```properties
storeFile=/home/you/hermob-release.jks
storePassword=...
keyAlias=hermob
keyPassword=...
```

With that file present `assembleRelease` produces a signed APK. Without it the APK is unsigned.

## Project layout

| Path | What |
|---|---|
| `core/model` | Scope keys and typed failures. No Android |
| `core/protocol` | JSON-RPC frames, events, request builders, chat reducer, Markdown and `MEDIA:` parsers. No Android |
| `core/network` | REST calls and the gateway socket (OkHttp) |
| `app` | Android app: storage, connection handling, screens |
| `tools/phase0` | Scripts that probed a real gateway, and sanitized captures used as test fixtures |
| `docs` | Server setup, integration contract, architecture, security notes, test plan, checklist |

## Documentation

| Document | What it covers |
|---|---|
| [docs/server-setup.md](docs/server-setup.md) | What the Hermes host needs, how to check it, how to undo it |
| [docs/server-setup-wsl.md](docs/server-setup-wsl.md) | The same steps as they were done on the author's Windows 11 + WSL2 host |
| [docs/security.md](docs/security.md) | What a signed-in phone can do, what is stored where, known limits |
| [docs/architecture.md](docs/architecture.md) | Modules, connection handling, storage |
| [docs/integration-contract.md](docs/integration-contract.md) | Every endpoint, method and field the app uses, with its evidence |
| [docs/test-plan.md](docs/test-plan.md) | How features are checked |
| [docs/implementation-checklist.md](docs/implementation-checklist.md) | What is done, with evidence, and what is not |
| [PRD.md](PRD.md) | Original requirements |
| [AGENTS.md](AGENTS.md) | Rules for coding agents working in this repository |

## Known limits

- Hermes Agent older than v0.23.4 is not supported
- Tested with one way of exposing the gateway (Tailscale Serve)
- No push notifications. The app only tells you about replies to turns you started from the phone, while Android keeps it alive
- No per-device revocation on the gateway side (see above)
- Android only

## Contributing

Bug reports and pull requests are welcome. Start with [CONTRIBUTING.md](CONTRIBUTING.md). The one rule that surprises people: nothing about the Hermes interface may be guessed, it has to be backed by the integration contract.

Please report security problems privately, see [SECURITY.md](SECURITY.md). Everyone taking part is expected to follow the [Code of Conduct](CODE_OF_CONDUCT.md).

## License

Copyright 2026 Tommy Nurwantoro.

Licensed under the [Apache License, Version 2.0](LICENSE). The bundled Nunito font is under the SIL Open Font License 1.1 ([licenses/Nunito-OFL.txt](licenses/Nunito-OFL.txt)). See [NOTICE](NOTICE).

"Hermes Agent" is the name of a separate project by its own authors. Hermob only connects to it.
