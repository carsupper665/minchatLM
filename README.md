# lunchtime-ai (minchatLM)

In-game advisor mod for the **Lunchtime Trim Create & Delight** pack.

- Game: Minecraft **1.21.1**
- Loader: **NeoForge 21.1.266**
- Mod id: `lunchtime_ai`
- Version in this tree: **v1.0.0-beta2.6r38** (single jar for the dedicated server and the player client)
- License: MIT (see `src-server/META-INF/neoforge.mods.toml`)

This repository is the Java source that builds `lunchtime-ai-v1.0.0-beta2.6r38.jar`. The working tree on the development machine lived at `lunchtime-trim/jars/lunchtime-ai-2.4/` (the directory name is historical). This snapshot matches the 2.5.7 knowledge-base/token cap, grok image argv (`--prompt-file` + `--image`/`--add-dir`, never inline JSON), chat layout/thinking-leak, and “清空我自己當前 session” work, and the prerelease jar compiled at **2026-11-28 05:15 Asia/Taipei (UTC+8)**.

## Layout

```
src-server/   server + shared game logic, META-INF, knowledge-base / FAQ assets
src-shared/   network packets used by both sides
src-client/   F7 UI, fonts, lang files, EMI/JEI/REI recipe panel
tests/        standalone main() tests (not JUnit)
scripts/      mock grok / claude / codex CLIs, compile + in-game test helpers
compile.sh    portable build (produces lunchtime-ai-v1.0.0-beta2.6r38.jar)
docs/TESTING.md
README-zh_tw.md   player-facing guide (written for 2.5.0; most of it still applies)
```

## Build

You need **JDK 21** and a NeoForge 1.21.1 library tree (the development testenv layout). Then:

```bash
export JAVA_HOME=/path/to/jdk-21
export LUNCHTIME_TESTENV=/path/to/testenv
./compile.sh
```

The jar is written to `lunchtime-ai-v1.0.0-beta2.6r38.jar` in the repo root (gitignored). Unit tests:

```bash
./scripts/run-tests.sh
```

Full library list, EMI pack jars, Xvfb, and the singleplayer / cheats-off client setup are in **[docs/TESTING.md](docs/TESTING.md)**.

Do not commit jars, a testenv, worlds, logs, a JDK, translation dumps, or credentials. This repo is public.
