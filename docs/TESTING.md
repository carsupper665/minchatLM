# Building and in-game testing (lunchtime-ai 2.5.7)

這份文件說明如何編成 `lunchtime-ai-2.5.7.jar`，以及如何依開發機上的 `/workspace/lunchtime-trim/testenv` 佈局，在 **Xvfb、單人、未開作弊** 的環境跑遊戲內測試。模組 jar、testenv、世界、日誌、JDK、翻譯 dump 與任何憑證都**不要**提交到這個公開 repo。

This document describes how to build the jar and how to stand up an in-game test client matching the development `testenv` layout: **NeoForge 1.21.1 + the EMI pack, Xvfb, singleplayer, cheats off**.

## 1. Build the jar

### Requirements

- **JDK 21** (`javac` / `jar` / `java`). The development box used Temurin 21 when available, otherwise the official launcher `java-runtime-delta`.
- A NeoForge **21.1.266** / Minecraft **1.21.1** library tree, in the same shape as the development testenv:

```
$LUNCHTIME_TESTENV/
  client/libraries/     NeoForge + Minecraft client artifacts
  dedicated/libraries/  Minecraft server artifacts
  client/mods/          EMI and other pack jars (optional at compile time)
```

`compile.sh` also looks at `$LUNCHTIME_XEI` (or `tools/xei-jars/`) for optional JEI / REI API jars used only at compile time.

### Compile-time libraries (by file name)

Resolved from `$LUNCHTIME_TESTENV/client/libraries` and `.../dedicated/libraries`:

- `neoforge-21.1.266-universal.jar` (path `net/neoforged/neoforge/21.1.266/`)
- `client-1.21.1-20240808.144430-srg.jar` (Minecraft client, SRG)
- `server-1.21.1-20240808.144430-srg.jar` (Minecraft server, SRG)
- `mergetool-2.0.0-api.jar`
- `bus-8.0.5.jar`
- `loader-4.0.45.jar`
- `brigadier-1.3.10.jar`
- `authlib-6.0.54.jar`
- `gson-2.10.1.jar`
- `slf4j-api-2.0.9.jar`
- `guava-32.1.2-jre.jar`
- `log4j-api-2.22.1.jar`
- `fastutil-8.5.12.jar`
- `datafixerupper-8.0.16.jar`
- `logging-1.2.7.jar`
- `commons-lang3-3.14.0.jar`
- `netty-buffer-4.1.97.Final.jar`
- `netty-common-4.1.97.Final.jar`
- `netty-codec-4.1.97.Final.jar`
- `netty-transport-4.1.97.Final.jar`
- `lwjgl-3.3.3.jar`
- `lwjgl-glfw-3.3.3.jar`
- `lwjgl-opengl-3.3.3.jar`
- `jtracy-1.0.20.jar`
- `jna-5.14.0.jar`
- `jna-platform-5.14.0.jar`
- `joml-1.10.5.jar`

Optional, compile-only (the jar still runs without them; recipe-viewer adapters are optional at runtime):

- `emi-1.1.24+1.21.1+neoforge.jar` (from `client/mods`)
- `architectury-13.0.11-neoforge.jar`
- `cloth-config-15.0.140-neoforge.jar`
- `jei-1.21.1-neoforge-19.76.1.482.jar` (from `$LUNCHTIME_XEI`)
- `RoughlyEnoughItems-16.0.799-neoforge.jar` (from `$LUNCHTIME_XEI`)

### Commands

```bash
export JAVA_HOME=/path/to/jdk-21
export LUNCHTIME_TESTENV=/path/to/testenv          # layout above
export LUNCHTIME_XEI=/path/to/xei-jars             # optional JEI/REI
./compile.sh
```

This writes `lunchtime-ai-v1.0.0-beta2.6r37.jar` at the repo root and class files under `out/` (both gitignored).

The file `scripts/compile.box.sh` is the original development-box script with hardcoded `/workspace/lunchtime-trim/...` paths. Prefer `./compile.sh`.

### Unit / integration tests

```bash
export LUNCHTIME_TESTENV=/path/to/testenv
export LUNCHTIME_SCRIPTS="$PWD/scripts"            # mock grok / claude / codex
./scripts/run-tests.sh
```

The three `main()` tests are:

