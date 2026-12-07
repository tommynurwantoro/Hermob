"""Turn a raw capture (*.raw.jsonl) into a fixture safe to keep in the repo.

Removes host detail (system prompt, credential hint, tool/skill/MCP inventories,
usage cost), rewrites the home path, and blanks the payload of global events
that can mention unrelated sessions. Wire structure and field names are kept.

Usage: sanitize_capture.py <in.raw.jsonl> <out.jsonl>
"""
import json
import re
import sys

DROP = {"system_prompt", "credential_hint", "skills", "tools", "mcp_servers", "enabled_toolsets",
        "tool_availability", "estimated_cost_usd", "gateway_input_owner", "instance_id", "install_id"}
GLOBAL_EVENTS = {"sessions.changed", "platforms.changed", "cron.changed"}
HOME = re.compile(r"/home/[A-Za-z0-9_.-]+")


def scrub(x):
    if isinstance(x, dict):
        return {k: scrub(v) for k, v in x.items() if k not in DROP}
    if isinstance(x, list):
        return [scrub(v) for v in x]
    if isinstance(x, str):
        return HOME.sub("/home/user", x)
    return x


def main(src, dst):
    n = 0
    with open(src) as fin, open(dst, "w") as fout:
        for line in fin:
            rec = json.loads(line)
            frame = rec["frame"]
            params = frame.get("params") or {}
            if frame.get("method") == "event" and params.get("type") in GLOBAL_EVENTS:
                params["payload"] = {k: None for k in (params.get("payload") or {})}
            if params.get("type") == "gateway.ready":
                params.get("payload", {}).pop("skin", None)
            if isinstance(frame.get("result"), dict) and "skin" in frame["result"]:
                frame["result"]["skin"] = None
            if frame.get("method") == "image.attach_bytes":
                params["content_base64"] = "<base64 omitted>"
            rec["frame"] = scrub(frame)
            fout.write(json.dumps(rec, ensure_ascii=False) + "\n")
            n += 1
    print("%s: %d frames" % (dst, n))


main(sys.argv[1], sys.argv[2])
