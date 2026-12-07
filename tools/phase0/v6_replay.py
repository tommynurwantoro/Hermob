"""V6: drop the socket mid-turn, reconnect, replay with session.events.since,
resubscribe with session.resume, confirm the turn finished without the client.
Also checks session.interrupt with a stale generation and session.mutate rename.

WRITES: one test session, one model call.
Usage: v6_replay.py <capture.jsonl> [profile]
"""
import asyncio
import sys

from gwclient import CLIENT, brief, connect, ev_type, new_id

CAPTURE = sys.argv[1]
PROFILE = sys.argv[2] if len(sys.argv) > 2 else None


async def main():
    a = await connect(PROFILE, CAPTURE, "a")
    r = await a.call("session.create", {"request_id": new_id(), "source": "gui",
                                        "title": "[hermob-test] V6 replay", "client": CLIENT})
    snap = r["result"]
    sid, epoch = snap["session_id"], snap["replay_epoch"]
    sub = new_id()
    r = await a.call("prompt.submit", {
        "session_id": sid, "submission_id": sub,
        "text": "Automated protocol test. Do not use tools. Write the integers 1 to 120, one per line, nothing else."})
    adm = r["result"]["admission_id"]
    print("submit ->", r["result"]["status"])

    first = await a.pump_until(lambda m: ev_type(m) == "message.delta", 120)
    last_seq = max(e["params"]["seq"] for e in a.events if ev_type(e) and e["params"].get("session_id") == sid)
    print("first delta at seq", first["params"]["seq"], "; dropping socket at last_seq", last_seq)
    a.ws.transport.abort() if hasattr(a.ws, "transport") else await a.ws.close()
    await asyncio.sleep(3)

    b = await connect(PROFILE, CAPTURE, "b")
    print("new gateway.ready replay_epoch:", b.ready.get("replay_epoch"), " session epoch:", epoch)
    r = await b.call("session.events.since", {"session_id": sid, "last_sequence": last_seq, "replay_epoch": epoch})
    res = r.get("result")
    if res:
        evs = res.get("events", [])
        print("events.since keys:", sorted(res.keys()))
        print("  replayed:", len(evs), "latest_seq:", res.get("latest_seq"), "truncated:", res.get("truncated"),
              "snapshot_required:", res.get("snapshot_required"))
        if evs:
            print("  first replayed frame:", brief(evs[0]))
            seqs = [(e.get("params") or e).get("seq") for e in evs]
            print("  replay seq range:", seqs[0], seqs[-1], "contiguous from last_seq+1:", seqs[0] == last_seq + 1)
    else:
        print("events.since error:", r["error"])

    r = await b.call("session.resume", {"session_id": sid})
    s2 = r.get("result")
    if s2:
        print("resume: running=%s last_sequence=%s messages=%d generation=%s revision=%s" % (
            s2["running"], s2["last_sequence"], len(s2.get("messages", [])), s2["execution_generation"], s2["revision"]))
        if s2.get("messages"):
            print("  snapshot message keys:", sorted(s2["messages"][-1].keys()))
    else:
        print("resume error:", r["error"])
        return

    if s2["running"]:
        done = await b.pump_until(lambda m: ev_type(m) == "message.complete", 240)
        print("complete after reconnect, seq", done["params"]["seq"], "status", done["params"]["payload"].get("status"))
    r = await b.call("prompt.receipt", {"session_id": sid, "admission_id": adm})
    print("receipt ->", {k: r["result"][k] for k in ("status", "outcome", "execution_generation")} if "result" in r else r["error"])

    # wrong epoch -> expect snapshot_required
    r = await b.call("session.events.since", {"session_id": sid, "last_sequence": 1, "replay_epoch": "0" * 32})
    res = r.get("result") or r.get("error")
    print("events.since with wrong epoch ->", {k: v for k, v in res.items() if k != "events"})

    # stale interrupt (turn is over): generation 0 is older than the current one
    r = await b.call("session.interrupt", {"session_id": sid, "execution_generation": 0})
    print("interrupt stale generation ->", r.get("result", r.get("error")))
    r = await b.call("session.interrupt", {"session_id": sid, "execution_generation": s2["execution_generation"]})
    print("interrupt current generation while idle ->", r.get("result", r.get("error")))

    # rename
    info = await b.call("session.resume", {"session_id": sid, "omit_messages": True})
    rev = info["result"]["revision"]
    r = await b.call("session.mutate", {"session_id": sid, "request_id": new_id(), "expected_revision": rev,
                                        "operation": "rename", "payload": {"title": "[hermob-test] V6 renamed"}})
    print("mutate rename ->", r.get("result", r.get("error")))
    r = await b.call("session.mutate", {"session_id": sid, "request_id": new_id(), "expected_revision": rev,
                                        "operation": "rename", "payload": {"title": "[hermob-test] V6 stale"}})
    print("mutate rename with old revision ->", r.get("result", r.get("error")))
    print("SESSION_ID", sid)
    await b.ws.close()


asyncio.run(main())
