"""V1-V4, V8 (download half), V9: the checks that need a signed-in bearer.

Run it yourself, it needs your dashboard username and password typed into the
server's own sign-in page in a browser on this PC. Tokens stay in memory, are
never printed and never written to disk.

    ~/.hermes/hermes-agent/venv/bin/python tools/phase0/remote_verify.py [base_url] [profile]

base_url defaults to http://127.0.0.1:9120. After Tailscale Serve is up, run it
again with https://<machine>.<tailnet>.ts.net to prove the TLS path.

WRITES: one empty labelled test session (no model call), one 20 byte upload.
"""
import asyncio
import base64
import hashlib
import http.server
import json
import secrets
import sys
import threading
import time
import urllib.parse

import httpx
import websockets

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:9120").rstrip("/")
PROFILE = sys.argv[2] if len(sys.argv) > 2 else "default"
OTHER = "gamu" if PROFILE != "gamu" else "default"
WS = BASE.replace("https://", "wss://").replace("http://", "ws://") + "/api/ws"
CLIENT = {"name": "hermes-mobile-probe", "version": "0", "kind": "mobile"}
results = []


def record(tag, ok, note):
    results.append((tag, ok, note))
    print("[%s] %s: %s" % ("PASS" if ok else "FAIL", tag, note))


def pkce_sign_in():
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    state = secrets.token_urlsafe(16)
    got = {}

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            q = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query)
            got.update({k: v[0] for k, v in q.items()})
            self.send_response(200)
            self.send_header("Content-Type", "text/plain")
            self.end_headers()
            self.wfile.write(b"Hermob verification: sign-in received. You can close this tab.")

        def log_message(self, *a):
            pass

    srv = http.server.HTTPServer(("127.0.0.1", 0), Handler)
    port = srv.server_address[1]
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    redirect = "http://127.0.0.1:%d/callback" % port
    url = BASE + "/auth/native/authorize?" + urllib.parse.urlencode({
        "code_challenge": challenge, "code_challenge_method": "S256",
        "redirect_uri": redirect, "state": state, "provider": "basic"})
    print("\nOpen this in a browser on this PC and sign in (valid 10 minutes):\n\n  %s\n" % url)
    end = time.time() + 600
    while "code" not in got and "error" not in got and time.time() < end:
        time.sleep(0.3)
    srv.shutdown()
    if "code" not in got:
        record("V1 authorize", False, "no code returned: %s" % {k: v for k, v in got.items() if k != "code"})
        return None
    if got.get("state") != state:
        record("V1 authorize", False, "state mismatch")
        return None
    r = httpx.post(BASE + "/auth/native/token", json={"code": got["code"], "code_verifier": verifier}, timeout=20)
    if r.status_code != 200:
        record("V1 token", False, "HTTP %d %s" % (r.status_code, r.text[:120]))
        return None
    tok = r.json()
    record("V1 native PKCE with password provider", True, "keys=%s provider=%s expires_in=%ss" % (
        sorted(tok.keys()), tok.get("provider"), int(tok.get("expires_at", 0) - time.time())))
    r2 = httpx.post(BASE + "/auth/native/token", json={"code": got["code"], "code_verifier": verifier}, timeout=20)
    record("V1 code is single use", r2.status_code == 400, "second exchange HTTP %d" % r2.status_code)
    return tok


async def ws_open(ticket):
    return await websockets.connect(WS, subprotocols=["hermes-gateway-v1", "hermes-gateway-ticket." + ticket],
                                    origin=None, max_size=None)


class Rpc:
    def __init__(self, ws):
        self.ws, self.n = ws, 0

    async def call(self, method, params):
        self.n += 1
        rid = "r-%d" % self.n
        await self.ws.send(json.dumps({"jsonrpc": "2.0", "id": rid, "method": method, "params": params}))
        while True:
            msg = json.loads(await asyncio.wait_for(self.ws.recv(), 60))
            if msg.get("id") == rid and "method" not in msg:
                return msg


