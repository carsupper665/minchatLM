#!/usr/bin/env python3
"""Grab the Minecraft window (or the 1280x720 framebuffer) from the current DISPLAY."""
import os, sys, subprocess, time
from pathlib import Path
os.environ.setdefault("DISPLAY", ":6")
from PIL import ImageGrab

def geom():
    try:
        out = subprocess.check_output(["xdotool", "search", "--name", "Minecraft"], text=True).strip().split()
    except (subprocess.CalledProcessError, FileNotFoundError):
        out = []
    if out:
        wid = out[-1]
        g = subprocess.check_output(["xdotool", "getwindowgeometry", "--shell", wid], text=True)
        d = dict(line.split("=", 1) for line in g.splitlines() if "=" in line)
        return int(d["X"]), int(d["Y"]), int(d["WIDTH"]), int(d["HEIGHT"]), wid
    return 0, 0, 1280, 720, None

def grab(path):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    x, y, w, h, wid = geom()
    if wid:
        subprocess.call(["xdotool", "windowactivate", "--sync", wid], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(0.15)
    img = ImageGrab.grab(bbox=(x, y, x + w, y + h))
    img.save(path)
    print(f"saved {path} {img.size} origin={x},{y} wid={wid}")

if __name__ == "__main__":
    grab(sys.argv[1] if len(sys.argv) > 1 else "/tmp/mc.png")
