#!/usr/bin/env bash
# Compile and run the standalone unit/integration tests (main() runners, not JUnit).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export MINE_CHAT_LM_OUT="${MINE_CHAT_LM_OUT:-$ROOT/out}"
export MINE_CHAT_LM_SCRIPTS="${MINE_CHAT_LM_SCRIPTS:-$ROOT/scripts}"
PURE=0
if [ "${1:-}" = "--pure" ]; then PURE=1; fi

# Reuse compile.sh to produce classes + populate the same environment.
if [ "$PURE" != 1 ]; then
  "$ROOT/compile.sh"
fi

# Recreate the compile classpath the same way compile.sh does.
# shellcheck disable=SC1091
# Source-less: re-invoke a tiny classpath helper by running compile in dry fashion is messy,
# so we reconstruct the same roots here.
TESTENV="${MINE_CHAT_LM_TESTENV:-}"
if [ -z "$TESTENV" ]; then
  for d in "$ROOT/../testenv" "$ROOT/testenv" /workspace/mine-chat-lm/testenv; do
    if [ -d "$d/client/libraries" ] || [ -d "$d/dedicated/libraries" ]; then
      TESTENV="$d"
      break
    fi
  done
fi
if [ -z "${TESTENV:-}" ] && [ "$PURE" != 1 ]; then
  echo "error: set MINE_CHAT_LM_TESTENV (see docs/TESTING.md). Pure Java tests: $0 --pure" >&2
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
      /workspace/mine-chat-lm/tools/jdk-21-full \
      /workspace/mine-chat-lm/tools/jdk-21; do
    if [ -x "$d/bin/javac" ]; then
      JAVAC="$d/bin/javac"
      JAVA="$d/bin/java"
      break
    fi
  done
fi
JAVAC="${JAVAC:-$(command -v javac)}"
JAVA="${JAVA:-$(command -v java)}"
ASM=""
if [ -n "$TESTENV" ]; then
  ASM="$(find "$TESTENV/" -name 'asm-9*.jar' -printf '%f\t%p\n' 2>/dev/null | sort -V | tail -1 | cut -f2- || true)"
fi

