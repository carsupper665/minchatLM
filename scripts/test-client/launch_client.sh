#!/usr/bin/env bash
# Headless-friendly Minecraft client launcher. Start Xvfb first (see docs/TESTING.md).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
if [ -z "${JAVA_HOME:-}" ]; then
  for d in \
      /tmp/jdk21-full/jdk-21.0.13.1+2 \
      /workspace/mine-chat-lm/tools/jdk-21-full \
      /workspace/mine-chat-lm/tools/jdk-21; do
    if [ -x "$d/bin/java" ]; then export JAVA_HOME="$d"; break; fi
  done
fi
if [ -n "${JAVA_HOME:-}" ]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi
export DISPLAY="${DISPLAY:-:6}"
export LIBGL_ALWAYS_SOFTWARE="${LIBGL_ALWAYS_SOFTWARE:-1}"
export GALLIUM_DRIVER="${GALLIUM_DRIVER:-llvmpipe}"
export MESA_GL_VERSION_OVERRIDE="${MESA_GL_VERSION_OVERRIDE:-4.6}"
export MESA_GLSL_VERSION_OVERRIDE="${MESA_GLSL_VERSION_OVERRIDE:-460}"
export MINE_CHAT_LM_TESTENV="${MINE_CHAT_LM_TESTENV:-$ROOT/../testenv}"
PY="${MINE_CHAT_LM_PYTHON:-python3}"
exec "$PY" "$(dirname "$0")/launch_client.py" "$@"