- `lunchtime.ai.CliParseTest` — CLI JSON parse, leading-dash argv, WSL path helpers. Optional fixtures at `/tmp/cli-help/` are skipped when missing.
- `lunchtime.ai.client.WindowsDibTest` — synthetic CF_DIB / PNG / CF_HDROP bytes (no Windows required).
- `lunchtime.ai.CliInvokeTest` — talks to `scripts/mock-grok`, `scripts/mock-claude`, `scripts/mock-codex`. Optional unsigned real CLIs are skipped unless `LUNCHTIME_CLI_BIN` (or the development-box npm CLI path) points at `codex` / `claude` binaries.

These tests do **not** launch Minecraft.

## 2. In-game test client (NeoForge 1.21.1 + EMI pack)

Match the development testenv as closely as you can. Do **not** copy the live `testenv` tree into git (worlds, logs, libraries, JDK, and screenshots live there).

### 2.1 Install the game

Python package: `minecraft-launcher-lib`. JDK 21 on `PATH` or in `JAVA_HOME`.

```bash
export JAVA_HOME=/path/to/jdk-21
export LUNCHTIME_TESTENV=/path/to/testenv
export LUNCHTIME_CLIENT="$LUNCHTIME_TESTENV/client"
python3 scripts/test-client/install_client.py
```

This installs **NeoForge 21.1.266** for **Minecraft 1.21.1** into `$LUNCHTIME_CLIENT` and writes `installed_version.txt`.

The official installer jar used on the development box was `neoforge-21.1.266-installer.jar` (not committed).

### 2.2 Mods to put in `client/mods/`

Put the freshly built `lunchtime-ai-2.5.7.jar` here, then the pack and client-side jars listed below (name + version, exactly as they appeared in the development `testenv/client/mods/` on 2026-11-28). **Do not commit any of these jars.**

Recipe viewer used in this pack is **EMI** (not JEI/REI). Keep EMI enabled unless you are specifically testing a JEI or REI fallback.

**This mod (built, not committed):**

- `lunchtime-ai-2.5.7.jar`

**Loader / libraries / recipe viewer:**

- `architectury-13.0.11-neoforge.jar`
- `cloth-config-15.0.140-neoforge.jar`
- `kotlinforforge-5.12.0-all.jar`
- `resourcefulconfig-neoforge-1.21-3.0.11.jar`
- `resourcefullib-neoforge-1.21-3.0.12.jar`
- `emi-1.1.24+1.21.1+neoforge.jar`
- `emi_create_schematics-1.1.0.jar`

**Create and add-ons:**

- `create-1.21.1-6.0.10.jar`
- `create-central-kitchen-2.6.2b.jar`
- `create-enchantment-industry-2.5.4b.jar`
- `create-new-age-1.2.0+neoforge-mc1.21.1.jar`
- `create_connected-1.3.3-mc1.21.1.jar`
- `create_generators-1.2.5-neoforge-1.21.1.jar`
- `create_more_additions-2.0.0-neoforge-1.21.1.jar`
- `create_power_loader-2.0.5-mc1.21.1.jar`
- `create_things_and_misc-4.1.1-neoforge-1.21.1.jar`
- `create_ultimate_factory-2.2.4-neoforge-1.21.1.jar`
- `createaddition-1.7.2.jar`
- `createdeco-2.1.3.jar`
- `createdieselgenerators-1.21.1-1.3.15.jar`
- `CreateDragonsPlus-1.11.9.jar`
- `copycats-3.0.11+mc.1.21.1-neoforge.jar`
- `railways-0.3.0-beta.2+neoforge-mc1.21.1.jar`
- `sliceanddice-4.3.4-neoforge.jar`
- `garnished-2.1.9.2+1.21.1-neoforged.jar`
- `garnished_additions-0.8.8+1.21.1-neoforged.jar`

**Farmer's Delight family and other food / decor:**

