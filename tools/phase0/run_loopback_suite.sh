#!/usr/bin/env bash
# Runs V5-V8 on loopback and leaves only sanitized captures behind.
# WRITES to the real server: 4 labelled test sessions, 5 model turns.
set -uo pipefail
cd "$(dirname "$0")"
PY="$HOME/.hermes/hermes-agent/venv/bin/python"
PROFILE="${1:-default}"
ARG=""; [ "$PROFILE" != "default" ] && ARG="$PROFILE"
RAW="$(mktemp -d)"
mkdir -p captures logs
for t in v5_roundtrip v6_replay v7_approval v8_media; do
  v="${t%%_*}"
  "$PY" "$t.py" "$RAW/$v.raw.jsonl" $ARG > "logs/${v}_${PROFILE}.log" 2>&1
  echo "$t exit=$? ($(grep -c . "logs/${v}_${PROFILE}.log") log lines)"
  [ -s "$RAW/$v.raw.jsonl" ] && python3 sanitize_capture.py "$RAW/$v.raw.jsonl" "captures/${v}_${PROFILE}.jsonl"
done
rm -rf "$RAW"
echo "--- leak scan (expect 0 per file)"
grep -c -iE "sk-a|/home/$USER|system_prompt|credential_hint|ts\.net" captures/*.jsonl
