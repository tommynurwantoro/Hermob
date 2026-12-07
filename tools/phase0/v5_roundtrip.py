"""V5 + first half of V6: create a gui session on one profile, send one prompt,
stream the reply, then prove idempotent resubmit and prompt.receipt.

WRITES to the real server: one labelled test session and one model call.
Usage: v5_roundtrip.py <capture.jsonl> [profile]
"""
import asyncio
import json
import sys

from gwclient import CLIENT, brief, connect, ev_type, new_id

CAPTURE = sys.argv[1]
PROFILE = sys.argv[2] if len(sys.argv) > 2 else None


async def main():
    gw = await connect(PROFILE, CAPTURE, "a")
    print("ready:", gw.ready)

    r = await gw.call("runtime.describe", {})
    desc = r["result"]
    print("profile_id:", desc["profile_id"])
    print("session_create:", desc["session_create"])

    r = await gw.call("session.create", {
        "request_id": new_id(), "source": "gui",
        "title": "[hermob-test] V5 round trip", "client": CLIENT})
    if "error" in r:
        print("session.create error:", r["error"])
        return
    snap = r["result"]
    sid = snap["session_id"]
    print("session.create ->", brief({k: v for k, v in snap.items() if k != "messages"}))

    sub = new_id()
    text = "This is an automated protocol test. Reply with exactly one word: pong"
    r = await gw.call("prompt.submit", {"session_id": sid, "text": text, "submission_id": sub})
    print("prompt.submit ->", r.get("result", r.get("error")))
    if "error" in r:
        return
    adm = r["result"]["admission_id"]

    done = await gw.pump_until(lambda m: ev_type(m) == "message.complete", 240)
    print("message.complete ->", brief(done["params"]))
    seen = [ev_type(e) for e in gw.events if ev_type(e)]
    print("event types in order (deduped runs):",
          [t for i, t in enumerate(seen) if i == 0 or seen[i - 1] != t])
    seqs = [e["params"].get("seq") for e in gw.events if ev_type(e) and e["params"].get("session_id") == sid]
    print("seq range:", seqs[:1], seqs[-1:], "monotonic:", all(
        a < b for a, b in zip([s for s in seqs if s is not None], [s for s in seqs if s is not None][1:])))
    env = next(e for e in gw.events if ev_type(e) == "message.delta") if "message.delta" in seen else done
    print("envelope keys:", sorted(env["params"].keys()))

    r = await gw.call("prompt.submit", {"session_id": sid, "text": text, "submission_id": sub})
    print("resubmit same id+payload ->", r.get("result", r.get("error")))
    r = await gw.call("prompt.submit", {"session_id": sid, "text": text + "!", "submission_id": sub})
    print("resubmit same id, different payload ->", r.get("result", r.get("error")))

    r = await gw.call("prompt.receipt", {"session_id": sid, "admission_id": adm, "include_result": True})
    print("prompt.receipt ->", brief(r.get("result", r.get("error"))))

    r = await gw.call("session.transcript", {"session_id": sid, "limit": 20, "order": "oldest"})
    res = r.get("result")
    if res:
        print("session.transcript keys:", sorted(res.keys()), "rows:", len(res["rows"]))
        for row in res["rows"]:
            print("  row:", brief(row))
    else:
        print("session.transcript error:", r["error"])

    r = await gw.call("session.info", {"session_id": sid})
    print("session.info ->", brief(r.get("result", r.get("error"))))

    r = await gw.call("session.list", {"scope": "live", "limit": 5, "picker": True})
    rows = r.get("result", {}).get("sessions", [])
    print("live list contains test session:", any(x.get("session_id") == sid for x in rows))
    r = await gw.call("session.list", {"scope": "stored", "limit": 5, "picker": True})
    rows = r.get("result", {}).get("sessions", [])
    print("stored list contains test session:", any(x.get("session_id") == sid for x in rows),
          [x.get("source") for x in rows if x.get("session_id") == sid])
    print("SESSION_ID", sid)
    await gw.ws.close()


asyncio.run(main())
