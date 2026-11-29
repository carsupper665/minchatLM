#!/usr/bin/env bash
# Compile and run the standalone unit/integration tests (main() runners, not JUnit).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export LUNCHTIME_OUT="${LUNCHTIME_OUT:-$ROOT/out}"
export LUNCHTIME_SCRIPTS="${LUNCHTIME_SCRIPTS:-$ROOT/scripts}"
PURE=0
if [ "${1:-}" = "--pure" ]; then PURE=1; fi

# Reuse compile.sh to produce classes + populate the same environment.
# If the jar is already built, still require testenv for the classpath.
if [ "$PURE" != 1 ] && [ ! -d "$LUNCHTIME_OUT/lunchtime" ]; then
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
if [ -z "${TESTENV:-}" ] && [ "$PURE" != 1 ]; then
  echo "error: set LUNCHTIME_TESTENV (see docs/TESTING.md). Pure Java tests: $0 --pure" >&2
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

if [ "$PURE" = 1 ]; then
  GSON=""
  if [ -n "${TESTENV:-}" ]; then
    GSON="$(find "$TESTENV" -name 'gson-2.10.1.jar' 2>/dev/null | head -1 || true)"
  fi
  if [ -z "${GSON:-}" ] || [ ! -f "$GSON" ]; then
    GSON="${GSON:-/tmp/gson-2.10.1.jar}"
    if [ ! -s "$GSON" ]; then
      curl -fsSL -o "$GSON" https://repo1.maven.org/maven2/com/google/code/gson/gson/2.10.1/gson-2.10.1.jar
    fi
  fi
  PURE_OUT="$ROOT/out-pure"
  rm -rf "$PURE_OUT"
  mkdir -p "$PURE_OUT"
  "$JAVAC" --release 21 -proc:none -encoding UTF-8 -Xlint:none -cp "$GSON" -d "$PURE_OUT" \
    "$ROOT/src-shared/lunchtime/ai/text/ZhConv.java" \
    "$ROOT/src-shared/lunchtime/ai/net/ImageFit.java" \
    "$ROOT/src-shared/lunchtime/ai/util/JsonUtil.java" \
    "$ROOT/src-server/lunchtime/ai/CliWebSearch.java" \
    "$ROOT/tests/lunchtime/ai/CliWebSearchTest.java" \
    "$ROOT/src-server/lunchtime/ai/InspectionFacts.java" \
    "$ROOT/src-server/lunchtime/ai/ModCodeFacts.java" \
    "$ROOT/tests/lunchtime/ai/ModCodeFactsTest.java" \
    "$ROOT/tests/lunchtime/ai/InspectionFactsTest.java" \
    "$ROOT/src-server/lunchtime/ai/Tokens.java" \
    "$ROOT/src-server/lunchtime/ai/KbFacts.java" \
    "$ROOT/src-server/lunchtime/ai/KbObtain.java" \
    "$ROOT/src-server/lunchtime/ai/KnowledgeIndex.java" \
    "$ROOT/src-server/lunchtime/ai/KbExtractor.java" \
    "$ROOT/src-server/lunchtime/ai/KbReadSource.java" \
    "$ROOT/src-server/lunchtime/ai/StreamEvents.java" \
    "$ROOT/src-client/lunchtime/ai/client/ItemNames.java" \
    "$ROOT/src-client/lunchtime/ai/client/BareItemIds.java" \
    "$ROOT/tests/lunchtime/ai/client/BareItemIdsTest.java" \
    "$ROOT/src-client/lunchtime/ai/client/SlashCommands.java" \
    "$ROOT/src-client/lunchtime/ai/client/WindowsDib.java" \
    "$ROOT/tests/lunchtime/ai/text/ZhConvTest.java" \
    "$ROOT/tests/lunchtime/ai/TokensTest.java" \
    "$ROOT/tests/lunchtime/ai/ModVersionTest.java" \
    "$ROOT/tests/lunchtime/ai/KnowledgeIndexTest.java" \
    "$ROOT/tests/lunchtime/ai/KnowledgeDocsTest.java" \
    "$ROOT/tests/lunchtime/ai/KbObtainTest.java" \
    "$ROOT/tests/lunchtime/ai/KbVanillaTest.java" \
    "$ROOT/tests/lunchtime/ai/TokenizePunctuationReproTest.java" \
    "$ROOT/tests/lunchtime/ai/StreamEventsTest.java" \
    "$ROOT/tests/lunchtime/ai/McpScriptSyncTest.java" \
    "$ROOT/tests/lunchtime/ai/ImageFitSelfTest.java" \
    "$ROOT/tests/lunchtime/ai/client/ItemNamesTest.java" \
    "$ROOT/tests/lunchtime/ai/client/SendLagReproTest.java" \
    "$ROOT/tests/lunchtime/ai/client/SlashCommandsTest.java" \
    "$ROOT/tests/lunchtime/ai/client/WindowsDibTest.java"
  export LUNCHTIME_ROOT="$ROOT"
  for c in \
    lunchtime.ai.text.ZhConvTest \
    lunchtime.ai.client.ItemNamesTest \
    lunchtime.ai.client.BareItemIdsTest \
    lunchtime.ai.client.SendLagReproTest \
    lunchtime.ai.client.SlashCommandsTest \
    lunchtime.ai.client.WindowsDibTest \
    lunchtime.ai.McpScriptSyncTest \
    lunchtime.ai.ImageFitSelfTest \
    lunchtime.ai.CliWebSearchTest \
    lunchtime.ai.InspectionFactsTest \
    lunchtime.ai.ModCodeFactsTest \
    lunchtime.ai.TokensTest \
    lunchtime.ai.ModVersionTest \
    lunchtime.ai.KnowledgeIndexTest \
    lunchtime.ai.KnowledgeDocsTest \
    lunchtime.ai.KbObtainTest \
    lunchtime.ai.KbVanillaTest \
    lunchtime.ai.TokenizePunctuationReproTest \
    lunchtime.ai.StreamEventsTest
  do
    echo "======= $c ======="
    "$JAVA" -Dlunchtime.root="$ROOT" -cp "$PURE_OUT:$GSON" "$c"
  done
  echo "pure tests ok"
  exit 0
