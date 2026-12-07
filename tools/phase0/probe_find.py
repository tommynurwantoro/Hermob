"""Read-only: count how often a marker text appears as a user row in recent gui chats of the default profile.
Usage: probe_find.py <marker>. Prints counts, row ids and the session title only.
"""
import asyncio
import sys

from gwclient import connect


async def main():
    marker = sys.argv[1]
    gw = await connect(None, None, "f")
    seen = {}
    for scope in ("live", "stored"):
        r = await gw.call("session.list", {"scope": scope, "limit": 30, "picker": True})
        for row in r.get("result", {}).get("sessions", []):
            seen.setdefault(row["session_id"], row)
    for sid, row in seen.items():
        if row.get("source") not in ("gui", "local"):
            continue
        r = await gw.call("session.transcript", {"session_id": sid, "limit": 50, "order": "latest"})
        rows = r.get("result", {}).get("rows", [])
        hits = [x for x in rows if x.get("role") == "user" and marker in str(x.get("text"))]
        if hits:
            after = rows[rows.index(hits[-1]) + 1:] if hits[-1] in rows else []
            print("title:", row.get("title"), "| user rows with marker:", len(hits), "| row ids:", [h.get("row_id") for h in hits],
                  "| submission ids distinct:", len({(h.get("display_metadata") or {}).get("submission_id") for h in hits}),
                  "| assistant replies after it:", [str(x.get("text"))[:40] for x in after if x.get("role") == "assistant"])
    print("done")
    await gw.ws.close()


asyncio.run(main())
