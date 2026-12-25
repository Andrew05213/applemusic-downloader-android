#!/usr/bin/env bash
set -euo pipefail
exec python3 android/preview_check.py --phase "${1:-navigation}"
