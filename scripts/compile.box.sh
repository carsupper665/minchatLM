#!/usr/bin/env bash
# Development-box entry. The portable build is compile.sh (version v1.0.0-beta2.6r45).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
exec "$ROOT/compile.sh"
