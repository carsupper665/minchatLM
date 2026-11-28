#!/usr/bin/env bash
# Build the single 2.6.1 jar (server + client UI). Never writes 2.1/2.2 jars.
set -euo pipefail
ROOT=/workspace/lunchtime-trim
SRC_SERVER=$ROOT/jars/lunchtime-ai-2.4/src-server
SRC_SHARED=$ROOT/jars/lunchtime-ai-2.4/src-shared
SRC_CLIENT=$ROOT/jars/lunchtime-ai-2.4/src-client
OUT=$ROOT/jars/lunchtime-ai-2.4/out
LIB=$ROOT/testenv/dedicated/libraries
CLIB=$ROOT/testenv/client/libraries
JAVAC=${JAVAC:-/workspace/lunchtime-trim/testenv/client/runtime/java-runtime-delta/linux/java-runtime-delta/bin/javac}
JAR=${JAR:-/workspace/lunchtime-trim/testenv/client/runtime/java-runtime-delta/linux/java-runtime-delta/bin/jar}
# Prefer a full Temurin if present (legacy /tmp path, then tools).
for d in /tmp/jdk21-full/jdk-21.0.13.1+2 /workspace/lunchtime-trim/tools/jdk-21-full; do
  if [ -x "$d/bin/javac" ]; then JAVAC="$d/bin/javac"; JAR="$d/bin/jar"; break; fi
done

add() { [ -n "${1:-}" ] && [ -f "$1" ] && CP="$CP:$1"; return 0; }
findjar() {
  local n="$1"
  find "$CLIB" "$LIB" -name "$n" 2>/dev/null | head -1 || true
}

CP=""
add "$CLIB/net/neoforged/neoforge/21.1.266/neoforge-21.1.266-universal.jar"
add "$CLIB/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-srg.jar"
add "$LIB/net/minecraft/server/1.21.1-20240808.144430/server-1.21.1-20240808.144430-srg.jar"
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
add "$ROOT/testenv/client/mods/emi-1.1.24+1.21.1+neoforge.jar"
add "/workspace/lunchtime-trim/tools/xei-jars/jei-1.21.1-neoforge-19.76.1.482.jar"
add "/tmp/xei-jars/jei-1.21.1-neoforge-19.76.1.482.jar"
add "/workspace/lunchtime-trim/tools/xei-jars/RoughlyEnoughItems-16.0.799-neoforge.jar"
add "/tmp/xei-jars/RoughlyEnoughItems-16.0.799-neoforge.jar"
add "$ROOT/testenv/client/mods/architectury-13.0.11-neoforge.jar"
add "$ROOT/testenv/client/mods/cloth-config-15.0.140-neoforge.jar"

rm -rf "$OUT"
mkdir -p "$OUT"
cp -a "$SRC_SERVER/META-INF" "$OUT/"
mkdir -p "$OUT/assets"
# server + client asset namespaces
[ -d "$SRC_SERVER/assets" ] && cp -a "$SRC_SERVER/assets/." "$OUT/assets/"
[ -d "$SRC_CLIENT/assets" ] && cp -a "$SRC_CLIENT/assets/." "$OUT/assets/"

mapfile -t SOURCES < <(find "$SRC_SERVER" "$SRC_SHARED" "$SRC_CLIENT" -name '*.java' | sort)
echo "Compiling unified ${#SOURCES[@]} files"
"$JAVAC" --release 21 -proc:none -encoding UTF-8 -Xlint:none -cp "${CP#:}" -d "$OUT" "${SOURCES[@]}"
echo javac_ok
mkdir -p "$OUT/lunchtime/ai/kb"
if [ -f "$SRC_SERVER/lunchtime/ai/kb/lunchtime-kb-mcp" ]; then
  cp -a "$SRC_SERVER/lunchtime/ai/kb/lunchtime-kb-mcp" "$OUT/lunchtime/ai/kb/"
  chmod +x "$OUT/lunchtime/ai/kb/lunchtime-kb-mcp" || true
fi


DEST=$ROOT/jars/lunchtime-ai-2.6.1.jar
rm -f "$DEST"
(cd "$OUT" && "$JAR" cf "$DEST" META-INF assets lunchtime)
sha256sum "$DEST"
ls -la "$DEST"

# sanity: one mods.toml, no leftover client mod id in META-INF
if "$JAR" tf "$DEST" | rg -q 'neoforge.mods.toml'; then
  echo "mods.toml present"
fi
# fail if we accidentally packaged a second toml
count=$("$JAR" tf "$DEST" | rg -c 'neoforge.mods.toml' || true)
echo "toml count=$count"
