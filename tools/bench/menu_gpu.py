"""Measure the four preview quads of MenuPreviewsTest with a built Wayfarers pack.

Build the three models with menu_thumbnail enabled and pass the resulting
ModelCore.zip. Uses GlBench's GPU timer, excluding the rest of the client.
"""

import argparse
import io
import json
import tempfile
from pathlib import Path

import numpy as np
from PIL import Image

import gl

MODELS = ("post_fox", "brass_skiff", "tide_coffer")
REGIONS = ((72, 0, 90), (0, 11, 36), (36, 11, 36), (0, 47, 36))
WARMUP, SAMPLES = 10, 100


def atlas(pack, work, kind, side):
    sheet = Image.new("RGBA", (side, side))
    uv = {}
    x = 0
    for name in MODELS:
        sprite = Image.open(io.BytesIO(pack.bytes(f"assets/modelcore/textures/{kind}/{name}.png")))
        if sprite.height > side or x + sprite.width > side:
            raise ValueError(f"{name} does not fit the {kind} atlas")
        sheet.paste(sprite, (x, 0))
        uv[name] = x / side, 0, (x + sprite.width) / side, sprite.height / side
        x += sprite.width
    sheet.save(work / f"{kind}.png")
    return uv


def measure(pack, work, scale):
    sprites = {"item": atlas(pack, work, "item", 1024), "menu": atlas(pack, work, "menu", 256)}
    textures = {kind: work / f"{kind}.png" for kind in sprites}
    textures["white"] = work / "white.png"
    Image.new("RGBA", (16, 16), (255,) * 4).save(textures["white"])
    programs = {"text": pack.program("text", ("IS_GUI",))}
    jobs = []
    for strategy, active in (("ALL_DYNAMIC", 4), ("THUMBNAILS", 0), ("SELECTED_DYNAMIC", 1)):
        batches = {"item": [], "menu": []}
        for i, (name, (x, y, size)) in enumerate(zip((MODELS[0], *MODELS), REGIONS)):
            if i < active:
                # Front camera, pitch 10, then the two rows of grid tags.
                tag = (66, 36, 0) if i == 0 else (3, 4 if i == 3 else 0, 0)
                batches["item"] += gl.quad(x, -1, 8, 8, sprites["item"][name], [n/255 for n in tag] + [1])
            else:
                batches["menu"] += gl.quad(x, y, size, size, sprites["menu"][name])
        draws = [gl.draw("text", points, {"Sampler0": kind, "Sampler2": "white"}, gl.gui_blocks(162, 90, .37))
                 for kind, points in batches.items() if points]
        jobs.append(dict(name=strategy, width=162*scale, height=90*scale, draws=draws, repeat=WARMUP+SAMPLES))
    gpu, images, _ = gl.run(programs, textures, jobs, work / "gl")
    for i, (x, y, size) in enumerate(REGIONS):
        region = np.s_[y*scale:(y+size)*scale, x*scale:(x+size)*scale]
        if any(not image[region][..., 3].any() for image in images.values()):
            raise AssertionError(f"Empty preview {i}")
        expected = images["ALL_DYNAMIC" if i == 0 else "THUMBNAILS"]
        np.testing.assert_array_equal(images["SELECTED_DYNAMIC"][region], expected[region])
    rows = {}
    for strategy, times in gpu["ns"].items():
        samples = times[WARMUP:] / 1e3
        rows[strategy] = dict(median_us=float(np.median(samples)), p95_us=float(np.percentile(samples, 95)))
    return dict(renderer=gpu["renderer"], version=gpu["version"], scale=scale, samples=SAMPLES, rows=rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pack", type=Path)
    parser.add_argument("--scale", type=int, choices=range(1, 5), default=3)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="modelcore-menu-", ignore_cleanup_errors=True) as folder:
        print(json.dumps(measure(gl.Pack(args.pack), Path(folder), args.scale), indent=2))