fi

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
  "$JAVA" -Dlunchtime.root="$ROOT" -cp "$TEST_OUT:${CP#:}" "$@"
}

run lunchtime.ai.CliParseTest
run lunchtime.ai.GrokArgvTest
run lunchtime.ai.client.WindowsDibTest
run lunchtime.ai.CliInvokeTest
# REV-13 補齊既有漏跑測試
run lunchtime.ai.ImageFitTest
run lunchtime.ai.CliResidentTest
run lunchtime.ai.client.ItemNamesTest
run lunchtime.ai.client.BareItemIdsTest
run lunchtime.ai.client.SendLagReproTest
run lunchtime.ai.client.SlashCommandsTest
# 新增行為保護測試（對應 docs/tickets/T-01 ~ T-08）
run lunchtime.ai.text.ZhConvTest
run lunchtime.ai.CliWebSearchTest
run lunchtime.ai.InspectionFactsTest
run lunchtime.ai.ModCodeFactsTest
run lunchtime.ai.TokensTest
run lunchtime.ai.ModVersionTest
run lunchtime.ai.KnowledgeIndexTest
run lunchtime.ai.KnowledgeDocsTest
run lunchtime.ai.CreatePonderTest
run lunchtime.ai.KbObtainTest
run lunchtime.ai.KbVanillaTest
run lunchtime.ai.StreamEventsTest
run lunchtime.ai.McpScriptSyncTest
run lunchtime.ai.ImageFitSelfTest
run lunchtime.ai.AiConfigAndWslTest
run lunchtime.ai.locate.StructureLogicTest
run lunchtime.ai.client.recipe.UnifiedRecipeBookTest
run lunchtime.ai.client.AdvisorScreenThinkTest
# 問題重現測試：T-01 / T-02 / T-06 修正後納入必跑。
run lunchtime.ai.AskQuotaReproTest
run lunchtime.ai.KbGatewayTest
run lunchtime.ai.TokenizePunctuationReproTest
run lunchtime.ai.CliExecTimeoutTest
echo "all tests ok"
