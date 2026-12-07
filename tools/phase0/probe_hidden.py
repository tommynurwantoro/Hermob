"""Read-only: what `session.list` returns for one profile with and without `include_hidden`,
and the exact-title lookup Desktop uses for the hidden "Bot Chat" (contract section 17).
Usage: probe_hidden.py <profile>. Prints counts, sources, ids and row keys only, never titles or text.
"""
import asyncio
import sys

from gwclient import connect


async def main():
    profile = sys.argv[1]
    gw = await connect(None if profile == "default" else profile, None, "h")
    for scope in ("live", "stored"):
        for hidden in (False, True):
            params = {"scope": scope, "limit": 100, "picker": True}
            if hidden:
                params["include_hidden"] = True
            r = await gw.call("session.list", params)
            if "error" in r:
                print(scope, "include_hidden=%s" % hidden, "ERROR", r["error"])
                continue
            rows = r["result"].get("sessions", [])
            print(scope, "include_hidden=%s" % hidden, "rows:", len(rows),
                  [(x.get("session_id"), x.get("source"), x.get("message_count")) for x in rows])
    r = await gw.call("session.list", {"title": "Bot Chat", "include_hidden": True})
    if "error" in r:
        print("title lookup ERROR", r["error"])
    else:
        rows = r["result"].get("sessions", [])
        print("title lookup rows:", len(rows), "scope:", r["result"].get("scope"),
              [(x.get("session_id"), x.get("source"), x.get("message_count"), x.get("title") == "Bot Chat", sorted(x)) for x in rows])
    await gw.ws.close()


asyncio.run(main())
