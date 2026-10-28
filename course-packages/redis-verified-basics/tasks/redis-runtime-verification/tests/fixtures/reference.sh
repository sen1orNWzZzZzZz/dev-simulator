#!/usr/bin/env bash
set -euo pipefail
mkdir -p /workspace/data
sed -i 's/^appendonly no/appendonly yes/' /workspace/redis.conf
redis-server /workspace/redis.conf
for i in {1..30}; do if redis-cli PING >/dev/null 2>&1; then exit 0; fi; sleep 0.1; done
exit 1
