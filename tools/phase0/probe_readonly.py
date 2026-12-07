"""Read-only protocol probe of the local Hermes gateway (loopback, native ticket).

Sends only discovery/read RPCs. Creates no session, submits no prompt.
Prints shapes and non-secret values; never prints the ticket, titles or message text.
"""
import os
import asyncio
import json
import subprocess
import sys

import websockets

HERMES = os.environ.get("HERMES_BIN") or os.path.expanduser("~/.local/bin/hermes")


def shape(x, depth=0):
    if isinstance(x, dict):
        if depth >= 3:
            return "{%d keys}" % len(x)
        return {k: shape(v, depth + 1) for k, v in x.items()}
    if isinstance(x, list):
        return ["len=%d" % len(x)] + ([shape(x[0], depth + 1)] if x else [])
    return type(x).__name__


def attach(profile):
    cmd = [HERMES] + (["-p", profile] if profile else []) + ["gateway", "attach", "--json"]
    out = subprocess.run(cmd, capture_output=True, text=True, timeout=30)
    if out.returncode != 0:
        print("attach failed rc=%d: %s" % (out.returncode, out.stderr.strip()[:300]))
        return None
    data = json.loads(out.stdout.strip().splitlines()[-1])
    print("attach result keys:", sorted(data.keys()))
    return data


async def probe(profile):
    print("\n===== profile:", profile or "(default)")
    data = attach(profile)
    if not data:
        return
    url = data.get("url") or data.get("ws_url")
    ticket = data.get("ticket")
    print("ws url:", url)
    protos = ["hermes-gateway-v1", "hermes-gateway-ticket." + ticket]
    async with websockets.connect(url, subprotocols=protos, origin=None, max_size=None) as ws:
        print("selected subprotocol:", ws.subprotocol)
        ready = json.loads(await asyncio.wait_for(ws.recv(), 10))
        print("first frame method/type:", ready.get("method"), ready.get("params", {}).get("type"))
        print("gateway.ready payload:", {k: (v if k != "skin" else "<omitted>")
                                         for k, v in ready["params"].get("payload", {}).items()})
        n = 0
        pending_events = []

        async def call(method, params):
            nonlocal n
            n += 1
            rid = "probe-%d" % n
            await ws.send(json.dumps({"jsonrpc": "2.0", "id": rid, "method": method, "params": params}))
            while True:
                msg = json.loads(await asyncio.wait_for(ws.recv(), 30))
                if msg.get("id") == rid:
                    return msg
                pending_events.append((msg.get("method"), msg.get("params", {}).get("type")))

        r = await call("client.capabilities", {"client": {"name": "hermes-mobile-probe", "version": "0", "kind": "mobile"}})
        print("client.capabilities ->", r.get("result", r.get("error")))

        r = await call("gateway.ping", {})
        print("gateway.ping ->", r.get("result", r.get("error")))

        r = await call("runtime.describe", {})
        res = r.get("result")
        if res:
            print("runtime.describe: profile_id=%s authority_epoch=%s" % (res.get("profile_id"), res.get("authority_epoch")))
            print("  capabilities:", res.get("capabilities"))
            print("  session_create.sources:", res.get("session_create", {}).get("sources"))
            print("  session_create.parameters:", res.get("session_create", {}).get("parameters"))
        else:
            print("runtime.describe error:", r.get("error"))

        r = await call("profiles.list", {"include_sessions": False})
        res = r.get("result")
        if res:
            rows = res.get("profiles", [])
            print("profiles.list: %d rows; top-level keys %s" % (len(rows), sorted(res.keys())))
            for row in rows:
                print("  - name=%s is_default=%s model=%r provider=%r keys=%d" % (
                    row.get("name"), row.get("is_default"), row.get("model"), row.get("provider"), len(row)))
            if rows:
                print("  row keys:", sorted(rows[0].keys()))
        else:
            print("profiles.list error:", r.get("error"))

        for scope in ("live", "stored"):
            r = await call("session.list", {"scope": scope, "limit": 5, "picker": True})
            res = r.get("result")
            if res:
                rows = res.get("sessions", [])
                print("session.list %s: %d rows, next_cursor=%s" % (scope, len(rows), "set" if res.get("next_cursor") else None))
                if rows:
                    print("  row keys:", sorted(rows[0].keys()))
                    print("  sources:", sorted({str(x.get("source")) for x in rows}))
                    print("  id prefix sample:", str(rows[0].get("session_id"))[:10] + "...")
            else:
                print("session.list %s error: %s" % (scope, r.get("error")))

        r = await call("session.active_list", {})
        res = r.get("result")
        print("session.active_list ->", shape(res) if res else r.get("error"))

        r = await call("commands.catalog", {})
        res = r.get("result")
        if res:
            print("commands.catalog keys:", sorted(res.keys()), "commands:", len(res.get("commands") or []),
                  "skill_count:", res.get("skill_count"))
        else:
            print("commands.catalog error:", r.get("error"))

        r = await call("model.options", {"explicit_only": True})
        res = r.get("result")
        print("model.options ->", ("providers=%d" % len(res.get("providers", []))) if res else r.get("error"))

        # Cross-profile read on this socket: does a per-request `profile` route to a sibling?
        other = "gamu" if (profile or "default") != "gamu" else "default"
        r = await call("session.list", {"scope": "live", "limit": 1, "profile": other})
        print("session.list profile=%s on this socket ->" % other,
              ("ok rows=%d" % len(r["result"].get("sessions", []))) if "result" in r else r.get("error"))

        r = await call("no.such.method", {})
        print("unknown method ->", r.get("error"))
        print("events seen while probing:", sorted(set(pending_events)))


async def main():
    for p in (None, "gamu"):
        try:
            await probe(p)
        except Exception as exc:  # report, never print credentials
            print("probe failed:", type(exc).__name__, str(exc)[:300].split("hermes-gateway-ticket.")[0])


asyncio.run(main())
