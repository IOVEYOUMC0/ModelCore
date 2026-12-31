"""Regenerate the original Workshop model. The built example needs no Python."""
import json
from pathlib import Path
from PIL import Image, ImageDraw

base = Path(__file__).resolve().parent / "src/main/resources/modelcore/models"
base.mkdir(exist_ok=True, parents=True)
# Shared material tiles. Cropped samples keep thin metal parts quiet.
texture = Image.new("RGBA", (64, 8))
draw = ImageDraw.Draw(texture)


def tile(index, colors, rows):
    palette = colors.split()
    for y, row in enumerate(rows):
        for x, tone in enumerate(row):
            draw.point((index * 8 + x, y), "#" + palette[int(tone)])


tile(0, "1d2a36 293b4a 354d5c 526872", (
    "22333222",
    "22222222",
    "11111111",
    "11111111",
    "11111111",
    "11111111",
    "11111111",
    "00000000",
))
# Recess behind the wheel. The shaft sleeve samples its centre.
tile(1, "172f3c 203f48 2c5156 396968", (
    "22222222",
    "21111112",
    "21000012",
    "21000012",
    "21000012",
    "21000012",
    "21111112",
    "12222221",
))
tile(2, "203f48 2b5759 387571 4d9185 78af92", (
    "33344333",
    "22222222",
    "22222222",
    "22222222",
    "22222222",
    "22222222",
    "11111111",
    "11111111",
))
# Broad ochre spokes, quieter teeth and a single red index tooth.
tile(3, "8d5035 b3713c d7934a ecb15d", (
    "33333333",
    "22222222",
    "21111112",
    "22111122",
    "22111122",
    "21111112",
    "11111111",
    "00000000",
))
tile(4, "7c402f b46a3c e6a34d ffd784", (
    "33333333",
    "33333333",
    "22222222",
    "22222222",
    "22222222",
    "22222222",
    "11111111",
    "00000000",
))
# The moving lens hides inside the tower during the dark clip.
tile(5, "174743 27805c 56cf79 b1f88c ecffd1", (
    "00111100",
    "01333310",
    "13444321",
    "13444321",
    "13333321",
    "12333321",
    "01222210",
    "00111100",
))
# Socket above, keyed nut below. The lower crop is reserved for the spindle.
tile(6, "121f2b 213440 3e5865 6d8788 a1b2a4", (
    "21000012",
    "10000001",
    "10000001",
    "21000012",
    "01233210",
    "02311320",
    "02311320",
    "01222210",
))
tile(7, "a52e3a e13f40 ff6851 ffc18b", (
    "22222222",
    "21111112",
    "21111112",
    "21111112",
    "21111112",
    "21111112",
    "11111111",
    "00000000",
))
texture.save(base / "crusher.png")
bones = []
def bone(name, pivot):
    bones.append(dict(name=name, pivot=pivot, cubes=[]))
    return bones[-1]

def cube(parent, origin, size, tile, angle=0):
    part = dict(origin=origin, size=size, uv={side: dict(uv=[tile * 8, 0], uv_size=[8, 8])
                for side in ("north", "south", "east", "west", "up", "down")})
    if angle:
        part.update(pivot=parent["pivot"], rotation=[0, 0, angle])
    parent["cubes"].append(part)

def sample(part, x, y, w, h, sides=None):
    for side in (sides or part["uv"]):
        part["uv"][side] = dict(uv=[x, y], uv_size=[w, h])


case = bone("case", [0, 0, 0])
cube(case, [-8.25, 0, -4.4], [17, 1.44, 9.95], 0)
cube(case, [-6.95, 1.44, 0], [10.3, 12.32, 4.72], 1)
cube(case, [-7.22, 13.76, -1.28], [11.47, .92, 6.48], 2)
cube(case, [3.93, 2.68, -3], [4.14, 11.76, 6.78], 2)
sample(case["cubes"][-1], 17, 2, 5, 6)
for y in (5.4, 6.55, 7.7):
    cube(case, [4.82, y, -3.28], [2.36, .52, .28], 0)
    sample(case["cubes"][-1], 0, 6, 4, 2)
