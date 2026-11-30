#!/usr/bin/env bash
# Build the single mine-chat-lm-1.0.0-beta2.6r57.jar (server + client UI).
# This is a portable version of scripts/compile.box.sh (the original in-box script).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SRC_SERVER="$ROOT/src-server"
SRC_SHARED="$ROOT/src-shared"
SRC_CLIENT="$ROOT/src-client"
OUT="${MINE_CHAT_LM_OUT:-$ROOT/out}"
DEST="${MINE_CHAT_LM_JAR:-$ROOT/mine-chat-lm-1.0.0-beta2.6r57.jar}"

pick_javac() {
  if [ -n "${JAVAC:-}" ] && [ -x "$JAVAC" ]; then
    return 0
  fi
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
    JAVAC="$JAVA_HOME/bin/javac"
    JAR="${JAR:-$JAVA_HOME/bin/jar}"
    return 0
  fi
  for d in \
      /tmp/jdk21-full/jdk-21.0.13.1+2 \
      /workspace/mine-chat-lm/tools/jdk-21-full \
      /workspace/mine-chat-lm/tools/jdk-21 \
      /workspace/mine-chat-lm/testenv/client/runtime/java-runtime-delta/linux/java-runtime-delta
  do
    if [ -x "$d/bin/javac" ]; then
      JAVAC="$d/bin/javac"
      JAR="$d/bin/jar"
      return 0
    fi
  done
  if command -v javac >/dev/null 2>&1; then
    JAVAC="$(command -v javac)"
    JAR="$(command -v jar)"
    return 0
  fi
  echo "error: javac not found. Install JDK 21 and set JAVA_HOME or JAVAC." >&2
  return 1
}

pick_testenv() {
  if [ -n "${MINE_CHAT_LM_TESTENV:-}" ]; then
    TESTENV="$MINE_CHAT_LM_TESTENV"
    return 0
  fi
  for d in \
      "$ROOT/../testenv" \
      "$ROOT/testenv" \
      /workspace/mine-chat-lm/testenv
  do
    if [ -d "$d/client/libraries" ] || [ -d "$d/dedicated/libraries" ]; then
      TESTENV="$d"
      return 0
    fi
  done
  echo "error: cannot find a NeoForge 1.21.1 testenv with client/libraries." >&2
  echo "Set MINE_CHAT_LM_TESTENV to a directory laid out like the development testenv:" >&2
  echo "  \$MINE_CHAT_LM_TESTENV/client/libraries     (NeoForge + Minecraft client libs)" >&2
  echo "  \$MINE_CHAT_LM_TESTENV/dedicated/libraries  (Minecraft server libs)" >&2
  echo "  \$MINE_CHAT_LM_TESTENV/client/mods          (EMI / Architectury / Cloth Config, optional)" >&2
  echo "See docs/TESTING.md." >&2
  return 1
}

pick_javac
pick_testenv
JAR="${JAR:-$(dirname "$JAVAC")/jar}"
LIB="$TESTENV/dedicated/libraries"
CLIB="$TESTENV/client/libraries"
CMODS="$TESTENV/client/mods"
XEI="${MINE_CHAT_LM_XEI:-}"
if [ -z "$XEI" ]; then
  for d in "$ROOT/../tools/xei-jars" /workspace/mine-chat-lm/tools/xei-jars /tmp/xei-jars; do
    if [ -d "$d" ]; then XEI="$d"; break; fi
  done
fi

add() { [ -n "${1:-}" ] && [ -f "$1" ] && CP="$CP:$1"; return 0; }
findjar() {
  local n="$1"
  find "$CLIB" "$LIB" -name "$n" 2>/dev/null | head -1 || true
}

CP=""
add "$CLIB/net/neoforged/neoforge/21.1.266/neoforge-21.1.266-universal.jar"
add "$CLIB/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-srg.jar"
add "$LIB/net/minecraft/server/1.21.1-20240808.144430/server-1.21.1-20240808.144430-srg.jar"
add "$(findjar 'asm-9*.jar')"
add "$(findjar mergetool-2.0.0-api.jar)"
for j in bus-8.0.5.jar loader-4.0.45.jar brigadier-1.3.10.jar authlib-6.0.54.jar gson-2.10.1.jar \
         slf4j-api-2.0.9.jar guava-32.1.2-jre.jar log4j-api-2.22.1.jar fastutil-8.5.12.jar \
         datafixerupper-8.0.16.jar logging-1.2.7.jar commons-lang3-3.14.0.jar \
         netty-buffer-4.1.97.Final.jar netty-common-4.1.97.Final.jar netty-codec-4.1.97.Final.jar \
         netty-transport-4.1.97.Final.jar lwjgl-3.3.3.jar lwjgl-glfw-3.3.3.jar \
         lwjgl-opengl-3.3.3.jar jtracy-1.0.20.jar jna-5.14.0.jar jna-platform-5.14.0.jar joml-1.10.5.jar; do
  add "$(findjar $j)"
