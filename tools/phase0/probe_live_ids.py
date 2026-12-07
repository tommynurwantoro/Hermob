"""Read-only: do `session.active_list` row ids match `session.list` ids for one profile?
Usage: probe_live_ids.py <profile>. Prints ids, statuses and match flags only.
"""
import asyncio
import sys

from gwclient import connect


async def main():
    profile = sys.argv[1]
    gw = await connect(None if profile == "default" else profile, None, "h")
    known = {}
    for name, params in (("live", {"scope": "live", "limit": 100, "picker": True, "include_hidden": True}),
                         ("stored", {"scope": "stored", "limit": 100, "picker": True, "include_hidden": True}),
                         ("title", {"title": "Bot Chat", "include_hidden": True})):
        r = await gw.call("session.list", params)
        for x in r.get("result", {}).get("sessions", []):
            for key in ("session_id", "id", "resolved_id"):
                if x.get(key):
                    known.setdefault(x[key], []).append("%s.%s" % (name, key))
    r = await gw.call("session.active_list", {})
    for x in r.get("result", {}).get("sessions", []):
        print(x.get("id"), x.get("status"), "matches:", known.get(x.get("id")), "session_key==id:", x.get("session_key") == x.get("id"),
              "last_active:", x.get("last_active"), "started_at:", x.get("started_at"))
    print("known ids:", {k: v for k, v in known.items()})
    await gw.ws.close()


asyncio.run(main())