- `FarmersDelight-1.21.1-1.3.4.jar`
- `FarmersStructures-1.0.2-1.21.1_neoforge.jar`
- `farmersrespite-1.21.1-3.0.1.jar`
- `BrewinAndChewin-neoforge-4.5.0+1.21.1.jar`
- `MyNethersDelight-1.21.1-1.10.4.1.jar`
- `minersdelight-1.21.1-1.4.5.jar`
- `moredelight-26.05.20a-1.21-neoforge.jar`
- `oceansdelight-neoforge-1.0.4-1.21.1.jar`
- `ends_delight-2.6.1+neoforge.1.21.1.jar`
- `culturaldelights-1.21.1-0.19.8.jar`
- `corn_delight-1.2.10-1.21.1.jar`
- `crabbersdelight-1.21.1-1.3.1.jar`
- `barbequesdelight-1.3.0.jar`
- `chefsdelight-1.0.6.jar`
- `delightfulcreators-1.2.1.jar`
- `delightlib-26.05.18-1.21-neoforge.jar`
- `expandeddelight-0.1.4.jar`
- `festive_delight-2.0.0-neoforge-1.21.1.jar`
- `handson_delight-neoforge-1.21.1-1.4.0.jar`
- `rusticdelight-neoforge-1.21-1.7.1.jar`
- `storagedelight-26.09.17-1.21-neoforge.jar`
- `ubesdelight-neoforge-1.21.1-0.4.15.jar`
- `starcatcher-3.3.10-NEOFORGE-1.21.1.jar`
- `starcatcher_delight-3.2-NEOFORGE-1.21.1.jar`
- `kaleidoscopecookery-1.6.0-neoforge+mc1.21.1.jar`
- `amcdelight-1.0.1-neoforge+1.21.1.jar`
- `appleskin-neoforge-mc1.21-3.0.9.jar`

**Other content / quality-of-life present in the development client:**

- `alexsmobs-2.3.0-neoforge+1.21.1.jar`
- `codxlib-1.6.1-neoforge+1.21.1.jar`
- `another_furniture-neoforge-4.0.3.jar`
- `handcrafted-neoforge-1.21.1-4.0.3.jar`
- `Design-n-Decor-1.21.1-2.2b.jar`
- `everycomp-1.21-2.11.58-neoforge.jar`
- `moonlight-1.21.1-3.8.3-neoforge.jar`
- `mysterious_mountain_lib-1.2.15-1.21.1.jar`
- `lodestone-1.21.1-1.8.2.jar`
- `Jade-1.21.1-NeoForge-15.10.6.jar`
- `JadeAddons-1.21.1-NeoForge-6.1.2.jar`
- `bocchud-0.4.1+mc1.21.1.jar`
- `mafglib-0.4.3+mc1.21.1.jar`
- `tweakerge-0.4.3+mc1.21.1.jar`
- `IMBlocker-5.6.2.1-neoforge.jar`
- `MouseTweaks-neoforge-mc1.21-2.26.1.jar`
- `selling_bin-1.6-NEOFORGE-1.21.1.jar`
- `diegesis-neoforge-1.21.1-1.0.0-beta.8.jar`
- `fancytabsections-6.2.1-NEOFORGE-1.21.1.jar`
- `libtooltips-3.0-NEOFORGE-1.21.1.jar`
- `Kyoyu-v1.2.0-mc1.21.1.jar`
- `forgematica-0.4.3+mc1.21.1.jar`
- `lunchtime-servux-channels-1.1.0.jar`
- `neoforge-carpet-1.21.1-1.0.8+v251027.jar`
- `rocknroller-0.4.0+mc1.21.1.jar`

**Performance / client render (present in the development client):**

- `sodium-neoforge-0.8.13+mc1.21.1.jar`
- `sodium-extra-neoforge-0.9.5+mc1.21.1.jar`
- `iris-neoforge-1.8.14-beta.1+mc1.21.1.jar`
- `iris-flywheel-compat-NeoForge-2.4.0.jar`
- `lithium-neoforge-0.15.4+mc1.21.1.jar`
- `modernfix-neoforge-5.27.27+mc1.21.1.jar`
- `ferritecore-7.0.3-neoforge.jar`
- `ImmediatelyFast-NeoForge-1.6.15+1.21.1.jar`
- `BadOptimizations-2.4.1-1.21.1.jar`
- `entityculling-neoforge-1.12.0-mc1.21.1.jar`
- `dynamic-fps-3.11.4+minecraft-1.21.0-neoforge.jar`
- `Clumps-neoforge-1.21.1-19.0.0.1.jar`
- `Ksyxis-1.4.6.jar`
- `noisium-neoforge-2.3.0+mc1.21-1.21.1.jar`
- `servercore-neoforge-1.5.19+1.21.1.jar`
- `structure_layout_optimizer-neoforge-1.0.12.jar`
- `asynclogger-2.2.3+1.21.1-neoforge.jar`

