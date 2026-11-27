#!/usr/bin/env python3
"""Small xdotool helpers for driving the test client (click / type / F7 / screenshot)."""
import os, subprocess, time, sys
from pathlib import Path
os.environ.setdefault("DISPLAY", ":6")

def wid():
    return subprocess.check_output(["xdotool", "search", "--name", "Minecraft"], text=True).strip().split()[-1]

def geom(w=None):
    w = w or wid()
    g = subprocess.check_output(["xdotool", "getwindowgeometry", "--shell", w], text=True)
    d = dict(line.split("=", 1) for line in g.splitlines() if "=" in line)
    return int(d["X"]), int(d["Y"]), int(d["WIDTH"]), int(d["HEIGHT"]), w

def focus():
    w = wid()
    subprocess.call(["xdotool", "windowactivate", "--sync", w], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(0.15)
    return w

def click_fb(fx, fy, btn=1):
    w = focus()
    x, y, _, _, _ = geom(w)
    sx, sy = x + int(fx), y + int(fy)
    subprocess.call(["xdotool", "mousemove", "--sync", str(sx), str(sy)])
    time.sleep(0.05)
    subprocess.call(["xdotool", "click", str(btn)])
    time.sleep(0.25)
    print(f"click fb={fx},{fy} screen={sx},{sy}")

def key(*keys):
    focus()
    subprocess.call(["xdotool", "key", "--clearmodifiers", *keys])
    time.sleep(0.25)

def type_text(s):
    focus()
    subprocess.call(["xdotool", "type", "--clearmodifiers", "--delay", "40", "--", s])
    time.sleep(0.15)

def grab(path):
    here = Path(__file__).resolve().parent / "grab_mc.py"
    subprocess.call([sys.executable, str(here), path])

def click_then_f7():
    w = focus()
    x, y, _, _, _ = geom(w)
    subprocess.call(["xdotool", "mousemove", "--sync", str(x + 200), str(y + 200)])
    subprocess.call(["xdotool", "click", "1"])
    time.sleep(0.4)
    subprocess.call(["xdotool", "keydown", "--clearmodifiers", "F7"])
    time.sleep(0.05)
    subprocess.call(["xdotool", "keyup", "F7"])
    time.sleep(0.9)

if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "f7":
        click_then_f7()
        grab(sys.argv[2] if len(sys.argv) > 2 else "/tmp/mc.png")
    elif cmd == "click":
        click_fb(float(sys.argv[2]), float(sys.argv[3]))
        if len(sys.argv) > 4:
            time.sleep(float(sys.argv[4]))
        if len(sys.argv) > 5:
            grab(sys.argv[5])
    elif cmd == "key":
        key(*sys.argv[2:])
    elif cmd == "type":
        type_text(sys.argv[2])
    elif cmd == "grab":
        grab(sys.argv[2])
    elif cmd == "esc":
        key("Escape")
        time.sleep(0.4)
        grab(sys.argv[2] if len(sys.argv) > 2 else "/tmp/mc.png")
    else:
        sys.exit(f"unknown command: {cmd}")
