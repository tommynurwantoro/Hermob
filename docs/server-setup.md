# Server setup

What Hermob needs on the computer that runs Hermes Agent, how to check it, and how to undo it.

Everything here was done and checked on one host: Windows 11 with WSL2 (Ubuntu 22.04), Hermes Agent v0.23.4, exposed through Tailscale Serve. That worked log is in [server-setup-wsl.md](server-setup-wsl.md). Other operating systems, Hermes versions and ways of exposing the gateway are untested. If you get one working, a pull request for this page is welcome.

Hermob installs nothing on the host. No plugin, no Hermes source change, no extra service.

## 1. Checklist

| # | Requirement | Check |
|---|---|---|
| 1 | Hermes Agent v0.23.4 | `hermes --version` |
| 2 | Gateway running | `hermes gateway status` |
| 3 | Webapp listener on, bound to loopback | `curl -s http://127.0.0.1:9120/api/status` answers JSON |
| 4 | Sign-in gate on | that JSON contains `"auth_required": true` |
| 5 | HTTPS address reachable from the phone, trusted certificate | `curl -s https://<your-address>/api/status` from the phone's network |

## 2. Turn on the Webapp listener and the sign-in gate

Back up the config first:

```bash
cp ~/.hermes/config.yaml ~/.hermes/config.yaml.bak-hermob
```

Add this to `~/.hermes/config.yaml`:

```yaml
webapp:
  enabled: true
  host: 127.0.0.1
  port: 9120
  public_url: https://<your-node>.<your-tailnet>.ts.net
```

- `host: 127.0.0.1` keeps the listener off your network. HTTPS is added in front of it in section 3.
- `public_url` is the address the phone will use. Setting it on a loopback bind turns the sign-in gate on and makes that host name a trusted Host.
- Sign-in uses the username and password under `dashboard.basic_auth` in the same file. If you have none yet, set them first. Pick a strong password: it is the only thing between your tailnet and a shell on this computer.
- The port is your choice. 9120 is what was used here.

Then restart the gateway:

```bash
hermes gateway restart
```

The gateway waits for running chats before it restarts. Messaging bots (Telegram and so on) drop for a moment and reconnect.

Things to know:

- The gateway's native listener moves from an ephemeral port to the fixed one. Desktop, CLI and TUI find it on their own.
- `hermes webapp --status` may report "The Webapp is not built". That is the browser UI bundle. Hermob does not use it.

## 3. Give it an HTTPS address

Hermob only connects over HTTPS with a certificate Android trusts out of the box. We recommend [Tailscale](https://tailscale.com) with Tailscale Serve: the gateway stays on your private tailnet, Tailscale provides the certificate, and the phone reaches it from any network. It is also the only setup that was tested. The free personal plan is enough.

Needs: Tailscale on the host and on the phone, both in the same tailnet, with MagicDNS and HTTPS certificates enabled for the tailnet.

```bash
sudo tailscale serve --bg --https=443 http://127.0.0.1:9120
tailscale serve status
```

Use Serve, not Funnel. Funnel would put the gateway on the public internet.

Optional, so later changes need no sudo: `sudo tailscale set --operator=$USER`.

Any other reverse proxy that gives a publicly trusted certificate should work in principle, but none was tested. Self-signed certificates and private CAs installed by the user are refused by the app.

## 4. Check

From the host:

```bash
curl -s http://127.0.0.1:9120/api/status
```

From the phone's network (Tailscale on):

```bash
curl -s https://<your-node>.<your-tailnet>.ts.net/api/status
```

Both must answer JSON with `"auth_required": true`. The first HTTPS request can take a few seconds while Tailscale issues the certificate.

Then in Hermob: add the gateway with that HTTPS address, sign in on the page that opens, and your agents appear.

## 5. Keeping it reachable

- The host must be awake. If it sleeps, the app is offline.
- On WSL2, WSL itself must be running, and so must `tailscaled` inside it.
- Whether the gateway starts without an interactive login depends on your service setup (for a systemd user service: `loginctl enable-linger`). Not tested here.

## 6. Undo

```bash
sudo tailscale serve reset
cp ~/.hermes/config.yaml.bak-hermob ~/.hermes/config.yaml   # only if nothing else was edited since
# otherwise set webapp.enabled: false by hand
hermes gateway restart
```

To sign every remote login out at once: `hermes webapp --sign-out`, or change the dashboard password.

## 7. Security

- A signed-in client can do anything the Hermes OS user can do. Treat the phone like an unlocked terminal on the host.
- There is no per-device revocation. Lost phone: change the dashboard password (ends all sessions), then remove the phone from the tailnet.
- Never forward the gateway port from your router. Do not bind it to `0.0.0.0` unless you know why.

More: [security.md](security.md).
