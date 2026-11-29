#!/usr/bin/env python3
"""Launch the NeoForge 1.21.1 test client into the TestWorld singleplayer save."""
import os
from pathlib import Path
from minecraft_launcher_lib.command import get_minecraft_command
from minecraft_launcher_lib.utils import generate_test_options

TESTENV = Path(os.environ.get("MINE_CHAT_LM_TESTENV", "testenv"))
MC = Path(os.environ.get("MINE_CHAT_LM_CLIENT", TESTENV / "client"))
java_home = os.environ.get("JAVA_HOME", "")
JAVA = os.environ.get("MINE_CHAT_LM_JAVA", str(Path(java_home) / "bin/java") if java_home else "java")
version_file = MC / "installed_version.txt"
VERSION = version_file.read_text().strip() if version_file.is_file() else "neoforge-21.1.266"
WORLD = os.environ.get("MINE_CHAT_LM_WORLD", "TestWorld")
WIDTH = os.environ.get("MINE_CHAT_LM_WIDTH", "1280")
HEIGHT = os.environ.get("MINE_CHAT_LM_HEIGHT", "720")

errdir = MC / "hs_err"
errdir.mkdir(exist_ok=True)
opts = generate_test_options()
opts.update({
    "username": os.environ.get("MINE_CHAT_LM_PLAYER", "TestPlayer"),
    "executablePath": JAVA,
    "defaultExecutablePath": JAVA,
    "gameDirectory": str(MC),
    "jvmArguments": [
        os.environ.get("MINE_CHAT_LM_XMS", "-Xms1G"),
        os.environ.get("MINE_CHAT_LM_XMX", "-Xmx3G"),
        "-Djava.awt.headless=false",
        "-Dorg.lwjgl.glfw.checkThread0=false",
        f"-XX:ErrorFile={errdir}/hs_err_pid%p.log",
        "-XX:+UnlockDiagnosticVMOptions",
        "-XX:ReplayDataFile=" + str(errdir) + "/replay_pid%p.log",
    ],
    "launcherName": "mine-chat-lm-test",
    "launcherVersion": "2.5.5",
    "customResolution": True,
    "resolutionWidth": WIDTH,
    "resolutionHeight": HEIGHT,
    "quickPlaySingleplayer": WORLD,
})
cmd = get_minecraft_command(VERSION, str(MC), opts)
print("CMD head", cmd[:8], flush=True)
os.execv(cmd[0], cmd)