done

# Optional recipe-viewer APIs (compile only; runtime is optional)
RECIPE_DIR="$SRC_CLIENT/minechatlm/client/recipe"
SOURCE_FILTER=()
recipe_api() {
  local jar="$1" viewer="$2"
  shift 2
  if [ -f "$jar" ]; then
    add "$jar"
  else
    echo "warning: $viewer API jar missing; $viewer integration omitted" >&2
    for source in "$@"; do
      SOURCE_FILTER+=(! -path "$RECIPE_DIR/$source")
    done
  fi
}
recipe_api "$CMODS/emi-1.1.24+1.21.1+neoforge.jar" EMI EmiAdapter.java
recipe_api "${XEI:+$XEI/jei-1.21.1-neoforge-19.76.1.482.jar}" JEI JeiAdapter.java JeiPluginBridge.java
recipe_api "${XEI:+$XEI/RoughlyEnoughItems-16.0.799-neoforge.jar}" REI ReiAdapter.java
add "$CMODS/architectury-13.0.11-neoforge.jar"
add "$CMODS/cloth-config-15.0.140-neoforge.jar"

if [ -z "${CP#:}" ]; then
  echo "error: classpath is empty; check MINE_CHAT_LM_TESTENV libraries." >&2
  exit 1
fi

rm -rf "$OUT"
mkdir -p "$OUT"
cp -a "$SRC_SERVER/META-INF" "$OUT/"
mkdir -p "$OUT/assets"
[ -d "$SRC_SERVER/assets" ] && cp -a "$SRC_SERVER/assets/." "$OUT/assets/"
[ -d "$SRC_CLIENT/assets" ] && cp -a "$SRC_CLIENT/assets/." "$OUT/assets/"

mapfile -t SOURCES < <(find "$SRC_SERVER" "$SRC_SHARED" "$SRC_CLIENT" -name '*.java' "${SOURCE_FILTER[@]}" | sort)
echo "Compiling unified ${#SOURCES[@]} files with $JAVAC"
echo "testenv: $TESTENV"
"$JAVAC" --release 21 -proc:none -encoding UTF-8 -Xlint:none -cp "${CP#:}" -d "$OUT" "${SOURCES[@]}"
echo javac_ok
mkdir -p "$OUT/minechatlm/kb"
if [ -f "$ROOT/scripts/mine-chat-lm-kb-mcp" ]; then
  cp -a "$ROOT/scripts/mine-chat-lm-kb-mcp" "$OUT/minechatlm/kb/mine-chat-lm-kb-mcp"
  chmod +x "$OUT/minechatlm/kb/mine-chat-lm-kb-mcp" || true
fi
cp -a "$SRC_SERVER/minechatlm/skills" "$OUT/minechatlm/"

# Offline builds may supply the Maven Central artifact via VINEFLOWER_JAR.
VF_VERSION=1.11.1
VF_NAME="vineflower-$VF_VERSION.jar"
VF_URL="https://repo.maven.apache.org/maven2/org/vineflower/vineflower/$VF_VERSION/$VF_NAME"
VF_DIR="$OUT/minechatlm/decompiler"
mkdir -p "$VF_DIR"
if [ -n "${VINEFLOWER_JAR:-}" ]; then
  cp "$VINEFLOWER_JAR" "$VF_DIR/vineflower.jar"
else
  curl -fLsS --retry 2 "$VF_URL" -o "$VF_DIR/vineflower.jar" || {
    echo "Download $VF_URL and set VINEFLOWER_JAR to its local path." >&2
    exit 1
  }
fi
"$JAR" tf "$VF_DIR/vineflower.jar" |
  grep -Fx 'org/jetbrains/java/decompiler/main/decompiler/ConsoleDecompiler.class' >/dev/null

rm -f "$DEST"
(cd "$OUT" && "$JAR" cf "$DEST" META-INF assets minechatlm)
sha256sum "$DEST"
ls -la "$DEST"

if command -v rg >/dev/null 2>&1; then
  count=$("$JAR" tf "$DEST" | rg -c 'neoforge.mods.toml' || true)
else
  count=$("$JAR" tf "$DEST" | grep -c 'neoforge.mods.toml' || true)
fi
echo "toml count=$count"
if [ "$count" != "1" ]; then
  echo "error: expected exactly one neoforge.mods.toml, got $count" >&2
  exit 1
fi
echo "mods.toml present"
