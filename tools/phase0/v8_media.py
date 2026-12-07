"""V8 (wire half): image in via image.attach_bytes, file out via a MEDIA: line.
The HTTP download half runs in the remote script once a bearer exists.

WRITES: one test session, one model turn, one small file under /tmp.
Usage: v8_media.py <capture.jsonl> [profile]
"""
import asyncio
import base64
import re
import struct
import sys
import zlib

from gwclient import CLIENT, brief, connect, ev_type, new_id

CAPTURE = sys.argv[1]
PROFILE = sys.argv[2] if len(sys.argv) > 2 else None


def solid_png(w, h, rgb):
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    raw = b"".join(b"\x00" + bytes(rgb) * w for _ in range(h))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


async def main():
    gw = await connect(PROFILE, CAPTURE, "a")
    r = await gw.call("session.create", {"request_id": new_id(), "source": "gui",
                                         "title": "[hermob-test] V8 media", "client": CLIENT})
    sid = r["result"]["session_id"]

    png = solid_png(64, 64, (255, 0, 0))
    r = await gw.call("image.attach_bytes", {"session_id": sid, "filename": "hermob-test.png",
                                             "content_base64": base64.b64encode(png).decode()})
    print("image.attach_bytes ->", r.get("result", r.get("error")))
    if "error" in r:
        return
    att = r["result"]
    r = await gw.call("image.attach_bytes", {"session_id": sid, "filename": "x.png",
                                             "content_base64": base64.b64encode(b"not an image").decode()})
    print("image.attach_bytes with non-image bytes ->", r.get("result", r.get("error")))

    r = await gw.call("prompt.submit", {
        "session_id": sid, "submission_id": new_id(),
        "attachments": [{"path": att["path"], "mime": att["mime"]}],
        "text": "Automated protocol test. 1) Name the single colour that fills the attached image, in one word. "
                "2) Write a text file /tmp/hermob-media-test.txt containing exactly: hermob-media-ok "
                "3) Send that file back to me as an attachment."})
    print("submit ->", r.get("result", {}).get("status"), r.get("error"))
    done = await gw.pump_until(lambda m: ev_type(m) == "message.complete", 240)
    text = done["params"]["payload"]["text"]
    print("reply text:", repr(text[:400]))
    print("MEDIA refs:", re.findall(r"^\s*MEDIA:\s*(\S.*)$", text, re.M))
    for e in gw.events:
        if ev_type(e) == "tool.complete":
            p = e["params"]["payload"]
            print("tool.complete:", p.get("name"), "image_path=", p.get("image_path"))

    r = await gw.call("session.transcript", {"session_id": sid, "limit": 20, "order": "oldest"})
    for row in r["result"]["rows"]:
        print("row:", brief(row))
    print("SESSION_ID", sid)
    await gw.ws.close()


asyncio.run(main())