if [ "$PURE" = 1 ]; then
  if [ -z "$ASM" ]; then
    ASM=/tmp/asm-9.10.1.jar
    if [ ! -s "$ASM" ]; then
      curl -fsSL -o "$ASM" https://repo1.maven.org/maven2/org/ow2/asm/asm/9.10.1/asm-9.10.1.jar
    fi
  fi
  GSON=""
  if [ -n "${TESTENV:-}" ]; then
    GSON="$(find "$TESTENV/" -name 'gson-2.10.1.jar' 2>/dev/null | head -1 || true)"
  fi
  if [ -z "${GSON:-}" ] || [ ! -f "$GSON" ]; then
    GSON="${GSON:-/tmp/gson-2.10.1.jar}"
    if [ ! -s "$GSON" ]; then
      curl -fsSL -o "$GSON" https://repo1.maven.org/maven2/com/google/code/gson/gson/2.10.1/gson-2.10.1.jar
    fi
  fi
  SLF4J=""
  if [ -n "$TESTENV" ]; then
    SLF4J="$(find "$TESTENV/" -name 'slf4j-api-2.0.9.jar' 2>/dev/null | head -1 || true)"
  fi
  if [ -z "$SLF4J" ]; then
    SLF4J=/tmp/slf4j-api-2.0.9.jar
    if [ ! -s "$SLF4J" ]; then
      curl -fsSL -o "$SLF4J" https://repo1.maven.org/maven2/org/slf4j/slf4j-api/2.0.9/slf4j-api-2.0.9.jar
    fi
  fi
  PURE_CP="$GSON:$ASM:$SLF4J"
  PURE_OUT="$ROOT/out-pure"
  rm -rf "$PURE_OUT"
  mkdir -p "$PURE_OUT"
  "$JAVAC" --release 21 -proc:none -encoding UTF-8 -Xlint:none -cp "$PURE_CP" -d "$PURE_OUT" \
    "$ROOT/src-shared/minechatlm/text/ZhConv.java" \
    "$ROOT/src-shared/minechatlm/net/ImageFit.java" \
    "$ROOT/src-shared/minechatlm/util/JsonUtil.java" \
    "$ROOT/src-shared/minechatlm/ConfigDir.java" \
    "$ROOT/src-server/minechatlm/SessionManager.java" \
    "$ROOT/tests/minechatlm/SessionManagerTest.java" \
    "$ROOT/tests/minechatlm/ConfigDirTest.java" \
    "$ROOT/src-server/minechatlm/CodexAppServer.java" \
    "$ROOT/tests/minechatlm/CodexAppServerTest.java" \
    "$ROOT/src-server/minechatlm/ToolPolicy.java" \
    "$ROOT/tests/minechatlm/ToolPolicyTest.java" \
    "$ROOT/src-server/minechatlm/CliWebSearch.java" \
    "$ROOT/tests/minechatlm/CliWebSearchTest.java" \
    "$ROOT/src-server/minechatlm/InspectionFacts.java" \
    "$ROOT/src-server/minechatlm/ModCodeFacts.java" \
    "$ROOT/tests/minechatlm/ModCodeFactsTest.java" \
    "$ROOT/tests/minechatlm/InspectionFactsTest.java" \
    "$ROOT/src-server/minechatlm/Tokens.java" \
    "$ROOT/src-server/minechatlm/KbFacts.java" \
    "$ROOT/src-server/minechatlm/KbObtain.java" \
    "$ROOT/tests/minechatlm/KbObtainTest.java" \
    "$ROOT/tests/minechatlm/KbWorldgenTest.java" \
    "$ROOT/src-server/minechatlm/TradeSnapshot.java" \
    "$ROOT/tests/minechatlm/TradeSnapshotTest.java" \
    "$ROOT/src-server/minechatlm/KbLookup.java" \
    "$ROOT/tests/minechatlm/KbLookupTest.java" \
    "$ROOT/src-server/minechatlm/KnowledgeIndex.java" \
    "$ROOT/src-server/minechatlm/KbExtractor.java" \
    "$ROOT/src-server/minechatlm/KbResources.java" \
    "$ROOT/src-server/minechatlm/KbFileTools.java" \
    "$ROOT/tests/minechatlm/KbFileToolsTest.java" \
    "$ROOT/src-server/minechatlm/WebNotes.java" \
    "$ROOT/tests/minechatlm/WebNotesTest.java" \
    "$ROOT/src-server/minechatlm/StreamEvents.java" \
    "$ROOT/src-server/minechatlm/locate/CarverStarts.java" \
    "$ROOT/tests/minechatlm/locate/CarverStartsTest.java" \
    "$ROOT/src-server/minechatlm/locate/FeaturePlacement.java" \
    "$ROOT/tests/minechatlm/locate/FeaturePlacementTest.java" \
    "$ROOT/src-server/minechatlm/locate/WorldTools.java" \
    "$ROOT/tests/minechatlm/locate/WorldToolsTest.java" \
    "$ROOT/src-client/minechatlm/client/ItemNames.java" \
    "$ROOT/src-client/minechatlm/client/ClientState.java" \
    "$ROOT/src-client/minechatlm/client/BareItemIds.java" \
    "$ROOT/src-client/minechatlm/client/LegacyKeyOption.java" \
    "$ROOT/src-client/minechatlm/client/SlashCommands.java" \
    "$ROOT/src-client/minechatlm/client/WindowsDib.java" \
    "$ROOT/tests/minechatlm/text/ZhConvTest.java" \
    "$ROOT/tests/minechatlm/TokensTest.java" \
    "$ROOT/tests/minechatlm/ModVersionTest.java" \
    "$ROOT/tests/minechatlm/KnowledgeIndexTest.java" \
    "$ROOT/tests/minechatlm/UsageTutorialsTest.java" \
    "$ROOT/tests/minechatlm/VanillaKnowledgeTest.java" \
    "$ROOT/tests/minechatlm/TokenizePunctuationReproTest.java" \
    "$ROOT/tests/minechatlm/StreamEventsTest.java" \
    "$ROOT/tests/minechatlm/McpScriptSyncTest.java" \
    "$ROOT/tests/minechatlm/ImageFitSelfTest.java" \
    "$ROOT/tests/minechatlm/client/ItemNamesTest.java" \
    "$ROOT/tests/minechatlm/client/AdvisorFlowTest.java" \
    "$ROOT/tests/minechatlm/client/BareItemIdsTest.java" \
    "$ROOT/tests/minechatlm/client/LegacyKeyOptionTest.java" \
    "$ROOT/tests/minechatlm/client/SendLagReproTest.java" \
    "$ROOT/tests/minechatlm/client/SlashCommandsTest.java" \
    "$ROOT/tests/minechatlm/client/SlashServerCommandTest.java" \
    "$ROOT/tests/minechatlm/client/WindowsDibTest.java"
  export MINE_CHAT_LM_ROOT="$ROOT"
  for c in \
    minechatlm.SessionManagerTest \
    minechatlm.locate.CarverStartsTest \
    minechatlm.locate.FeaturePlacementTest \
    minechatlm.text.ZhConvTest \
    minechatlm.client.ItemNamesTest \
    minechatlm.client.AdvisorFlowTest \
    minechatlm.client.BareItemIdsTest \
    minechatlm.client.LegacyKeyOptionTest \
    minechatlm.client.SendLagReproTest \
    minechatlm.client.SlashCommandsTest \
    minechatlm.client.SlashServerCommandTest \
    minechatlm.client.WindowsDibTest \
    minechatlm.ConfigDirTest \
    minechatlm.McpScriptSyncTest \
    minechatlm.ImageFitSelfTest \
    minechatlm.CliWebSearchTest \
    minechatlm.ToolPolicyTest \
    minechatlm.CodexAppServerTest \
    minechatlm.InspectionFactsTest \
    minechatlm.ModCodeFactsTest \
    minechatlm.TokensTest \
    minechatlm.ModVersionTest \
    minechatlm.KbLookupTest \
    minechatlm.KnowledgeIndexTest \
    minechatlm.KbObtainTest \
    minechatlm.KbWorldgenTest \
    minechatlm.UsageTutorialsTest \
    minechatlm.TradeSnapshotTest \
    minechatlm.VanillaKnowledgeTest \
    minechatlm.KbFileToolsTest \
    minechatlm.WebNotesTest \
    minechatlm.TokenizePunctuationReproTest \
    minechatlm.StreamEventsTest \
    minechatlm.locate.WorldToolsTest
  do
    echo "======= $c ======="
    "$JAVA" -Dminechatlm.root="$ROOT" -cp "$PURE_OUT:$PURE_CP" "$c"
  done
  if [ -z "$TESTENV" ]; then
    echo "ResearchSkillTest, KbToolsTest and StructureLogicTest skipped: set MINE_CHAT_LM_TESTENV for their classpath"
    echo "pure tests ok"
    exit 0
  fi
