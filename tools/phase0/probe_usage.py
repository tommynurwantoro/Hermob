"""Read-only: where the subscription limit numbers can come from, for one profile.
1. `model.options {refresh: true}`: does a refresh fill the anthropic `usage` windows?
2. `session.account_usage {session_id}` on the first live chat, if any: the /usage text lines.
Usage: probe_usage.py <profile>. Prints usage numbers and the plan-limit lines only.
"""
import asyncio
import sys

from gwclient import connect


async def main():
    profile = sys.argv[1]
    gw = await connect(None if profile == "default" else profile, None, "h")

    r = await gw.call("model.options", {"refresh": True})
    if "error" in r:
        print("model.options refresh ERROR", r["error"])
    else:
        for p in r["result"].get("providers", []):
            if p.get("is_current"):
                print("current:", p.get("slug"), "source=%s" % p.get("source"), "usage:", p.get("usage"),
                      "limit:", p.get("limit"), "keys:", sorted(k for k, v in p.items() if v is not None))

    r = await gw.call("session.active_list", {})
    rows = r.get("result", {}).get("sessions", []) if "error" not in r else []
    if not rows:
        print("no live chat, skipping session.account_usage")
    else:
        sid = rows[0]["id"]
        r = await gw.call("session.account_usage", {"session_id": sid})
        if "error" in r:
            print("account_usage ERROR", r["error"])
        else:
            res = r["result"]
            print("account_usage keys:", sorted(res), "nous_route:", res.get("nous_route"))
            for line in res.get("lines", []):
                print("  |", line)
    await gw.ws.close()


asyncio.run(main())
