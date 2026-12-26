"""Opt-in benchmarks for local BetterModel and GeckoLib examples. No assets are distributed."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import zipfile

import psutil


def sources(better, gecko):
    for path in sorted(better.glob("*/src/main/resources/*.bbmodel")):
        yield "blockbench", path.stem, [path]
    assets = gecko / "Fabric/src/main/resources/assets/geckolib"
    for geo in sorted((assets / "geo").rglob("*.geo.json")):
        name = geo.relative_to(assets / "geo").as_posix().removesuffix(".geo.json")
        texture = assets / "textures" / (name + ".png")
        anim = assets / "animations" / (name + ".animation.json")
        if texture.exists() and anim.exists():
            yield "gecko", geo.name.split(".")[0], [geo, texture, anim]


def run(folder, jar, kind, name, paths):
    folder.mkdir()
    models = folder / "models"
    models.mkdir()
    hashes = {}
    for path in paths:
        shutil.copyfile(path, models / path.name)
        hashes[path.name] = hashlib.sha256(path.read_bytes()).hexdigest()
    java = Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java")
    args = [java, "-Xms64m", "-Xmx512m", "-jar", jar, "build", "--project", folder,
            "--jobs", "1", "--timeout", "60", "--output", folder / "out"]
    start = time.perf_counter()
    with (folder / "build.log").open("wb") as log:
        proc = subprocess.Popen(args, stdout=log, stderr=subprocess.STDOUT)
        memory = psutil.Process(proc.pid)
        peak = 0
        try:
            while proc.poll() is None:
                if time.perf_counter()-start > 90:
                    raise TimeoutError(f"CLI did not stop after the build timeout for {name}")
                try:
                    info = memory.memory_info()
                    peak = max(peak, getattr(info, "peak_wset", info.rss))
                except psutil.NoSuchProcess:
                    break
                time.sleep(.005)
        finally:
            if proc.poll() is None:
                proc.kill()
            proc.wait(timeout=10)
    result = dict(kind=kind, id=name, hashes=hashes, ok=proc.returncode == 0,
                  wallMs=round((time.perf_counter()-start)*1000), peakRSSMiB=round(peak/2**20, 2))
    lines = (folder / "build.log").read_text("utf8", errors="replace").strip().splitlines()
    if proc.returncode:
        result.update(error=lines[-1].replace(str(folder), "<project>")[:256])
    else:
        row = json.loads((folder / "out/models-report.json").read_text("utf8"))[0]
        with zipfile.ZipFile(folder / "out/ModelCore.zip") as pack:
            png = pack.getinfo("assets/modelcore/textures/item/" + name + ".png").file_size
        result.update(pngBytes=png, compileMs=json.loads(lines[-1])["elapsedMs"], bones=row["bones"],
                      cubes=row["input_cubes"], triangles=row["input_triangles"], pose=row["pose"],
                      warnings=row["warnings"])
    return result


def compare(rows, expected):
    """Fail on fixture drift or lost coverage. Improved support is allowed."""
    def index(items):
        return {(item["kind"], item["id"]): item for item in items}
    found, baseline = index(rows), index(expected)
    if len(found) != len(rows) or found.keys() != baseline.keys():
        raise ValueError(f"Corpus entries changed: {found.keys() ^ baseline.keys()}")
    for key, row in found.items():
        old = baseline[key]
        if row["hashes"] != old["hashes"]:
            raise ValueError(f"Different source assets for {key}")
        if old["ok"] and not row["ok"]:
            raise ValueError(f"Regression for {key}: {row['error']}")
        if row["ok"]:
            pose = row["pose"]
            if not 0 <= pose["max_error"] <= pose["tolerance"] <= .05:
                raise ValueError(f"Pose error for {key}: {pose}")
            if old["ok"] and any(row[field] != old[field] for field in ("bones", "cubes", "triangles")):
                raise ValueError(f"Geometry changed for {key}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("better", "gecko", "output"):
        parser.add_argument("--"+name, type=Path, required=True)
    parser.add_argument("--jar", type=Path, default=Path("cli/build/libs/ModelCore-CLI.jar"))
    parser.add_argument("--expect", type=Path, help="Verify fixture hashes, coverage, counts and pose tolerance")
    args = parser.parse_args()
    results = []
    with tempfile.TemporaryDirectory(prefix="modelcore-corpus-") as work:
        for kind, name, paths in sources(args.better, args.gecko):
            row = run(Path(work) / name, args.jar.resolve(), kind, name, paths)
            results.append(row)
            print(name, row.get("error", row.get("pose")), flush=True)
    if {r["kind"] for r in results} != {"blockbench", "gecko"}:
        parser.error("Both local sample sets are required")
    args.output.write_text(json.dumps(results, indent=2, ensure_ascii=False)+"\n", "utf8")
    if args.expect:
        compare(results, json.loads(args.expect.read_text("utf8")))


if __name__ == "__main__":
    main()