fi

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
findjar() { find "$CLIB" "$LIB" -name "$1" 2>/dev/null | head -1 || true; }
CP="$MINE_CHAT_LM_OUT"
add "$ASM"
add "$CLIB/net/neoforged/neoforge/21.1.266/neoforge-21.1.266-universal.jar"
add "$CLIB/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-srg.jar"
add "$CLIB/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-extra.jar"
add "$LIB/net/minecraft/server/1.21.1-20240808.144430/server-1.21.1-20240808.144430-srg.jar"
add "$(findjar mergetool-2.0.0-api.jar)"
for j in bus-8.0.5.jar loader-4.0.45.jar brigadier-1.3.10.jar authlib-6.0.54.jar gson-2.10.1.jar \
         slf4j-api-2.0.9.jar guava-32.1.2-jre.jar failureaccess-1.0.1.jar log4j-api-2.22.1.jar fastutil-8.5.12.jar \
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

if [ "$PURE" = 1 ]; then
  "$JAVAC" --release 21 -proc:none -encoding UTF-8 -Xlint:none -cp "$PURE_OUT:${CP#*:}" -d "$PURE_OUT" \
    -sourcepath "$ROOT/src-server:$ROOT/src-shared:$ROOT/src-client" "$ROOT/tests/minechatlm/CliProviderTest.java" \
    "$ROOT/tests/minechatlm/CliResidentExitTest.java" \
    "$ROOT/tests/minechatlm/CliResidentFix11Test.java" \
    "$ROOT/tests/minechatlm/ResearchSkillTest.java" \
    "$ROOT/tests/minechatlm/client/ItemQueryIronTest.java" \
    "$ROOT/tests/minechatlm/KbObtainToolTest.java" \
    "$ROOT/tests/minechatlm/AskLocationTest.java" \
    "$ROOT/tests/minechatlm/AskParallelTest.java" \
    "$ROOT/tests/minechatlm/AskSessionAdmissionTest.java" \
    "$ROOT/tests/minechatlm/AskLifecycleCleanupTest.java" \
    "$ROOT/tests/minechatlm/AskResumeRecoveryTest.java" \
    "$ROOT/tests/minechatlm/WhitelistStatusTest.java" \
    "$ROOT/tests/minechatlm/client/AiModeStatusTest.java" \
    "$ROOT/tests/minechatlm/NativeCompactTest.java" \
    "$ROOT/tests/minechatlm/PlayerPipelineTest.java" \
    "$ROOT/tests/minechatlm/KbToolsTest.java" "$ROOT/tests/minechatlm/LootChancesTest.java" "$ROOT/tests/minechatlm/locate/StructureLogicTest.java" \
    "$ROOT/tests/minechatlm/SessionStoreTest.java"
  for c in minechatlm.AskLifecycleCleanupTest minechatlm.AskResumeRecoveryTest minechatlm.WhitelistStatusTest minechatlm.client.AiModeStatusTest \
    minechatlm.NativeCompactTest minechatlm.PlayerPipelineTest minechatlm.AskSessionAdmissionTest minechatlm.AskLocationTest minechatlm.AskParallelTest minechatlm.CliProviderTest minechatlm.CliResidentExitTest minechatlm.CliResidentFix11Test minechatlm.ResearchSkillTest minechatlm.KbObtainToolTest minechatlm.KbToolsTest minechatlm.LootChancesTest minechatlm.locate.StructureLogicTest minechatlm.SessionStoreTest; do
    echo "======= $c ======="
    "$JAVA" -Dminechatlm.root="$ROOT" -cp "$PURE_OUT:$ROOT/src-server:${CP#*:}" "$c"
  done
  "$JAVA" -cp "$PURE_OUT:${CP#*:}" minechatlm.client.ItemQueryIronTest
  echo "pure tests ok"
  exit 0
