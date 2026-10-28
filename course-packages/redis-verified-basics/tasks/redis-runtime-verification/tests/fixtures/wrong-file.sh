#!/usr/bin/env bash
set -euo pipefail
mkdir -p /workspace/data
redis-server --port 6379 --bind 127.0.0.1 --appendonly yes --daemonize yes --dir /workspace/data
for i in {1..30}; do if redis-cli PING >/dev/null 2>&1; then exit 0; fi; sleep 0.1; done
exit 1
