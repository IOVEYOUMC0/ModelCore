"""Recompute ModelCore's local Purpur stress report from the archived probe traces."""
import argparse
import csv
import io
import json
import math
from pathlib import Path
import re
import statistics
import zipfile


def distribution(values):
    data = sorted(values)
    if not data:
        return {}
    return {key: round(value, 4) for key, value in (
        ("mean", statistics.mean(data)), ("p95", data[math.ceil(.95 * len(data)) - 1]),
        ("p99", data[math.ceil(.99 * len(data)) - 1]), ("maximum", data[-1]))}


def report(archive, name):
    def rows(trace):
        with archive.open(name + "/" + trace + ".csv") as stream:
            return list(csv.DictReader(io.TextIOWrapper(stream, encoding="utf8")))

    frames = rows("frames")
    ticks = rows("ticks")
    stages = []
    for tick in ticks:
        if not stages or tick["stage"] != stages[-1][0]["stage"] or tick["age"] == "0":
            stages.append([])
        stages[-1].append(tick)

    def measure(window):
        start = int(window[0]["time"])
        end = int(window[-1]["time"]) + 50
        samples = [f for f in frames if start <= int(f["time"]) < end]

        def frame(key):
            return distribution(int(row[key]) * 1e-6 for row in samples)

        return dict(entities=int(window[-1]["entities"]), players=int(window[-1]["players"]),
                    timeMs=end-start, ticks=len(window),
                    mspt=distribution(float(row["ms"]) for row in window),
                    packets=sum(int(row["packets"]) for row in window),
                    metadata=sum(int(row["metadata"]) for row in window),
                    bytes=sum(int(row["bytes"]) for row in window),
                    frames=len(samples), wallMs=frame("wall_ns"), cpuMs=frame("thread_cpu_ns"),
                    gpuMs=frame("gpu_ns"))

    stable, transitions = {}, {}
    for stage in stages:
        label = stage[0]["stage"]
        if label in {"waiting", "disable"}:
            continue
        if label in transitions:
            label += "-" + stage[0]["time"]
        transitions[label] = measure(stage)
        window = [t for t in stage if 30 <= int(t["age"]) < 130]
        if len(window) == 100 and len({t["players"] for t in window}) == 1:
            stable[label] = measure(window)
    gc = archive.read(name + "/gc8.log").decode("utf8")
    pauses = [float(x) for x in re.findall(r"Pause .*? ([0-9.]+)ms", gc)]
    return dict(scenarios=stable, fullStages=transitions,
                gc=dict(pauses=len(pauses), sumMs=round(sum(pauses), 3), **distribution(pauses)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("traces", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    with zipfile.ZipFile(args.traces) as archive:
        runs = sorted(name.split("/")[0] for name in archive.namelist() if name.endswith("/ticks.csv"))
        if not runs:
            parser.error("No tick traces found")
        data = {name: report(archive, name) for name in runs}
    args.output.write_text(json.dumps(data, indent=2) + "\n", encoding="utf8", newline="\n")


if __name__ == "__main__":
    main()
