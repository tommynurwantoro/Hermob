# Security policy

Hermob holds credentials that give remote control over the computer running Hermes Agent. Security reports are taken seriously.

## Supported versions

Only the latest commit on the default branch is supported. There are no released versions yet.

## Reporting a vulnerability

Please do not open a public issue.

Use GitHub's private vulnerability reporting on this repository: the **Security** tab, then **Report a vulnerability**.

Include what you can of:

- What an attacker can do, and what they need for it (network position, physical access to the phone, another app on the phone)
- Steps to reproduce
- Hermob version or commit, Android version, Hermes Agent version

Remove tokens, passwords and real host names from anything you send.

This is a spare-time project with one maintainer. Expect a first answer within about a week. There is no bug bounty.

## Scope

In scope: the Hermob app and the code in this repository. For example token storage, the sign-in flow, TLS handling, data of one agent leaking into another, handling of files and links sent by an agent.

Out of scope: Hermes Agent itself (report that to its own project), Tailscale, and what a person with an unlocked, signed-in phone can do. That last one is by design, see [docs/security.md](docs/security.md).

## Known limits

Listed in [docs/security.md](docs/security.md). The main one: the gateway has no per-device revocation, so a lost phone is cut off by changing the dashboard password.
