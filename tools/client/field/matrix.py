"""Generate managed-client scripts. Use ascending tiers and inspect the previous tier before increasing load."""
import argparse
import json
from pathlib import Path

FOX, ROVER = "post_fox", "trail_rover"
CAMERA = [0, -56.8, 0, 180, 12]


def start():
    return [{"wait_ticks": 25}, {"command": "gamemode spectator"}, {"hide_hud": True},
            {"time": "noon"}, {"command": "weather clear"}, {"camera": CAMERA}, {"wait_ticks": 30},
            {"state": True}, {"network": True}]


def field(steps, model, backend, count, motion="both", layout="grid", ticks=200, name=None):
    name = name or f"{model}-{backend}-{count}-{motion}-{layout}"
    steps.extend([{"network": True},
                  {"command": f"fieldprobe start {model} {backend} {count} {motion} {layout}"},
                  {"wait_ticks": 40}, {"state": True}, {"network": False},
                  {"screenshot": name + ".png"}, {"command": "fieldprobe status"},
                  {"wait_ticks": 12}, {"network": True}, {"command": f"fieldprobe sample {ticks}"},
                  {"measure": {"name": name, "ticks": ticks, "warmup": 12, "max_seconds": 30 + ticks / 10}},
                  {"network": False}, {"state": True}, {"command": "fieldprobe status"},
                  {"command": "fieldprobe clear"}, {"wait_ticks": 12}, {"state": True}, {"wait_displays": 0}])


def tier(count, ticks, rounds, models=(FOX, ROVER), modes=("native", "ray"), motion="both", layout="grid"):
    steps = start()
    order = [(m, b) for m in models for b in modes]
    for i in range(rounds):
        for model, backend in order[i % len(order):] + order[:i % len(order)]:
            if model == ROVER and count > 100:
                continue
            field(steps, model, backend, count, motion, layout, ticks,
                  f"{model}-{backend}-{count}-{motion}-{layout}-r{i}")
    return steps


def smoke():
    steps = start()
    for i in range(3):
        field(steps, FOX, "native", 0, "still", ticks=200, name=f"empty-r{i}")
        for backend in (("native", "ray") if i % 2 == 0 else ("ray", "native")):
            field(steps, FOX, backend, 1, ticks=200, name=f"{FOX}-{backend}-1-both-grid-r{i}")
    return steps


def variants(kind):
    """Representative rows. Keep the number of authored models constant within a comparison."""
    steps = start()
    if kind == "budget":
        cases = [(FOX, "ray", 100, "both", "grid", mode) for mode in ("off", "observe", "apply")]
    elif kind == "lod":
        cases = [("trail_range", "native", 1, "walk", "grid", str(level)) for level in (0, 1, 2)]
    else:
        cases = [(FOX, backend, 50, motion, layout, "") for backend in ("native", "ray")
                 for motion, layout in (("still", "far"), ("walk", "near"), ("move", "mixed"), ("both", "overlap"))]
    for i in range(3):
        for model, backend, count, motion, layout, setting in cases[i:] + cases[:i]:
            if kind == "budget":
                steps.append({"command": "fieldprobe budget " + setting})
            label = f"{model}-{backend}-{count}-{motion}-{layout}"
            if setting:
                label += f"-{kind}-{setting}"
            start_idx = len(steps)
            field(steps, model, backend, count, motion, layout, 200, f"{label}-r{i}")
            if kind == "lod":
                steps.insert(start_idx+2, {"command": "fieldprobe lod " + setting})
    if kind == "budget":
        steps.append({"command": "fieldprobe budget off"})
    return steps


def menu():
    steps = [{"wait_ticks": 25}, {"command": "gamemode creative"}, {"tp": [0,-60,0,0,0]},
             {"time":"noon"}, {"command": "weather clear"}, {"wait_ticks": 35}]
    cases = ["empty", "fit", "tint", "two", "outline", "full", "outside", "translucent", "cut", "flow", "split", "grid"]
    for i in range(3):
        for case in cases[i:] + cases[:i]:
            if case == "empty":
                steps.append({"command": "fieldprobe chest"})
            elif case in ("split", "grid"):
                steps.append({"command": "machine " + ("compare" if case == "split" else "grid")})
            elif case == "two":
                steps.append({"command": "inspectrover door fit two"})
            elif case == "full":
                steps.append({"command": "inspectrover all fit"})
            else:
                steps.append({"command": "inspectrover door " + ("fit" if case in ("fit","tint","outline") else case)})
            steps.extend([{"wait_screen":"ContainerScreen"}, {"wait_ticks": 6}])
            if case in ("fit", "outline", "full"):
                steps.extend([{"batch": [[0, 35 if case=="fit" else 44]]}, {"wait_ticks": 6}])
            name=f"gui-{case}-r{i}"
            steps.extend([{"state": True}, {"screenshot": name+".png"}, {"network":True},
                          {"measure":{"name":name,"frames":120,"warmup":25,"max_seconds":35}},
                          {"network": False},{"close_screen": True},{"wait_ticks": 5}])
    return steps


if __name__=="__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scenario",choices=("smoke","tier","menu","budget","lod","motion"))
    parser.add_argument("output",type=Path)
    parser.add_argument("--count",type=int,default=10)
    parser.add_argument("--ticks",type=int,choices=range(200,1201,200),default=200)
    parser.add_argument("--rounds",type=int,default=3)
    parser.add_argument("--models",nargs="+",default=[FOX,ROVER])
    parser.add_argument("--modes",nargs="+",default=["native","ray"])
    parser.add_argument("--motion",default="both")
    parser.add_argument("--layout",default="grid")
    args=parser.parse_args()
    if args.scenario=="smoke":
        steps=smoke()
    elif args.scenario=="menu":
        steps=menu()
    elif args.scenario in ("budget","lod","motion"):
        steps=variants(args.scenario)
    else:
        steps=tier(args.count,args.ticks,args.rounds,args.models,args.modes,args.motion,args.layout)
    args.output.parent.mkdir(parents=True,exist_ok=True)
    args.output.write_text(json.dumps(dict(steps=steps,options=dict(maxFps=260),stop_on_error=True),indent=1),"utf8")