cube(case, [4.22, 10.72, -3.38], [3.56, 3.56, .38], 6)
sample(case["cubes"][-1], 48, 0, 8, 4)
cube(case, [-7.62, 1.44, -3.45], [2.8, .85, 3.45], 0)
cube(case, [3.58, 1.44, -3.66], [4.84, 1.24, 7.91], 0)
# The throat is inset under a wide, open lip. Only the inside is dark.
cube(case, [3.6, 14.44, -3.68], [4.8, .77, 7.8], 0)
cube(case, [-6.86, 14.68, -1.68], [9.72, 1.46, 7.74], 0)
sample(case["cubes"][-1], 0, 7, 8, 1, ["up"])
for z in (-2.42, 5.88):
    cube(case, [-7.63, 16.14, z], [11.26, 2.76, .92], 2)
    sample(case["cubes"][-1], 10, 2, 4, 4, ["south" if z < 0 else "north"])
for x in (-7.63, 2.71):
    cube(case, [x, 16.14, -1.5], [.92, 2.76, 7.38], 2)
    sample(case["cubes"][-1], 10, 2, 4, 4, ["west" if x < 0 else "east"])
gear = bone("gear", [-2, 8, -2])
gear["locators"] = {"tooth": [-2, 13.4, -4]}
for i in range(4):
    cube(gear, [-5.89, 6.47, -3 + i * .04], [7.78, 3.06, 2.96 - i * .08], 3, 45 * i)
    sample(gear["cubes"][-1], 24, 2, 8, 4, ["north", "south"])
for i in range(10):
    cube(gear, [-2.74, 11.48, -3.19], [1.48, 1.92, 2.94], 7 if i == 0 else 3, 36 * i)
    if i:
        sample(gear["cubes"][-1], 26, 0, 3, 3, ["north", "south"])
        sample(gear["cubes"][-1], 24, 6, 3, 2, ["east", "west", "down"])
cube(gear, [-2.98, 7.02, -3.82], [1.96, 1.96, 4.06], 0)
cube(gear, [-2.28, 9.04, -3.57], [.56, 2.52, .74], 4)
sample(gear["cubes"][-1], 56, 1, 2, 6, ["north"])
# Keep the red index, the housing and the brass hub distinct at small scale.
cube(gear, [-3.52, 6.48, -3.47], [3.04, 3.04, .65], 1)
sample(gear["cubes"][-1], 9, 1, 6, 6)
cube(gear, [-2.65, 7.35, -4.16], [1.3, 1.3, .34], 6)
sample(gear["cubes"][-1], 49, 4, 6, 4, ["north"])
lamp = bone("lamp", [6, 12.5, -3.5])
lamp["locators"] = {"indicator": [6, 12.5, -4]}
cube(lamp, [4.63, 11.13, -3.94], [2.74, 2.74, .6], 5)
geo = {"format_version": "1.12.0", "minecraft:geometry": [
    {"description": dict(identifier="geometry.workshop", texture_width=64, texture_height=8), "bones": bones}]}
motions = {"animations": {name: {"loop": True, "animation_length": 2,
    "bones": {"gear": {"rotation": {str(i / 2): [0, 0, i * 90] for i in range(5)}},
              "lamp": {"position": [0, 0, distance]}}} for name, distance in (("working", 0), ("dark", 1.4))}}
ui = dict(backend="ray", native_variant="motion", menu_thumbnail=True, menu_thumbnail_yaw=198, menu_clock=True, component_selection=True,
          menu_viewports=[dict(id="left", x=0, width=79, height=88, color="#ffce49", tint=True),
                          dict(id="right", x=83, width=79, height=88, color="#52d8fa", dim=True),
                          dict(id="meter", x=83, width=79, height=88, locator=True, color="#52d8fa", dim=True),
                          dict(id="machine", x=8, width=146, height=88, color="#ffce49", auto_fit=True),
                          *[dict(id="cell"+str(i), x=(i%2)*82, y=(i//2)*45, width=80, height=44, padding=2)
                            for i in range(4)]],
          component_groups=[["gear"], ["case"], ["lamp"]], runtime_bones=["gear", "lamp"],
          runtime_locators=["tooth", "indicator"])
for name, data in (("geo", geo), ("animation", motions), ("ui", ui)):
    (base / ("crusher." + name + ".json")).write_text(json.dumps(data, separators=(",", ":")) + "\n", encoding="utf8")