fi

TEST_OUT="$ROOT/out-tests"
rm -rf "$TEST_OUT"
mkdir -p "$TEST_OUT"
mapfile -t TESTS < <(find "$ROOT/tests" -name '*.java' | sort)
echo "Compiling ${#TESTS[@]} test files"
"$JAVAC" --release 21 -proc:none -encoding UTF-8 -Xlint:none -cp "${CP#:}" -d "$TEST_OUT" "${TESTS[@]}"

run() {
  echo "======= $* ======="
  "$JAVA" -Dminechatlm.root="$ROOT" -cp "$TEST_OUT:${CP#:}" "$@"
}

run minechatlm.locate.CarverStartsTest
run minechatlm.locate.FeaturePlacementTest
run minechatlm.CliParseTest
run minechatlm.VanillaKnowledgeTest
run minechatlm.KbFileToolsTest
run minechatlm.WebNotesTest
run minechatlm.VanillaAssetsTest
run minechatlm.GrokArgvTest
run minechatlm.client.WindowsDibTest
run minechatlm.CliInvokeTest
run minechatlm.CodexAppServerTest
run minechatlm.ToolPolicyTest
if [ "${MINE_CHAT_LM_CONTRACT:-}" = "1" ]; then
  run minechatlm.ToolPolicyContractTest
fi
# REV-13 補齊既有漏跑測試
run minechatlm.ImageFitTest
run minechatlm.CliResidentTest
run minechatlm.CliResidentExitTest
run minechatlm.CliResidentFix11Test
run minechatlm.NativeCompactTest
run minechatlm.PlayerPipelineTest
run minechatlm.CliProviderTest
run minechatlm.client.ItemNamesTest
run minechatlm.client.BareItemIdsTest
run minechatlm.client.LegacyKeyOptionTest
run minechatlm.client.SendLagReproTest
run minechatlm.client.SlashCommandsTest
run minechatlm.client.SlashServerCommandTest
run minechatlm.client.ItemQueryIronTest
# 新增行為保護測試（對應 docs/tickets/T-01 ~ T-08）
run minechatlm.text.ZhConvTest
run minechatlm.CliWebSearchTest
run minechatlm.InspectionFactsTest
run minechatlm.ModCodeFactsTest
run minechatlm.TokensTest
run minechatlm.ModVersionTest
run minechatlm.KbLookupTest
run minechatlm.KbToolsTest
run minechatlm.KbObtainToolTest
run minechatlm.LootChancesTest
run minechatlm.KnowledgeIndexTest
run minechatlm.KbObtainTest
run minechatlm.KbWorldgenTest
run minechatlm.UsageTutorialsTest
run minechatlm.TradeSnapshotTest
run minechatlm.StreamEventsTest
run minechatlm.McpScriptSyncTest
run minechatlm.ImageFitSelfTest
run minechatlm.AiConfigAndWslTest
run minechatlm.ConfigDirTest
run minechatlm.SessionPromptTest
run minechatlm.SessionStoreTest
run minechatlm.SessionManagerTest
run minechatlm.AskSessionAdmissionTest
run minechatlm.AskLifecycleCleanupTest
run minechatlm.AskResumeRecoveryTest
run minechatlm.WhitelistStatusTest
run minechatlm.client.AiModeStatusTest
run minechatlm.ResearchSkillTest
run minechatlm.locate.StructureLogicTest
run minechatlm.locate.WorldToolsTest
run minechatlm.client.recipe.UnifiedRecipeBookTest
run minechatlm.client.AdvisorScreenThinkTest
run minechatlm.client.AdvisorFlowTest
# 問題重現測試：T-01 / T-02 / T-06 修正後納入必跑。
run minechatlm.AskQuotaReproTest
run minechatlm.AskLocationTest
run minechatlm.AskParallelTest
run minechatlm.KbGatewayTest
run minechatlm.TokenizePunctuationReproTest
run minechatlm.CliExecTimeoutTest
echo "all tests ok"
