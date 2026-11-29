#!/usr/bin/env python3
"""Install NeoForge 21.1.266 for Minecraft 1.21.1 into a testenv client directory."""
import os, time
from pathlib import Path
from minecraft_launcher_lib.mod_loader import get_mod_loader

MC = Path(os.environ.get("MINE_CHAT_LM_CLIENT", os.environ.get("MINE_CHAT_LM_TESTENV", "testenv") + "/client"))
JAVA = os.environ.get("JAVA_HOME", "")
JAVA_BIN = os.environ.get("MINE_CHAT_LM_JAVA", str(Path(JAVA) / "bin/java") if JAVA else "java")
MC.mkdir(parents=True, exist_ok=True)

state = {"max": 0}
def cb_max(n):
    state["max"] = n
    print(f"[max] {n}", flush=True)
def cb_set(d):
    print(f"[progress] {d}/{state['max']}", flush=True)
def cb_status(s):
    print(f"[status] {s}", flush=True)

ml = get_mod_loader("neoforge")
print("installing NeoForge 21.1.266 for 1.21.1 into", MC, flush=True)
t0 = time.time()
ver = ml.install(
    "1.21.1",
    str(MC),
    loader_version="21.1.266",
    callback={"setProgress": cb_set, "setStatus": cb_status, "setMax": cb_max},
    java=JAVA_BIN,
)
print("install returned:", ver, "elapsed", round(time.time()-t0, 1), "s", flush=True)
inst = ml.get_installed_version("1.21.1", "21.1.266")
print("installed_version:", inst, flush=True)
(MC / "installed_version.txt").write_text(str(ver or inst) + "\n")
print("DONE", flush=True)
