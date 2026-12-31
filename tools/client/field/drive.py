"""Two vanilla clients on the shared flat QA world. Requires TrailRover and material variants."""
import argparse
from pathlib import Path

from pair import Side


def script(label):
    side = Side(label)
    side.ready()
    a = side.a
    if a:
        side.command("time set noon")
        side.command("weather clear")
        side.add("tp", [0, -60, 5, 0, 0])
    else:
        side.command("gamemode spectator")
        side.wait(8)
        side.add("tp", [5, -59, 13, 129, 14])
        side.add("hide_hud")
    side.barrier("track")
    if a:
        side.command("rover spawn")
    side.add("wait_displays", 16)
    side.add("network")

    def capture(name, action="", keys=None, delay=10, location=None):
        if not a and location:
            side.add("tp", location)
        side.barrier(name+"-start")
        if a:
            if action:
                side.command("rover "+action)
            if keys is not None:
                side.add("keys", keys)
        side.wait(delay)
        side.add("subjects")
        side.record(name)
        side.barrier(name+"-end")

    capture("spawn")
    capture("no-beam", "beam")
    capture("glass-lit", "lights")
    capture("beam", "beam")
    capture("paint", "paint")
    capture("opening", "door", delay=5)
    capture("open")
    capture("driver", "ride", location=[4, -59.6, 10, 105, 10])
    for fov in (55, 70, 90):
        if a:
            side.add("angle", [0, 12])
            side.add("fov", fov)
        capture("seat-"+str(fov))
    if a:
        side.add("fov", 70)
        side.add("angle", [0, 0])
    capture("closed", "door", delay=20)
    capture("large", "wheels", delay=20, location=[6, -60.15, 9, 90, 1])
    capture("normal", "wheels", delay=20)
    capture("left", keys="a", location=[3, -59.7, 14, 149, 10])
    capture("right", keys="d", delay=15)
    capture("straight", keys="", delay=9)
    capture("moving", keys="w", delay=18, location=[8, -58, 17, 113, 16])
    capture("cross", delay=28)
    capture("brake", keys="j", delay=7)
    capture("park", keys="")
    capture("turn", keys="wa", delay=13, location=[8, -58, 26, 116, 18])
    capture("steer", delay=9)
    capture("halt", "stop", keys="")
    capture("unlit", "lights")
    capture("exit", "exit")
    if a:
        side.command("minecraft:teleport @s 35 -60 12 105 0")
    capture("teleported", delay=20)
    if a:
        side.command("rover remove")
    side.add("wait_displays", 0)
    side.barrier("empty")
    if a:
        side.add("tp", [0, -60, 5, 0, 0])
    else:
        side.add("tp", [150, -60, 12, 0, 0])
    side.barrier("far")
    if a:
        side.command("rover spawn")
        side.add("wait_displays", 16)
        side.command("rover ride")
    side.wait(16)
    side.add("subjects")
    side.record("far")
    side.barrier("approach")
    if not a:
        side.add("tp", [5, -59, 11, 112, 11])
    side.add("wait_displays", 16)
    capture("late")
    side.add("items")
    side.barrier("disconnect")
    if not a:
        side.add("wait_displays", 0)
        side.wait(10)
        side.add("subjects")
        side.record("removed")
        side.add("hide_hud", False)
        side.command("gamemode creative")
        side.wait(8)
    side.add("network", False)
    return side


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    args = parser.parse_args()
    for label in ("A", "B"):
        script(label).save(args.root)
