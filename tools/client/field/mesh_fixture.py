"""Generate original, redistributable geometry for the 26.3 Mesh/visibility acceptance test.

One rigid pair uses the same geometry, texture and transformation stream on all backends.
The crossed bars are also compiled as one Ray tile to test front/back depth in a menu.
Run into a fresh project. No fixture or subgroup shader is added to the default pack.
"""
import argparse
import json
from pathlib import Path

from PIL import Image, ImageDraw


def cube(at, size, tile):
    uv = {face: dict(uv=[tile * 16, 0], uv_size=[16, 16])
          for face in ("north", "south", "east", "west", "up", "down")}
    return dict(origin=at, size=size, uv=uv)


def generate(project, targets, moving=False):
    dest = project / "blueprints" / "cross"
    dest.mkdir(parents=True, exist_ok=False)
    # Two rods run across one another at different depths. At the centre front
    # and rear views must exchange the cyan and orange surfaces.
    base = dict(name="base", pivot=[0, 0, 0], cubes=[
        cube([-12, 0, -6], [24, 2, 12], 2),
        cube([-2.5, 2, -4], [5, 20, 2], 0),
        cube([-11, 4, -3], [6, 16, 1], 1),
        cube([5, 4, -3], [6, 16, 1], 1)])
    arm = dict(name="arm", pivot=[0, 12, 0], cubes=[
        cube([-12, 10, 2], [24, 4, 2], 3), cube([-2, 10, 4], [4, 4, 1], 2)])
    for renderer in targets:
        prefix = "probe_" + renderer
        for piece, bones in (("both", [base, arm]), ("base", [base]), ("arm", [arm]), ("dark", [arm])):
            if moving and piece != "both":
                continue
            stem = prefix + "_" + piece
            image = Image.new("RGBA", (64, 16), 0)
            paint = ImageDraw.Draw(image)
            for i, color in enumerate(("#24cee7", "#77bbab", "#495665",
                                       "#c43589" if piece == "dark" else "#ff932a")):
                x = 16 * i
                paint.rectangle((x, 0, x + 15, 15), color)
                paint.rectangle((x, 0, x + 2, 3), "#fff2c3")
                paint.rectangle((x + 12, 14, x + 15, 15), "#243247")
            paint.rectangle((19, 3, 28, 12), (0, 0, 0, 0))
            image.save(dest / (stem + ".png"))
            geo = {"format_version": "1.12.0", "minecraft:geometry": [
                dict(description=dict(identifier="geometry." + stem, texture_width=64, texture_height=16),
                     bones=bones)]}
            cfg = dict(backend=renderer, animation="spin" if moving else "static")
            if renderer == "ray" and piece == "both":
                cfg.update(menu_thumbnail=True, component_selection=True, component_groups=[["base"], ["arm"]])
            docs = {"geo": geo, "ui": cfg}
            if moving:
                docs["animation"] = dict(animations=dict(spin=dict(animation_length=2, loop=True,
                    bones=dict(arm=dict(rotation={"0": [0, 0, 0], "1": [0, 70, 0], "2": [0, 0, 0]})))))
            for key, data in docs.items():
                (dest / f"{stem}.{key}.json").write_text(json.dumps(data, separators=(",", ":")) + "\n", "utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("project", type=Path)
    parser.add_argument("--renderer", choices=["mesh", "native", "ray"])
    parser.add_argument("--moving", action="store_true", help="Negative control on static-only backends")
    args = parser.parse_args()
    generate(args.project, [args.renderer] if args.renderer else ["mesh", "native", "ray"], args.moving)
