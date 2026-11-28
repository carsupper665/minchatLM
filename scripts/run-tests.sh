#!/usr/bin/env bash
# Compile and run the standalone unit/integration tests (main() runners, not JUnit).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export LUNCHTIME_OUT="${LUNCHTIME_OUT:-$ROOT/out}"
export LUNCHTIME_SCRIPTS="${LUNCHTIME_SCRIPTS:-$ROOT/scripts}"

# Reuse compile.sh to produce classes + populate the same environment.
# If the jar is already built, still require testenv for the classpath.
if [ ! -d "$LUNCHTIME_OUT/lunchtime" ]; then
  "$ROOT/compile.sh"
fi

# Recreate the compile classpath the same way compile.sh does.
# shellcheck disable=SC1091
# Source-less: re-invoke a tiny classpath helper by running compile in dry fashion is messy,
# so we reconstruct the same roots here.
TESTENV="${LUNCHTIME_TESTENV:-}"
if [ -z "$TESTENV" ]; then
  for d in "$ROOT/../testenv" "$ROOT/testenv" /workspace/lunchtime-trim/testenv; do
    if [ -d "$d/client/libraries" ] || [ -d "$d/dedicated/libraries" ]; then
      TESTENV="$d"
      break
    fi
  done
fi
if [ -z "${TESTENV:-}" ]; then
  echo "error: set LUNCHTIME_TESTENV (see docs/TESTING.md)" >&2
  exit 1
fi

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
  JAVAC="$JAVA_HOME/bin/javac"
  JAVA="$JAVA_HOME/bin/java"
elif [ -n "${JAVAC:-}" ]; then
  JAVA="${JAVA:-$(dirname "$JAVAC")/java}"
else
  for d in \
      /tmp/jdk21-full/jdk-21.0.13.1+2 \
      /workspace/lunchtime-trim/tools/jdk-21-full \
      /workspace/lunchtime-trim/tools/jdk-21; do
    if [ -x "$d/bin/javac" ]; then
      JAVAC="$d/bin/javac"
      JAVA="$d/bin/java"
      break
    fi
  done
fi
JAVAC="${JAVAC:-$(command -v javac)}"
JAVA="${JAVA:-$(command -v java)}"

LIB="$TESTENV/dedicated/libraries"
CLIB="$TESTENV/client/libraries"
CMODS="$TESTENV/client/mods"
XEI="${LUNCHTIME_XEI:-}"
if [ -z "$XEI" ]; then
  for d in "$ROOT/../tools/xei-jars" /workspace/lunchtime-trim/tools/xei-jars /tmp/xei-jars; do
    if [ -d "$d" ]; then XEI="$d"; break; fi
  done
fi
add() { [ -n "${1:-}" ] && [ -f "$1" ] && CP="$CP:$1"; return 0; }
findjar() { find "$CLIB" "$LIB" -name "$1" 2>/dev/null | head -1 || true; }
CP="$LUNCHTIME_OUT"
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
add "$CMODS/emi-1.1.24+1.21.1+neoforge.jar"
add "${XEI:+$XEI/jei-1.21.1-neoforge-19.76.1.482.jar}"
add "${XEI:+$XEI/RoughlyEnoughItems-16.0.799-neoforge.jar}"
add "$CMODS/architectury-13.0.11-neoforge.jar"
add "$CMODS/cloth-config-15.0.140-neoforge.jar"

TEST_OUT="$ROOT/out-tests"
rm -rf "$TEST_OUT"
mkdir -p "$TEST_OUT"
mapfile -t TESTS < <(find "$ROOT/tests" -name '*.java' | sort)
echo "Compiling ${#TESTS[@]} test files"
"$JAVAC" --release 21 -proc:none -encoding UTF-8 -Xlint:none -cp "${CP#:}" -d "$TEST_OUT" "${TESTS[@]}"

run() {
  echo "======= $* ======="
  "$JAVA" -cp "$TEST_OUT:${CP#:}" "$@"
}

run lunchtime.ai.CliParseTest
run lunchtime.ai.GrokArgvTest
run lunchtime.ai.client.WindowsDibTest
run lunchtime.ai.CliInvokeTest
# REV-13 補齊既有漏跑測試
run lunchtime.ai.ImageFitTest
run lunchtime.ai.CliResidentTest
run lunchtime.ai.client.ItemNamesTest
run lunchtime.ai.client.SlashCommandsTest
# 新增行為保護測試（對應 docs/tickets/T-01 ~ T-08）
run lunchtime.ai.text.ZhConvTest
run lunchtime.ai.TokensTest
run lunchtime.ai.KnowledgeIndexTest
run lunchtime.ai.StreamEventsTest
run lunchtime.ai.McpScriptSyncTest
run lunchtime.ai.ImageFitSelfTest
run lunchtime.ai.AiConfigAndWslTest
run lunchtime.ai.locate.StructureLogicTest
run lunchtime.ai.client.recipe.UnifiedRecipeBookTest
run lunchtime.ai.client.AdvisorScreenThinkTest
# 以下為問題重現測試（Repro），對應 Ticket 修復完成後再解除註解納入必跑：
# run lunchtime.ai.AskQuotaReproTest            # T-01 / REV-01
# run lunchtime.ai.KbGatewayTest                # T-02 / REV-03
# run lunchtime.ai.TokenizePunctuationReproTest # T-06 / REV-11
echo "all tests ok"
