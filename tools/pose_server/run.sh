#!/bin/bash
# Usage: ./run.sh [server.py args], default: --backend rtmlib --model body-balanced
# Needs Python >= 3.10 (rtmlib). Override with PYTHON=/path/to/python3.x
set -e
cd "$(dirname "$0")"
PY="${PYTHON:-python3}"
ADB="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"
if [ ! -d .venv ]; then
  "$PY" -m venv .venv
  .venv/bin/pip install -r requirements.txt   # downloads packages: ask owner first
fi
"$ADB" reverse tcp:8765 tcp:8765 || echo "adb reverse failed (phone not connected?)"
if [ $# -eq 0 ]; then set -- --backend rtmlib --model body-balanced; fi
exec .venv/bin/python server.py "$@"
