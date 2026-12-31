"""Join managed-client results with the matching FieldProbe log, keeping each raw window separate.

Each argument is a run directory with results.json and its matching server.log.
The reference image must be an empty view at the same camera, time and resolution.
A pixel delta is a coverage estimate, never a count of visible entities.
"""
from pathlib import Path
from statistics import median
import argparse
import csv
import json
import re

import numpy as np
from PIL import Image


def read_server(path):
    start = re.compile(r"FIELD_START (\S+) parts=(\d+) start=(\d+)")
    sample = re.compile(r"FIELD_TIME (\S+) tick=(\d+) n=(\d+) gc_ms=(\d+) mspt=([\d./]+)")
    timer = re.compile(r"ModelCore ticker n=(\d+) p50/95/99/max ns=([\d/]+) allocated-B=([\d/]+)")
    costs = re.compile(r"FieldProbe (\S+) (\S+) world \[(.*?)\]")
    active = None
    result = []
    for line in path.read_text("utf8", errors="replace").splitlines():
        if "FIELD_FAILURE" in line:
            raise ValueError(f"{path} {line}")
        if m := start.search(line):
            active = dict(label=m[1], parts=int(m[2]), start=int(m[3]))
        elif m := sample.search(line):
            if not active or m[1] != active["label"]:
                raise ValueError(f"Missing matching FIELD_START {line}")
            active.update(ended_at=active["start"] + int(m[2]), ticks=int(m[3]), gc_ms=int(m[4]),
                          mspt=list(map(float, m[5].split("/"))))
            result.append(active)
        elif active and (m := timer.search(line)) and "ticks" in active:
            if int(m[1]) != active["ticks"]:
                raise ValueError(f"Incomplete ticker {line}")
            active.update(ticker_ns=list(map(int, m[2].split("/"))), allocated=list(map(int, m[3].split("/"))))
        elif active and (m := costs.search(line)):
            active["cost"] = list(map(int, m[3].split(",")))
    return result


def load_run(path, background):
    data = json.loads((path / "results.json").read_bytes())
    if not (data["finished"] and data["pack_loaded"]):
        raise ValueError(f"Missing steps or pack at {path}")
    steps = data["steps"]
    server = iter(read_server(path / "server.log"))
    for i, step in enumerate(steps):
        if "measure" not in step["step"]:
            continue
        if not step["ok"]:
            # Keep every complete pre-failure window, with strict=False and the
            # failed sample named explicitly. The failed run cannot turn green.
            print("INCOMPLETE",path,step)
            return
        name = step["result"]["name"]
        result = step["result"]
        network = steps[i + 1]["result"]
        row = dict(run=path.name, name=name, case=name.rsplit("-r", 1)[0], strict=data["passed"],
                   environment=data["environment"], start_tick=result.get("first_tick"),
                   end_tick=result.get("last_tick"), net=network,
                   bytes_sec=round(network["received"] * 1e9 / network["elapsed_ns"], 1))
        for metric in ("frame_ms", "render_cpu_ms", "gpu_ms"):
            row[metric] = result.get(metric)
        if not name.startswith("gui-"):
            timing = next(server)
            expected = "-".join(timing["label"].split("/"))
            option = re.fullmatch(re.escape(expected) + r"-(?:budget-(?:off|observe|apply)|lod-[0-2])", row["case"])
            if row["case"] != expected and not option and not (row["case"] == "empty" and timing["parts"] == 0):
                raise ValueError(f"Window mismatch {name} vs {expected}")
            if "ticker_ns" not in timing:
                raise ValueError(f"Missing server stats for {name}")
            before = steps[i - 7]["result"]
            after = steps[i + 2]["result"]
            cleared = steps[i + 6]["result"]
            row.update(server=timing, creation=steps[i - 6]["result"], before=before["displays"],
                       after=after["displays"], cleared=cleared["displays"],
                       tick_delta=result["last_tick"] - timing["ended_at"])
            expected_parts = 50 if row["case"].endswith("-budget-apply") else timing["parts"]
            row["counts_match"] = before["displays"] == after["displays"] == expected_parts
            if not row["counts_match"] or row["cleared"]:
                print("CHECK DELIVERY", name, row["before"], row["after"], row["cleared"])
            if background is not None:
                shot = np.array(Image.open(path / (name + ".png")).convert("RGB"))
                if shot.shape != background.shape:
                    raise ValueError(f"Reference size mismatch for {name}")
                row["changed_pixels"] = int(np.any(shot != background, axis=-1).sum())
                row["coverage_pct"] = round(row["changed_pixels"] * 100 / (shot.shape[0] * shot.shape[1]), 3)
        yield row
    if not data["ok"] or next(server, None) is not None:
        raise ValueError(f"Unpaired FIELD_TIME at {path}")


