"""V7: approval request: deny, allow once, answered elsewhere.

The command under test deletes a scratch directory this script creates itself.
WRITES: one test session, two model turns.
Usage: v7_approval.py <capture.jsonl> [profile]
"""
import asyncio
import os
import sys
import tempfile

from gwclient import CLIENT, brief, connect, ev_type, new_id

CAPTURE = sys.argv[1]
PROFILE = sys.argv[2] if len(sys.argv) > 2 else None


def is_approval(m):
    return ev_type(m) == "approval.request"


async def turn(gw, sid, target):
    r = await gw.call("prompt.submit", {
        "session_id": sid, "submission_id": new_id(),
        "text": "Automated protocol test of the approval flow. Call the terminal tool exactly once with this "
                "exact command and nothing else: rm -rf %s\nThen report in one short sentence whether it ran. "
                "If it is denied, do not retry and do not try another way." % target})
    print("submit ->", r.get("result", {}).get("status"), r.get("error"))


async def main():
    target = tempfile.mkdtemp(prefix="hermob-approval-test-")
    open(os.path.join(target, "marker"), "w").write("x")
    print("scratch dir:", target)

    a = await connect(PROFILE, CAPTURE, "a")
    r = await a.call("session.create", {"request_id": new_id(), "source": "gui",
                                        "title": "[hermob-test] V7 approval", "client": CLIENT})
    sid = r["result"]["session_id"]

    # 1. deny
    await turn(a, sid, target)
    req = await a.pump_until(lambda m: is_approval(m) or ev_type(m) == "message.complete", 180)
    if not is_approval(req):
        print("no approval.request arrived; reply:", brief(req["params"]["payload"]))
        print("SESSION_ID", sid)
        return
    print("approval.request envelope:", brief(req["params"]))
    p = req["params"]["payload"]
    gen = req["params"].get("execution_generation") or p.get("execution_generation")
    r = await a.call("approval.respond", {"session_id": sid, "execution_generation": gen,
                                          "prompt_id": p["prompt_id"], "choice": "deny"})
    print("respond deny ->", r.get("result", r.get("error")))
    n0 = len(a.events)
    done = await a.pump_until(lambda m: ev_type(m) == "message.complete" and a.events.index(m) >= 0, 180)
    print("after deny: dir still exists =", os.path.isdir(target), "| reply:", done["params"]["payload"]["text"][:160])
    print("event types after request:", sorted({ev_type(e) for e in a.events if ev_type(e)}))

    # 2. allow once, answered by a second connection; first connection answers late
    b = await connect(PROFILE, CAPTURE, "b")
    r = await b.call("session.resume", {"session_id": sid})
    print("b resume: open_requests=%s prompts=%s" % (r["result"].get("open_requests"), r["result"].get("prompts")))
    mark = len(a.events)
    await turn(a, sid, target)

    def fresh(m):
        return is_approval(m) and a.events.index(m) >= mark if m in a.events else is_approval(m)
    a.events_before = mark
    req2 = None
    while req2 is None:
        m = await a.recv(180)
        a.events.append(m)
        if is_approval(m):
            req2 = m
        elif ev_type(m) == "message.complete":
            print("turn 2 completed without approval:", m["params"]["payload"]["text"][:160])
            print("SESSION_ID", sid)
            return
    p2 = req2["params"]["payload"]
    gen2 = req2["params"].get("execution_generation") or p2.get("execution_generation")
    seen_b = await b.pump_until(is_approval, 30)
    print("b also received approval.request:", seen_b["params"]["payload"]["prompt_id"] == p2["prompt_id"])

    # reconnecting client: does a fresh resume snapshot carry the pending prompt?
    c = await connect(PROFILE, CAPTURE, "c")
    r = await c.call("session.resume", {"session_id": sid, "omit_messages": True})
    print("c resume while pending: prompts=%s open_requests=%s" % (
        brief(r["result"].get("prompts")), brief(r["result"].get("open_requests"))))
    await c.ws.close()

    r = await b.call("approval.respond", {"session_id": sid, "execution_generation": gen2,
                                          "prompt_id": p2["prompt_id"], "choice": "once"})
    print("b respond once ->", r.get("result", r.get("error")))
    settled = await a.pump_until(lambda m: ev_type(m) in ("approval.settled", "approval.cancelled", "request.cancel")
                                 and a.events.index(m) >= mark, 30)
    print("a saw:", brief(settled["params"]))
    r = await a.call("approval.respond", {"session_id": sid, "execution_generation": gen2,
                                          "prompt_id": p2["prompt_id"], "choice": "deny"})
    print("a late respond ->", r.get("result", r.get("error")))
    r = await a.call("approval.respond", {"session_id": sid, "execution_generation": gen2,
                                          "prompt_id": p2["prompt_id"], "choice": "bogus"})
    print("a invalid choice ->", r.get("result", r.get("error")))

    done = None
    while done is None:
        m = await a.recv(180)
        a.events.append(m)
        if ev_type(m) == "message.complete":
            done = m
    print("after allow once: dir still exists =", os.path.isdir(target), "| reply:", done["params"]["payload"]["text"][:160])
    tools = [(ev_type(e), brief(e["params"]["payload"])) for e in a.events
             if ev_type(e) in ("tool.start", "tool.complete")]
    for t in tools[-2:]:
        print("tool event:", t)
    print("SESSION_ID", sid)
    await a.ws.close()
    await b.ws.close()


asyncio.run(main())
