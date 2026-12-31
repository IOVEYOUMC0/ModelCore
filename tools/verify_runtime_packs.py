"""Rebuild the public examples in isolation. All source copies and caches are temporary."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
CLI = ROOT / "cli/build/libs/ModelCore-CLI.jar"
COMPOSER = ROOT / "composer/build/libs/ModelCore-Composer.jar"
WAYFARERS = ("brass_skiff", "post_fox", "tide_coffer", "trail_rover")
PUBLIC = ("pack/gallery.json", *(f"blueprints/wayfarers/{tag}.{ext}"
                                 for tag in WAYFARERS for ext in ("bbmodel", "ui.json")))
V3 = ("pack/gallery.json", "pack/courier.json", "examples/manta.bbmodel", "examples/lantern.bbmodel")
FASHION = ("fashion/aurora/manifest.json", "fashion/aurora/aurora.bbmodel",
           "fashion/sunwing/manifest.json", "fashion/sunwing/sunwing.bbmodel")
ACTOR = ("pack/gallery.json", "pack/actor.animation.json", "pack/actor.geo.json", "pack/actor.png")


def copy_inputs(source, target, names):
    """Copy only checked-in sample inputs. Never enumerate an operator's blueprint folders."""
    for name in names:
        path = source / name
        if path.resolve(strict=True) != path:
            raise ValueError(f"Redirected public sample: {name}")
        (target / name).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, target / name)


def cli(*args):
    result = subprocess.run(["java", "-jar", CLI, *args], check=True, stdout=subprocess.PIPE, encoding="utf8")
    return json.loads(result.stdout.strip().splitlines()[-1])


def verify(output, work):
    sample = work / "sample"
    historical = work / "v3"
    copy_inputs(ROOT, sample, PUBLIC)
    copy_inputs(ROOT / "tests/fixtures/v3", historical, V3)
    for project in (sample, historical):
        copy_inputs(ROOT, project, FASHION)
    actor = work / "actor"
    native = work / "native"
    for project in (actor, native):
        copy_inputs(ROOT / "examples/actor", project, ACTOR)
    gallery = native / "pack/gallery.json"
    rows = json.loads(gallery.read_text(encoding="utf8"))
    rows[0].pop("native_variant")
    rows[0].update(backend="native", native_motion=True)
    gallery.write_text(json.dumps(rows, ensure_ascii=False, indent=2) + "\n", encoding="utf8")
    results = {}
    for name, project, target, profile in (
        ("actor", actor, "26.3", "mixed"), ("legacy", native, "1.21.11", "native-only"),
        ("samples", sample, "26.3", "mixed"), ("v3", historical, "26.3", "mixed"),
    ):
        folder = output / name
        args = ["--project", project, "--target", target, "--profile", profile, "--jobs", "2",
                "--cache", work / (name + "-cache")]
        cold = cli("build", *args, "--output", folder)
        warm_folder = work / (name + "-warm")
        warm = cli("build", *args, "--output", warm_folder)
        for candidate in (folder, warm_folder):
            cli("check", "--output", candidate, "--target", target)
        receipt = (folder / "build.json").read_bytes()
        if (warm_folder / "build.json").read_bytes() != receipt or cold["cacheHits"] or warm["cacheHits"] < 1:
            raise ValueError(f"Cache round trip failed for {name}")
        results[name] = dict(cold=cold, warm=warm, receipt=json.loads(receipt))
        print(name, cold, warm, flush=True)
    subprocess.run(["java", "-jar", COMPOSER, "standalone", "--module", output / "samples/ModelCore-module.zip",
                    "--output", output / "standalone.zip"], check=True)
    for name, project, report, expected in (
        ("samples", sample, "equivalence.json", WAYFARERS),
        ("v3", historical, "equivalence-v3.json", ("courier", "manta", "lantern")),
    ):
        subprocess.run([sys.executable, "-B", "-X", "utf8", ROOT / "tools/java_equivalence.py", "--project",
                        project, "--java-dist", output / name, "--output", output / report], check=True)
        checked = json.loads((output / report).read_text(encoding="utf8"))
        if tuple(checked["models"]) != expected or set(checked["outfits"]) != {"aurora", "sunwing"}:
            raise ValueError(f"Incomplete sample coverage for {name}")
    results["standalone"] = hashlib.sha256((output / "standalone.zip").read_bytes()).hexdigest()
    (output / "cache.json").write_text(json.dumps(results, indent=2) + "\n", encoding="utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path, help="New directory for verified deployment bundles")
    output = parser.parse_args().output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="modelcore-runtime-packs-") as path:
        verify(output, Path(path))
