# Mine Chat LM

In-game AI advisor mod for Minecraft servers and single-player worlds.

- Game: Minecraft **1.21.1**
- Loader: **NeoForge 21.1.266**
- Mod id: `mine_chat_lm`
- Version in this tree: **v1.0.0-beta2.6r57** (single jar for the dedicated server and the player client)
- License: MIT (see `src-server/META-INF/neoforge.mods.toml`)

Set the optional `packName` in `config/mine-chat-lm/config.json` to include the modpack name in the AI prompt. Put server-specific FAQ articles in `config/mine-chat-lm/faq/` as UTF-8 Markdown files.

## Layout

```
src-server/   server + shared game logic, META-INF, knowledge-base assets
src-shared/   shared config directory resolver and network packets
src-client/   F7 UI, fonts, lang files, EMI/JEI/REI recipe panel
tests/        standalone main() tests (not JUnit)
scripts/      mock grok / claude / codex CLIs, compile + in-game test helpers
compile.sh    portable build (produces mine-chat-lm-1.0.0-beta2.6r57.jar)
docs/TESTING.md
README-zh_tw.md   player-facing guide (written for 2.5.0; most of it still applies)
```

## Build

You need **JDK 21** and a NeoForge 1.21.1 library tree (the development testenv layout). Then:

```bash
export JAVA_HOME=/path/to/jdk-21
export MINE_CHAT_LM_TESTENV=/path/to/testenv
./compile.sh
```

EMI, JEI, and REI are optional at compile time. If a viewer API jar is absent, the built jar omits that integration.

The jar is written to `mine-chat-lm-1.0.0-beta2.6r57.jar` in the repo root (gitignored). Unit tests:

```bash
./scripts/run-tests.sh
```

Full library list, EMI pack jars, Xvfb, and the singleplayer / cheats-off client setup are in **[docs/TESTING.md](docs/TESTING.md)**.

Do not commit jars, a testenv, worlds, logs, a JDK, translation dumps, or credentials. This repo is public.