def table(rows):
    def get(group, function):
        values = [v for item in group if (v := function(item)) is not None]
        return round(median(values), 4) if values else ""
    for case in dict.fromkeys(r["case"] for r in rows):
        samples = [r for r in rows if r["case"] == case]
        entry = dict(case=case, rounds=len(samples), strict=all(r["strict"] for r in samples))
        for metric in ("frame_ms", "render_cpu_ms", "gpu_ms"):
            for q in ("p50", "p95", "p99"):
                entry[metric + "_" + q] = get(samples, lambda r: (r[metric] or {}).get(q))
        entry["rx_bytes_sec"] = get(samples, lambda r: r["bytes_sec"])
        for k in ("logical", "after_bundling", "decoded_frames", "decoded_bytes", "received", "sent", "peak_received_50ms"):
            entry[k] = get(samples, lambda r: r["net"][k])
        if "server" in samples[0]:
            entry["parts"] = get(samples, lambda r: r["server"]["parts"])
            entry["tracked"] = get(samples, lambda r: r["after"])
            entry["max_residual"] = max(r["cleared"] for r in samples)
            entry["counts_match"] = all(r["counts_match"] for r in samples)
            entry["min_tick_delta"] = min(r["tick_delta"] for r in samples)
            entry["coverage_pct"] = get(samples, lambda r: r.get("coverage_pct"))
            entry["creation_window_bytes"] = get(samples, lambda r: r["creation"]["received"])
            entry["creation_peak"] = get(samples, lambda r: r["creation"]["peak_received_50ms"])
            entry["gc_ms"] = get(samples, lambda r: r["server"]["gc_ms"])
            for key in ("mspt", "ticker_ns", "allocated"):
                for i, q in enumerate(("p50", "p95", "p99", "peak")):
                    entry[key + "_" + q] = get(samples, lambda r: r["server"][key][i])
            for i, key in enumerate(("instances", "viewers", "entities", "bones", "updates", "dirty", "hits", "packets", "estimated_bytes")):
                entry[key] = get(samples, lambda r: r["server"].get("cost", [None] * 9)[i])
        yield entry


def report(paths, output, reference=None):
    background = np.array(Image.open(reference).convert("RGB")) if reference else None
    rows = [r for path in paths for r in load_run(path, background)]
    output.parent.mkdir(parents=True, exist_ok=True)
    output.with_suffix(".json").write_text(json.dumps(rows, indent=2), "utf8")
    entries = list(table(rows))
    if baseline := next((e for e in entries if e["case"] == "empty"), None):
        for entry in entries:
            for metric in ("frame_ms_p50", "render_cpu_ms_p50", "gpu_ms_p50", "mspt_p50", "ticker_ns_p50", "rx_bytes_sec"):
                if isinstance(entry.get(metric), (int, float)) and isinstance(baseline.get(metric), (int, float)):
                    entry["delta_" + metric] = round(entry[metric] - baseline[metric], 4)
    with output.with_suffix(".csv").open("w", encoding="utf8", newline="") as f:
        writer = csv.DictWriter(f, list(dict.fromkeys(k for row in entries for k in row)))
        writer.writeheader()
        writer.writerows(entries)
    for e in entries:
        print(*(e.get(k) for k in ("case", "rounds", "frame_ms_p50", "gpu_ms_p50", "tracked", "coverage_pct",
                                   "mspt_p95", "ticker_ns_p50", "rx_bytes_sec", "max_residual")))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("paths", nargs="+", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--reference", type=Path)
    options = parser.parse_args()
    report(options.paths, options.output, options.reference)
