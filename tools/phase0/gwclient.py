"""Shared helper for Phase 0 verification scripts (loopback, native ticket).

Never prints or stores the ticket. Frames are appended to a JSONL capture file
when CAPTURE is set by the caller.
"""
import os
import asyncio
import json
import subprocess
import time
import uuid

import websockets

HERMES = os.environ.get("HERMES_BIN") or os.path.expanduser("~/.local/bin/hermes")
CLIENT = {"name": "hermes-mobile-probe", "version": "0", "kind": "mobile"}


def new_id():
    return str(uuid.uuid4())


def attach(profile=None):
    cmd = [HERMES] + (["-p", profile] if profile else []) + ["gateway", "attach", "--json"]
    out = subprocess.run(cmd, capture_output=True, text=True, timeout=30)
    if out.returncode != 0:
        raise RuntimeError("attach failed rc=%d: %s" % (out.returncode, out.stderr.strip()[:300]))
    return json.loads(out.stdout.strip().splitlines()[-1])


class Gateway:
    def __init__(self, ws, capture=None, tag=""):
        self.ws = ws
        self.capture = capture
        self.tag = tag
        self.n = 0
        self.events = []       # every non-response frame, in arrival order
        self.t0 = time.time()

    def _log(self, direction, frame):
        if not self.capture:
            return
        f = frame
        if f.get("params", {}).get("type") == "gateway.ready":
            f = json.loads(json.dumps(f))
            f["params"]["payload"].pop("skin", None)
        with open(self.capture, "a") as fh:
            fh.write(json.dumps({"t": round(time.time() - self.t0, 3), "conn": self.tag,
                                 "dir": direction, "frame": f}) + "\n")

    async def recv(self, timeout=30):
        msg = json.loads(await asyncio.wait_for(self.ws.recv(), timeout))
        self._log("in", msg)
        return msg

    async def call(self, method, params, timeout=60):
        self.n += 1
        rid = "%s-%d" % (self.tag or "p", self.n)
        frame = {"jsonrpc": "2.0", "id": rid, "method": method, "params": params}
        self._log("out", frame)
        await self.ws.send(json.dumps(frame))
        while True:
            msg = await self.recv(timeout)
            if msg.get("id") == rid and "method" not in msg:
                return msg
            self.events.append(msg)

    async def respond_error(self, rid, code=-32601, message="Method not found"):
        frame = {"jsonrpc": "2.0", "id": rid, "error": {"code": code, "message": message}}
        self._log("out", frame)
        await self.ws.send(json.dumps(frame))

    async def pump_until(self, pred, timeout=180):
        """Read frames until pred(frame) is true. Returns that frame."""
        for ev in self.events:
            if pred(ev):
                return ev
        end = time.time() + timeout
        while True:
            left = end - time.time()
            if left <= 0:
                raise TimeoutError("pump_until timed out")
            msg = await self.recv(left)
            self.events.append(msg)
            if "id" in msg and "method" in msg and msg["method"] != "event":
                print("  server request:", msg["method"], "-> -32601")
                await self.respond_error(msg["id"])
            if pred(msg):
                return msg


async def connect(profile=None, capture=None, tag=""):
    data = attach(profile)
    url = data.get("url") or data.get("ws_url")
    protos = ["hermes-gateway-v1", "hermes-gateway-ticket." + data["ticket"]]
    ws = await websockets.connect(url, subprotocols=protos, origin=None, max_size=None)
    gw = Gateway(ws, capture, tag)
    ready = await gw.recv(10)
    assert ready["params"]["type"] == "gateway.ready", ready
    gw.ready = ready["params"]["payload"]
    await gw.call("client.capabilities", {"server_requests": True})
    await gw.call("client.capabilities", {"client": CLIENT})
    return gw


def ev_type(msg):
    return msg.get("params", {}).get("type") if msg.get("method") == "event" else None


def brief(x, depth=0):
    """Compact shape/value summary for printing."""
    if isinstance(x, dict):
        if depth >= 3:
            return "{%d keys}" % len(x)
        return {k: brief(v, depth + 1) for k, v in x.items()}
    if isinstance(x, list):
        return ["len=%d" % len(x)] + ([brief(x[0], depth + 1)] if x else [])
    if isinstance(x, str) and len(x) > 80:
        return x[:77] + "..."
    return x
