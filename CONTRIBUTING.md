# Contributing to Hermob

Thanks for looking. Bug reports, fixes, translations and documentation for other host setups are all welcome.

## Before you start

- For anything larger than a small fix, open an issue first so we can agree on the approach.
- Security problems do not go in public issues. See [SECURITY.md](SECURITY.md).
- By contributing you agree that your work is licensed under the [Apache License 2.0](LICENSE).

## Setup

You need JDK 21, the Android SDK (platform 37) and, to run the app, a Hermes Agent v0.23.4 gateway prepared as in [docs/server-setup.md](docs/server-setup.md).

```bash
./gradlew test lintDebug assembleDebug
```

All three must pass before you open a pull request.

## Rules that matter here

1. **Do not guess the Hermes interface.** Every endpoint, method, parameter, field, event and error code the app uses is listed in [docs/integration-contract.md](docs/integration-contract.md) with its evidence: `LIVE` (seen on a real gateway) or `SRC` (read in the Hermes source, with file and line). If your change needs something new from the gateway, add it to the contract with evidence in the same pull request.
2. **No mock data in production code.** Fakes belong in tests.
3. **No secrets, anywhere.** No tokens, passwords, tickets, real host names or private chat text in code, fixtures, logs, screenshots or commit messages. Captures used as fixtures must go through `tools/phase0/sanitize_capture.py`.
4. **The security checks stay.** HTTPS only, sign-in required, system trust store only. Pull requests that add a way around them will not be merged.
5. **No analytics, crash reporting or third-party network calls.** The app talks to the gateways the user adds and nothing else.
6. **Keep agents apart.** Data of one gateway or agent (Hermes profile) must never show up under another.

## Code

- Kotlin official style (`kotlin.code.style=official`).
- `core/model` and `core/protocol` stay free of Android dependencies so they can be tested on the JVM.
- New behavior in `core/*` comes with a unit test.
- User-facing text goes in `app/src/main/res/values/strings.xml` and `values-in/strings.xml` (Indonesian). If you cannot translate, say so in the pull request.

## Testing against a real gateway

- Use a test agent, not one with history you care about. Prompts cost model usage and write to that agent's history.
- Title test chats so they are easy to find and delete, for example `[hermob-test] ...`.
- Say in the pull request what you ran and on what (emulator or device, Android version, Hermes version). "Not tested on a device" is a fine thing to write. Leaving it out is not.

## Pull requests

- One topic per pull request.
- Describe what changed, why, and how you checked it.
- Update the docs your change touches (contract, checklist, README).
- UI changes: add before and after screenshots, with private content removed.

## Reporting bugs

Use the bug report template. The most useful things are the Hermob version, Android version, Hermes version, how the gateway is exposed, and the exact steps. Remove host names and tokens from anything you paste.