async def main():
    st = httpx.get(BASE + "/api/status", timeout=20).json()
    print("status:", {k: st.get(k) for k in ("version", "auth_required", "auth_providers", "auth_flows")})
    tok = pkce_sign_in()
    if not tok:
        return
    http = httpx.Client(base_url=BASE, headers={"Authorization": "Bearer " + tok["access_token"]}, timeout=60)

    r = httpx.post(BASE + "/auth/native/refresh", json={"refresh_token": tok["refresh_token"], "provider": tok["provider"]}, timeout=20)
    record("V1 refresh", r.status_code == 200, "HTTP %d keys=%s" % (r.status_code, sorted(r.json().keys()) if r.status_code == 200 else r.text[:80]))
    r = httpx.post(BASE + "/auth/native/refresh", json={"refresh_token": "x" * 40, "provider": "basic"}, timeout=20)
    print("  refresh with bad token -> HTTP %d %s" % (r.status_code, r.text[:100]))

    # V2 ticket + socket
    r = http.post("/api/webapp/socket-ticket", params={"socket": "gateway", "profile": PROFILE})
    if r.status_code != 200:
        record("V2 profile-bound ticket", False, "HTTP %d %s" % (r.status_code, r.text[:160]))
        return
    t = r.json()
    record("V2 profile-bound ticket", True, "keys=%s ttl=%s" % (sorted(t.keys()), t.get("ttl_seconds")))
    r = http.post("/api/webapp/socket-ticket", params={"socket": "gateway", "profile": "no-such-profile-xyz"})
    print("  ticket for unknown profile -> HTTP %d %s" % (r.status_code, r.text[:120]))

    ws = await ws_open(t["ticket"])
    ready = json.loads(await asyncio.wait_for(ws.recv(), 10))
    p = ready["params"]["payload"]
    record("V2 remote-style WS dial", ready["params"]["type"] == "gateway.ready" and p.get("session_authority") is True,
           "subprotocol=%s session_authority=%s" % (ws.subprotocol, p.get("session_authority")))
    rpc = Rpc(ws)
    await rpc.call("client.capabilities", {"server_requests": True})
    await rpc.call("client.capabilities", {"client": CLIENT})
    d = (await rpc.call("runtime.describe", {}))["result"]
    print("  runtime.describe profile_id:", d["profile_id"])

    for label, ticket in (("reused ticket", t["ticket"]), ("garbage ticket", "A" * 43)):
        try:
            w2 = await ws_open(ticket)
            try:
                first = await asyncio.wait_for(w2.recv(), 5)
                print("  %s -> ACCEPTED, first frame %s" % (label, first[:60]))
            except websockets.ConnectionClosed as exc:
                print("  %s -> accepted then closed code=%s reason=%r" % (label, exc.code, exc.reason))
        except websockets.InvalidStatus as exc:
            print("  %s -> upgrade rejected with HTTP %s" % (label, exc.response.status_code))
        except Exception as exc:
            print("  %s -> %s %s" % (label, type(exc).__name__, str(exc)[:100]))

    r = await rpc.call("session.list", {"scope": "live", "limit": 1, "profile": OTHER})
    record("isolation on a login socket", r.get("error", {}).get("message") == "profile_mismatch",
           str(r.get("error") or "NOT refused"))

    # V3
    r = await rpc.call("session.list", {"scope": "stored", "limit": 50, "picker": True})
    rows = r.get("result", {}).get("sessions", [])
    record("V3 stored listing as a login", len(rows) > 0, "%d rows, sources=%s, next_cursor=%s" % (
        len(rows), sorted({str(x.get("source")) for x in rows}), bool(r.get("result", {}).get("next_cursor"))))

    # V4
    import uuid
    r = await rpc.call("session.create", {"request_id": str(uuid.uuid4()), "source": "gui",
                                          "title": "[hermob-test] V4 upload", "client": CLIENT})
    sid = r["result"]["session_id"]
    body = b"hermob-upload-test\n"
    up = http.post("/api/chat/file-upload", params={"profile": PROFILE},
                   files={"file": ("hermob-upload-test.txt", body, "text/plain")})
    if up.status_code == 200:
        uj = up.json()
        print("  file-upload ->", {k: (v if k != "staged_upload" else "<%s>" % type(v).__name__) for k, v in uj.items()})
        r = await rpc.call("file.attach", {"session_id": sid, "name": "hermob-upload-test.txt",
                                           "staged_upload": uj.get("staged_upload")})
        res = r.get("result")
        record("V4 multipart upload + file.attach", bool(res and res.get("attached")),
               str({k: res[k] for k in res if k != "path"} if res else r.get("error")))
    else:
        record("V4 multipart upload", False, "HTTP %d %s" % (up.status_code, up.text[:160]))

    # V8 download half
    live = (await rpc.call("session.list", {"scope": "live", "limit": 50, "picker": True})).get("result", {}).get("sessions", [])
    v8 = next((x for x in rows + live if "V8 media" in str(x.get("title"))), None)
    path = "/tmp/hermob-media-test.txt"
    if v8:
        params = {"path": path, "profile": PROFILE, "session_id": v8["session_id"]}
        r = http.get("/api/fs/download", params=params)
        record("V8 download of a MEDIA: path", r.status_code == 200 and r.content == b"hermob-media-ok",
               "HTTP %d, %d bytes, content-type=%s, disposition=%s" % (
                   r.status_code, len(r.content), r.headers.get("content-type"), r.headers.get("content-disposition")))
        r = http.get("/api/fs/download", params=dict(params, profile=OTHER))
        print("  same download with the other profile -> HTTP %d %s" % (r.status_code, r.text[:100]))
        r = httpx.get(BASE + "/api/fs/download", params=params, timeout=20)
        print("  same download without bearer -> HTTP %d" % r.status_code)
    else:
        print("  V8 download skipped: V8 test session not found (run v8_media.py first)")

    # V9
    r = http.post("/api/audio/speak", json={"text": "Hermob verification, one two three."})
    if r.status_code == 200 and r.json().get("data_url"):
        sj = r.json()
        print("  audio/speak -> mime=%s provider=%s bytes~%d" % (sj.get("mime_type"), sj.get("provider"), len(sj["data_url"]) * 3 // 4))
        candidates = [("as returned", sj["data_url"], sj.get("mime_type"))]
        try:
            import subprocess
            raw = base64.b64decode(sj["data_url"].split(",", 1)[1])
            m4a = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", "pipe:0", "-c:a", "aac", "-f", "adts", "pipe:1"],
                                 input=raw, capture_output=True, timeout=60).stdout
            if m4a:
                candidates.append(("aac", "data:audio/aac;base64," + base64.b64encode(m4a).decode(), "audio/aac"))
            ogg = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", "pipe:0", "-c:a", "libopus", "-f", "ogg", "pipe:1"],
                                 input=raw, capture_output=True, timeout=60).stdout
            if ogg:
                candidates.append(("ogg/opus", "data:audio/ogg;base64," + base64.b64encode(ogg).decode(), "audio/ogg"))
        except Exception as exc:
            print("  ffmpeg conversion skipped:", type(exc).__name__)
        for label, data_url, mime in candidates:
            tr = http.post("/api/audio/transcribe", json={"data_url": data_url, "mime_type": mime}, timeout=180)
            ok = tr.status_code == 200 and bool(tr.json().get("transcript"))
            record("V9 transcribe (%s)" % label, ok, "HTTP %d %s" % (tr.status_code, tr.text[:140]))
    else:
        record("V9 speak", False, "HTTP %d %s" % (r.status_code, r.text[:140]))

    await ws.close()
    print("\nSummary: %d passed, %d failed" % (sum(1 for x in results if x[1]), sum(1 for x in results if not x[1])))


asyncio.run(main())
