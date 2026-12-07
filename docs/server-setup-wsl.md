# Server Setup (WSL2)

What Hermob needs on the Hermes host, what was changed, and how to undo it. Host: Windows 11, WSL2 `Ubuntu-22.04`, Hermes Agent v0.23.4.

## 1. State

| Step | Status |
|---|---|
| Gateway Webapp listener on `127.0.0.1:9120`, sign-in gate on | Done 2026-11-26 |
| Gateway restart, Telegram bots back | Done, all four reconnected within a minute |
| Tailscale Serve (HTTPS on the tailnet to `127.0.0.1:9120`) | **Not done. Needs root.** Section 3 |
| Bearer checks (`remote_verify.py`) | Not done. Needs the owner's password. Section 4 |

## 2. What was changed

Appended to `~/.hermes/config.yaml`:

```yaml
webapp:
  enabled: true
  host: 127.0.0.1
  port: 9120
  public_url: https://<your-node>.<your-tailnet>.ts.net
```

- Backup of the previous file: `~/.hermes/config.yaml.bak-hermob-20261126-194515`.
- `public_url` on a loopback bind turns the sign-in gate on and makes that host name a trusted Host. Sign-in uses the existing `dashboard.basic_auth` username and password.
- Then `hermes gateway restart`. The gateway waits for running chats before it restarts.
- Nothing else was touched. No Hermes source change, no plugin, no bundle build, no update.

Side effects to know:

- The gateway's native listener moved from an ephemeral port to 9120. Desktop, CLI and TUI find it on their own through `hermes gateway attach`.
- `hermes webapp --status` reports "The Webapp is not built". That is the browser UI bundle. Hermob does not use it. Build it only if you also want the browser Webapp (`hermes webapp`, a few minutes).
- The standalone dashboard on `0.0.0.0:9119` is unrelated and unchanged.

## 3. Tailscale Serve (you run this)

Tailscale runs inside WSL as its own node. Serve keeps the port on the tailnet only. Do not use Funnel.

```bash
sudo tailscale serve --bg --https=443 http://127.0.0.1:9120
tailscale serve status
```

Optional, so later changes need no sudo: `sudo tailscale set --operator=$USER`.

Check from the phone (Tailscale on) or this PC:

```bash
curl -s https://<your-node>.<your-tailnet>.ts.net/api/status
```

Expect JSON with `"auth_required": true`. The first HTTPS request can take a few seconds while Tailscale issues the certificate.

## 4. Verify with a signed-in bearer (you run this)

```bash
cd ~/Projects/hermes-mobile
~/.hermes/hermes-agent/venv/bin/python tools/phase0/remote_verify.py
```

It prints a sign-in link. Open it in a browser on this PC, sign in with the dashboard username and password, and the script continues on its own. It checks native sign-in, refresh, ticket mint, socket, stored session listing, file upload, download and speech. Tokens stay in memory.

After section 3, run it again through TLS:

```bash
~/.hermes/hermes-agent/venv/bin/python tools/phase0/remote_verify.py https://<your-node>.<your-tailnet>.ts.net
```

## 5. Keeping it reachable

- WSL must be running and the PC awake. If Windows sleeps, the app is offline.
- The gateway is a systemd user service (`hermes-gateway.service`, enabled). Whether it starts without an interactive login depends on `loginctl enable-linger` and on WSL being started at boot. Not tested yet.
- `tailscaled` inside WSL must be up for the `ts.net` name to resolve to this node.

## 6. Health checks

```bash
hermes gateway status
hermes webapp --status
curl -s http://127.0.0.1:9120/api/status
~/.hermes/hermes-agent/venv/bin/python -I tools/phase0/probe_readonly.py
```

## 7. Rollback

```bash
tailscale serve reset                      # or: sudo tailscale serve reset
cp ~/.hermes/config.yaml.bak-hermob-20261126-194515 ~/.hermes/config.yaml   # only if nothing else was edited since
# otherwise set webapp.enabled: false by hand
hermes gateway restart
```

To sign every remote login out at once: `hermes webapp --sign-out`, or change the dashboard password.

## 8. Security notes

- A signed-in client can do anything the Hermes OS user can do. Treat the phone like an unlocked terminal on this PC.
- There is no per-device revocation. Lost phone: change the dashboard password (ends all sessions), then remove the phone from the tailnet.
- Never forward 9120 from the router. Never bind it to `0.0.0.0` without need.

## 9. Build toolchain (installed 2026-11-26, user space, no sudo)

| Item | Location |
|---|---|
| JDK 21 (Temurin) | `~/android/jdk` |
| Android SDK command-line tools, platform-tools | `~/android/sdk` |

```bash
export JAVA_HOME=$HOME/android/jdk ANDROID_HOME=$HOME/android/sdk
export PATH=$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH
```

Remove with `rm -rf ~/android`.