A slightly different, server-oriented list is also shipped as `src-server/assets/lunchtime_ai/data/pack-mods.txt` (Lunchtime Trim server v8/v9). That list names the lunchtime-patched `Kyoyu` and `servux-neoforge-0.4.2+mc1.21.1-lunchtime-patched` jars. The development **client** used the unpatched `Kyoyu-v1.2.0-mc1.21.1.jar` and did **not** include a Servux core jar, only `lunchtime-servux-channels-1.1.0.jar`. Prefer the client list above when reproducing in-game UI tests.

Never install an older `lunchtime-ai-*.jar` or `lunchtime-ai-client-*.jar` next to 2.5.7 (same mod id, they will conflict).

### 2.3 Singleplayer world, cheats off

1. Create a singleplayer world named **`TestWorld`**.
2. Turn **Allow Commands / Cheats** **off**. The development world's `level.dat` had `allowCommands=0`.
3. Do **not** pre-whitelist any player in `config/lunchtime-ai/whitelist.json`. The integrated-server host is supposed to be allowed to use the advisor and to change server settings even with cheats off and an empty whitelist. That is the behaviour under test.
4. Language: `zh_tw`. A typical GUI scale used in reviews is **2** (also re-test **3** when checking fonts / the settings page).
5. Launch resolution: **1280×720**.

`scripts/test-client/launch_client.py` uses `quickPlaySingleplayer=TestWorld` and the offline username `TestPlayer`.

### 2.4 Xvfb and software rendering

On a headless box (the development layout used `DISPLAY=:6`, 1280×720):

```bash
# pick a free display; :6 was the original testenv, reviewers used :21–:24
Xvfb :6 -screen 0 1280x720x24 -ac +extension GLX +render -noreset &
export DISPLAY=:6
export LIBGL_ALWAYS_SOFTWARE=1
export GALLIUM_DRIVER=llvmpipe
export MESA_GL_VERSION_OVERRIDE=4.6
export MESA_GLSL_VERSION_OVERRIDE=460

export JAVA_HOME=/path/to/jdk-21
export LUNCHTIME_TESTENV=/path/to/testenv
export LUNCHTIME_JAVA="$JAVA_HOME/bin/java"
python3 scripts/test-client/launch_client.py
# or: scripts/test-client/launch_client.sh
```

The development launcher also set `-Xms1G -Xmx3G`, `-Djava.awt.headless=false`, and `-Dorg.lwjgl.glfw.checkThread0=false`.

Give the client several minutes to reach the world (the EMI pack is heavy). Click the game window once to grab focus, then press **F7** to open the advisor.

Screenshot / input helpers (need `xdotool` and Pillow's `ImageGrab` on that `DISPLAY`):

```bash
python3 scripts/test-client/mc_ui.py f7 /tmp/f7.png
python3 scripts/test-client/mc_ui.py grab /tmp/mc.png
python3 scripts/test-client/mc_ui.py type '糍粑盤怎麼做'
```

### 2.5 Suggested in-game checks

Play as a real player would: **singleplayer, cheats off, leave and rejoin the world, no pre-whitelisting, no fake recipe data**.

- F7 opens; the host can ask a question and can open Settings.
- Asking how to craft something (for example 糍粑盤) should open the recipe panel on the right. Drag the chat / recipe split and confirm wide recipes (cooking pot, Create mixing, cutting board) are not clipped.
- Paste: Ctrl+V text, and an image if the host OS clipboard can supply one. Linux was used for development paste tests; Windows CF_DIB/PNG/HDROP code is covered by `WindowsDibTest` but was not run on a real Windows machine in this tree.
- Custom fonts should stay crisp when changing font family, UI size, font size, and GUI scale 2 / 3. The settings page must remain usable at 更大 / 更大 (no overlapping rows that cannot be clicked or scrolled).
- A collapsed thinking / reasoning block must not leak large bold text outside the row.
- Leading-dash prompts such as `-6 ...` must reach the CLI (stdin / `--prompt-file` / `--`); they must not be parsed as a flag.

## 3. What this repo deliberately excludes

- Built jars (`lunchtime-ai-*.jar` and every pack jar above)
- The development `testenv/`, `testenv-*/`, worlds (`TestWorld`, dedicated `world/`), logs, screenshots, hs_err dumps
- JDKs and `java-runtime-delta`
- Translation-dump / i18n workspaces
- Live `config/lunchtime-ai/` files, whitelist entries, API keys, tokens, credentials

If you add local config for a CLI backend, keep it out of git. The mock CLIs under `scripts/mock-*` never talk to a network API.
