"""Read-only: how session.transcript pages (order, cursor) on a [hermob-test] session.
Prints roles and row ids only. Creates nothing.
"""
import asyncio

from gwclient import connect


async def main():
    gw = await connect(None, None, "t")
    rows = []
    for scope in ("live", "stored"):
        r = await gw.call("session.list", {"scope": scope, "limit": 100, "picker": True})
        rows += r.get("result", {}).get("sessions", [])
    target = next((x for x in rows if "V7 approval" in str(x.get("title"))), None)
    if not target:
        print("no V7 test session found")
        return
    sid = target["session_id"]
    print("list row keys:", sorted(target.keys()))
    print("list row types:", {k: type(v).__name__ for k, v in target.items()})
    r = await gw.call("session.resume", {"session_id": sid, "omit_messages": True})
    s = r.get("result") or r
    print("resume omit_messages ->", {k: (len(v) if isinstance(v, list) else v) for k, v in s.items()
                                     if k in ("messages", "message_count", "running", "revision", "execution_generation", "last_sequence", "prompts")})
    for order in ("oldest", "latest"):
        cursor, page = None, 0
        while page < 4:
            params = {"session_id": sid, "limit": 3, "order": order}
            if cursor:
                params["cursor"] = cursor
            r = await gw.call("session.transcript", params)
            res = r.get("result")
            if not res:
                print(order, "error", r.get("error"))
                break
            print(order, "page", page, [(x.get("role"), x.get("row_id")) for x in res["rows"]],
                  "next_cursor:", type(res.get("next_cursor")).__name__, "reset:", res.get("reset"))
            cursor = res.get("next_cursor")
            page += 1
            if not cursor:
                break
    await gw.ws.close()


asyncio.run(main())
