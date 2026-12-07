"""Read-only: the two reads the home dashboard needs, for one profile.
1. `session.active_list`: live chats with a status word (idle / waiting / working ...).
2. `model.options`: the provider inventory, for the subscription usage windows.
Usage: probe_home.py <profile>. Prints keys, statuses, sources and usage numbers only, never titles,
previews, keys or URLs.
"""
import asyncio
import sys

from gwclient import connect


async def main():
    profile = sys.argv[1]
    gw = await connect(None if profile == "default" else profile, None, "h")

    r = await gw.call("session.active_list", {})
    if "error" in r:
        print("active_list ERROR", r["error"])
    else:
        rows = r["result"].get("sessions", [])
        print("active_list rows:", len(rows))
        for x in rows:
            print("  ", x.get("id"), x.get("status"), x.get("source"), x.get("message_count"), sorted(x))

    r = await gw.call("session.list", {"scope": "live", "limit": 100, "picker": True})
    if "error" in r:
        print("live list ERROR", r["error"])
    else:
        rows = r["result"].get("sessions", [])
        print("live list rows:", len(rows),
              [(x.get("session_id"), x.get("running"), x.get("status")) for x in rows])

    r = await gw.call("model.options", {})
    if "error" in r:
        print("model.options ERROR", r["error"])
    else:
        res = r["result"]
        print("model.options current:", res.get("provider"), res.get("model"), "providers:", len(res.get("providers", [])))
        for p in res.get("providers", []):
            if p.get("usage") or p.get("limit") or p.get("plan_usage") or p.get("is_current"):
                print("  ", p.get("slug"), "current=%s" % p.get("is_current"), "auth_type=%s" % p.get("auth_type"),
                      "authenticated=%s" % p.get("authenticated"))
                print("     usage:", p.get("usage"))
                print("     limit:", p.get("limit"))
                print("     plan_usage:", p.get("plan_usage"))
    await gw.ws.close()


asyncio.run(main())
