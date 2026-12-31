"""Compare Ray output and fragment texelFetch counts on the test_render corpus.

Pass the original pack/shaders folder as the baseline. Both versions are
composed with the same vanilla jar, atlas, vertices and camera. Counts cover
only the final surviving fragment per pixel, not time or hardware traffic.
"""

import argparse
import json
import sys
import tempfile
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tests"))
import test_render as render  # noqa: E402
from test_render import Bench, gl  # noqa: E402

PROGRAMS = {"text": ("IS_GUI",), "item": ("ALPHA_CUTOUT 0.1",), "rendertype_outline": ()}


def programs(work, baseline):
    result = {}
    for version, folder in (("old", baseline), ("new", ROOT / "pack/shaders")):
        for path, source in render.make_pack.shader_sources(gl.JAR, folder):
            target = work / version / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(source, "utf8")
        pack = gl.Pack(work / version)
        for program, defines in PROGRAMS.items():
            for count in (False, True):
                key = version + ("_reads" if count else "") + program
                result[key] = pack.program(program, defines, count)
    return result


def scenes():
    for kind in (render.GuiTest, render.WorldTest):
        Bench.jobs, Bench.subjects = [], {}
        for plan in sorted(n for n in dir(kind) if n.startswith("plan_")):
            getattr(kind, plan)()
        yield kind.__name__
    for mode in ("directional", "ambient", "emissive"):
        Bench.jobs, Bench.subjects = [], {}
        for name in (*render.ZOO, "coated"):
            subject = Bench.subject(name, False, lighting=mode)
            for seconds in (.37, 1.77):
                key = f"{name}_{seconds}"
                Bench.gui(key + "_gui", subject, seconds, (5, 0, 0))
                view = render.WorldTest.VIEWS["front"]
                Bench.level(key + "_world", [(subject, (0, 0, 0), {})], *view, seconds)
                if mode == "directional":
                    items = [(subject, (0, 0, 0), {"tag_color": (1, .5, 0, 1)})]
                    Bench.level(key + "_outline", items, *view, seconds, program="rendertype_outline")
        yield mode


def compare(work, baseline):
    sources = programs(work, baseline)
    textures = {key: work / f"{key}.png" for key in ("white", "skin")}
    Image.new("RGBA", (16, 16), (255,) * 4).save(textures["white"])
    Image.new("RGBA", (64, 64), (255, 0, 0, 255)).save(textures["skin"])
    jobs, views = [], []
    for group in scenes():
        textures[group] = work / f"{group}.png"
        Bench.place().save(textures[group])
        for name, program, size, vertices, blocks, options in Bench.jobs:
            key = group + "/" + name
            views.append((key, program))
            options = {"blend": False, **options}
            samplers = {"Sampler0": options.pop("texture", group), "Sampler1": "white", "Sampler2": "white"}
            points = vertices()
            for version in ("old", "new", "old_reads", "new_reads"):
                draw = gl.draw(version + program, points, samplers, blocks, **options)
                jobs.append(dict(name=key + version, width=size[0], height=size[1], draws=[draw],
                                 want_depth=options.get("depth", False) and not version.endswith("_reads")))
    gpu, images, depths = gl.run(sources, textures, jobs, work / "gl")

    def reads(image):
        # gl.Pack.program(count=True) writes the low and high bytes to RG.
        if np.any(image[..., 1] == 255):
            raise ValueError("Read counter may have saturated")
        return int(image[..., 0].sum()) + 256 * int(image[..., 1].sum())

    results = []
    for key, program in views:
        old, new = key + "old", key + "new"
        before, after = images[old], images[new]
        a, b = images[old + "_reads"], images[new + "_reads"]
        if not np.array_equal(a[..., 3], b[..., 3]):
            raise AssertionError(f"Instrumented coverage changed in {key}")
        results.append(dict(view=key, program=program, pixels=before.shape[0] * before.shape[1],
                            visible=int(np.count_nonzero(before[..., 3])),
                            color_diff=int(np.any(before != after, axis=2).sum()),
                            depth_diff=int((depths[old] != depths[new]).sum()) if old in depths else 0,
                            old_reads=reads(a), new_reads=reads(b)))
    summary = {}
    for program in (*PROGRAMS, "total"):
        rows = [v for v in results if program == "total" or v["program"] == program]
        fields = ("pixels", "visible", "color_diff", "depth_diff", "old_reads", "new_reads")
        summary[program] = dict(views=len(rows), **{k: sum(v[k] for v in rows) for k in fields})
    return dict(renderer=gpu["renderer"], version=gpu["version"], summary=summary, views=results)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("--report", type=Path, help="New JSON file with per-view results")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="modelcore-ray-", ignore_cleanup_errors=True) as folder:
        report = compare(Path(folder), args.baseline)
    print(report["renderer"], report["version"])
    print(json.dumps(report["summary"], indent=2))
    if args.report:
        with args.report.open("x", encoding="utf8") as output:
            json.dump(report, output, indent=2)
    if any(row["color_diff"] or row["depth_diff"] or not row["visible"] for row in report["views"]):
        raise SystemExit("Changed or empty views")
