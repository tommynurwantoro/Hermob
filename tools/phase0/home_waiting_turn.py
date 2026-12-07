"""Live check for the home page: what `session.active_list` says while a chat works and while it
waits for an approval. The command under test deletes a scratch directory this script creates.
The approval is held open for HOLD seconds (so the app can be looked at), then denied.
WRITES: one test session, one model turn. Profile `default` only.
Usage: home_waiting_turn.py [hold_seconds]
"""
import asyncio
import os
import sys
import tempfile

from gwclient import CLIENT, connect, ev_type, new_id

HOLD = int(sys.argv[1]) if len(sys.argv) > 1 else 45


async def status(gw, sid):
    r = await gw.call("session.active_list", {})
    for x in r.get("result", {}).get("sessions", []):
        if x.get("id") == sid:
            return x.get("status")
    return "(not in active_list)"


async def main():
    target = tempfile.mkdtemp(prefix="hermob-home-test-")
    open(os.path.join(target, "marker"), "w").write("x")
    a = await connect(None, None, "a")
    b = await connect(None, None, "b")
    r = await a.call("session.create", {"request_id": new_id(), "source": "gui", "title": "[hermob-test] home status", "client": CLIENT})
    sid = r["result"]["session_id"]
    print("session created, status:", await status(b, sid))
    r = await a.call("prompt.submit", {
        "session_id": sid, "submission_id": new_id(),
        "text": "Automated protocol test of the approval flow. Call the terminal tool exactly once with this "
                "exact command and nothing else: rm -rf %s\nThen report in one short sentence whether it ran. "
                "If it is denied, do not retry and do not try another way." % target})
    print("submit ->", r.get("result", {}).get("status"), r.get("error"))
    await asyncio.sleep(1.5)
    print("just after submit:", await status(b, sid))
    req = await a.pump_until(lambda m: ev_type(m) in ("approval.request", "message.complete"), 180)
    if ev_type(req) != "approval.request":
        print("no approval.request arrived, final status:", await status(b, sid))
        return
    print("approval.request arrived, status:", await status(b, sid), flush=True)
    for i in range(HOLD // 5):
        await asyncio.sleep(5)
        print("  held %ds, status: %s" % ((i + 1) * 5, await status(b, sid)), flush=True)
    p = req["params"]["payload"]
    gen = req["params"].get("execution_generation") or p.get("execution_generation")
    r = await a.call("approval.respond", {"session_id": sid, "execution_generation": gen, "prompt_id": p["prompt_id"], "choice": "deny"})
    print("respond deny ->", "error" not in r)
    await asyncio.sleep(1)
    print("just after deny:", await status(b, sid))
    await a.pump_until(lambda m: ev_type(m) == "message.complete", 180)
    await asyncio.sleep(1)
    print("turn complete, status:", await status(b, sid), "| scratch dir still exists:", os.path.isdir(target))
    await a.ws.close()
    await b.ws.close()


asyncio.run(main())
