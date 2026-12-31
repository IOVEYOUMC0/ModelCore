"""Generate the redistributable soup lesson. All artwork and geometry are local primitives."""
from pathlib import Path
import json
import math
from PIL import Image, ImageDraw


def create(output):
    output.mkdir(parents=True, exist_ok=True)
    # Keep the gauge, thermometer and recipe markers in their own color ranges.
    palette = ("#213241", "#455c68", "#d4562a", "#be613a", "#834134", "#ffb141",
               "#e6a653", "#529451", "#266653", "#ff7933", "#d84d33", "#f5e8d4",
               "#9bd8e5", "#fbda75", "#dc3933", "#86da61")
    image = Image.new("RGBA", (128, 8))
    draw = ImageDraw.Draw(image)
    for i, value in enumerate(palette):
        x = i * 8
        draw.rectangle((x, 0, x + 7, 7), value)

    def tile(index, colors, rows):
        tones = colors.split()
        for y, row in enumerate(rows):
            for x, tone in enumerate(row):
                draw.point((index * 8 + x, y), "#" + tones[int(tone)])

    # Cool cast iron, dark stove enamel, and one shared wall colour.
    tile(0, "162735 233847 314653", (
        "22222222",
        "11111111",
        "11111111",
        "11111111",
        "11111111",
        "11111111",
        "11111111",
        "00000000",
    ))
    tile(1, "233747 354f5d 465f69 5c787d", (
        "22222222",
        "22222222",
        "22222222",
        "22222222",
        "22222222",
        "11111111",
        "11111111",
        "00000000",
    ))
    # Previously unused tile 2 is dedicated to heat, independent of the
    # broth, pressure needle, scale bands and vegetable ingredient.
    tile(2, "9b372c d44824 f97a27 ffa83d ffcb5a", (
        "11112222",
        "11112222",
        "11112222",
        "12212222",
        "12212332",
        "22223333",
        "22223333",
        "22223333",
    ))
    tile(3, "753734 904635 b05a39 c97742 dc8a48", (
        "33333333",
        "22222222",
        "22222222",
        "22222222",
        "22222222",
        "22222222",
        "12222221",
        "11111111",
    ))
    tile(4, "5b3232 793b32 914537", (
        "22222222",
        "22222222",
        "22222222",
        "22222222",
        "22222222",
        "11111111",
        "11111111",
        "11111111",
    ))
    # Broad patches of clear broth leave space for the falling ingredients.
    tile(5, "bd5826 e77e2c f6a541 ffcb60", (
        "11111111",
        "11222321",
        "12222221",
        "12222221",
        "12222221",
        "12332221",
        "11222211",
        "11111111",
    ))
    tile(6, "a55731 c4783c e29b4b f2b561", (
        "33333333",
        "22222222",
        "22222222",
        "22222222",
        "22222222",
        "22222222",
        "11111111",
        "11111111",
    ))
    tile(8, "183641 224b4e 2b655f 377873", (
        "33333333",
        "22222222",
        "21111112",
        "21111112",
        "21111112",
        "21111112",
        "22222222",
        "00000000",
    ))
    # Red stock is visible beneath the garnish of the finished serving.
    tile(10, "a23527 d04d2b ed702e f5a343", (
        "11222211",
        "12222221",
        "12332221",
        "12222221",
        "12222221",
        "12222321",
        "12222221",
        "11222211",
    ))
    draw.line((88, 7, 95, 7), "#dec6a6")
    draw.line((96, 7, 103, 7), "#67abc0")
    for index, edge, top in (
        (7, "#487041", "#78b557"),
        (9, "#c9512f", "#ff9840"),
        (13, "#cf8536", "#ffe487"),
        (14, "#a93230", "#ed4530"),
        (15, "#338555", "#b2ef78"),
    ):
        x = index * 8
        draw.rectangle((x, 6, x + 7, 7), edge)
        draw.line((x, 0, x + 7, 0), top)
    image.save(output / "soup_lesson.png")
    bones = []
    tracks = {}

    def bone(name, pivot=(0, 0, 0), parent=None):
        data = dict(name=name, pivot=pivot, cubes=[])
        if parent:
            data["parent"] = parent
        bones.append(data)
        return data

    def cube(b, pos, size, tile, angle=0, pivot=None):
        data = dict(origin=pos, size=size, uv={face: dict(uv=[tile * 8, 0], uv_size=[8, 8])
                                              for face in ("north", "south", "west", "east", "up", "down")})
        if angle:
            data.update(pivot=pivot if pivot is not None else b["pivot"], rotation=[0, 0, angle])
        b["cubes"].append(data)

    def keys(data):
        return {f"{t / 20:g}": v for t, v in data}

    def appear(name, start, end=201):
        timeline = [(0, [.01]*3), (start-1, [.01]*3), (start, [1]*3)]
        if end <= 200:
            timeline += [(end-1, [1]*3), (end, [.01]*3)]
        tracks.setdefault(name, {})["scale"] = keys(timeline)

    def sample(part, x, y, w, h):
        for face in part["uv"].values():
            face.update(uv=[x, y], uv_size=[w, h])

    stove = bone("stove")
    cube(stove, [-9.33, 1.14, -8.3], [18.66, .68, 16.6], 0)
    cube(stove, [-9, 1.82, -8], [18, 2.93, 16], 8)
    cube(stove, [-9.87, 4.75, -8.44], [19.74, .66, 16.88], 1)
    cube(stove, [-6.66, 5.41, -6.1], [13.32, 1.59, 12.2], 0)
    # Side fasteners must not read as two additional progress lamps.
    for x in (-7.56, 7.56):
        cube(stove, [x-.45, 2.85, -8.32], [.9, .9, .32], 1)
    for x in (-8.74, 6.42):
        cube(stove, [x, 0, -7.1], [2.32, 1.14, 14.2], 0)
    pot = bone("pot", [0, 7, 0])
    cube(pot, [-7.32, 7, -6.3], [14.64, 1, 12.6], 4)
    for x in (-8.16, 7):
        cube(pot, [x, 8, -6], [1.16, 6.5, 12], 3)
    for z in (-7, 6):
        cube(pot, [-7.46, 8, z], [14.92, 6.5, 1], 3)
        cube(pot, [-8.39, 14.5, z-.24], [16.78, .66, 1.48], 6)
    for side in (-1, 1):
        cube(pot, [side*7.87-.88, 14.5, -5.76], [1.76, .66, 11.52], 6)
        for z in (-2.64, 1.58):
            cube(pot, [side*9.53-1.61, 11.94, z+.03], [3.22, .93, 1], 0, -25*side,
                 [8.22*side, 12.405, z+.53])
        cube(pot, [side*11.26-.78, 12.88, -2.94], [1.56, 1.64, 5.88], 1)
    soup = bone("fluid", [0, 8, 0], "pot")
    cube(soup, [-6.95, 8, -5.95], [13.9, .97, 11.9], 5)
    # A pale blue moving slider and five fixed ticks share the same range.
    cube(pot, [-6.69, 7.94, -7.46], [2.06, 6.28, .46], 0)
    for fraction in (0, .25, .5, .75, 1):
        cube(pot, [-6.52, 8.25 + 5.25 * fraction, -7.64], [.56, .21, .18], 11)
    cube(soup, [-5.87, 8, -7.82], [1.07, .73, .36], 12)
    levels = [(0, 0), (60, 0), (75, .25), (90, .5), (105, 1), (165, 1), (190, .25)]
    tracks["fluid"] = {"position": keys([(t, [0, 5.25*l, 0]) for t, l in levels])}
    for i, (x, y, tile, z) in enumerate(((-4, 22, 9, -2), (0, 24, 15, 2), (4, 22, 11, -1))):
        ingredient = bone(f"vegetable_{i}", [x, y, z])
        w, h, d = ((2.41, 2.26, 2.36), (2.82, 1.94, 2.62), (2.76, 1.65, 2.44))[i]
        cube(ingredient, [x-w/2, y, z-d/2], [w, h, d], tile)
        if i < 2:
            cube(ingredient, [x-.58, y+h, z-.5], [1.16, .78, 1], 7)
        appear(ingredient["name"], 20, 120)
        start = 60 + i * 10
        tracks[ingredient["name"]]["position"] = keys([(start, [0, 0, 0]),
            (start+13, [0, 9+1.4*i-y, 0]), (105, [0, 13.6-y, 0])])
    arrow = bone("pointer", [0, 19, -2])
    cube(arrow, [-.45, 18, -2.45], [.9, 3.46, .9], 13)
    cube(arrow, [-1.49, 17.05, -2.45], [2.98, .95, .9], 13)
    cube(arrow, [-.55, 16.06, -2.45], [1.1, .99, .9], 13)
    appear("pointer", 20, 58)
    flame = bone("heat", [0, 6, -7])
    thermo = bone("thermometer", [5.6, 8, -7.55])
    for i, tile in enumerate((12, 15, 13, 5, 9, 14)):
        cube(pot, [5.06, 8+i, -7.49], [1.27, 1, .49], tile)
        sample(pot["cubes"][-1], tile*8+3, 3, 2, 2)
    cube(thermo, [4.73, 8, -7.94], [1.94, .48, .45], 11)
    tracks["thermometer"] = {"position": keys([(0,[0,0,0]), (96,[0,0,0]),
        (135,[0,5.5,0]), (160,[0,5.5,0]), (170,[0,0,0])])}
    for x in range(-6, 7, 2):
        cube(flame, [x-.66, 5.41, -7.36], [1.32, 1.47 if x % 4 else 1.91, 1.26], 2)
        sample(flame["cubes"][-1], 16 if x % 4 else 20, 0, 4, 8)
    tracks["heat"] = {"scale": keys([(0, [.05]*3), (96, [.05]*3),
        (135, [1]*3), (160, [1]*3), (170, [.05]*3)])}
    dial = bone("dial", [0, 10.6, -8])
    cube(dial, [-4.04, 7.65, -7.94], [8.08, 6.25, .94], 1)
    cube(dial, [-3.55, 8.06, -8.22], [7.1, 5.43, .28], 11)
    for angle in (-60, -30, 0, 30, 60):
        cube(dial, [-.19, 12.72, -8.45], [.38, .62, .23], 14 if angle == 60 else 0, angle)
    needle = bone("pressure", [0, 10.6, -8.5])
    cube(needle, [-.25, 10.28, -8.82], [.5, 2.4, .37], 14)
    cube(needle, [-.47, 10.13, -9.1], [.94, .94, .52], 0)
    tracks["pressure"] = {"rotation": keys([(0, [0, 0, -60]), (100, [0, 0, -60]),
        (160, [0, 0, 60]), (190, [0, 0, -60])])}
    for i in range(5):
        bar = bone(f"progress_{i}", [i*2.2-4.4, 3, -8])
        cube(bar, [i*2.2-5.3, 2.49, -8.63], [1.8, 1.58, .63], 15)
        sample(bar["cubes"][-1], 120, 0, 8, 7)
        appear(bar["name"], 108+11*i)
    bowl = bone("serving", [0, 14.3, 0])
    cube(bowl, [-2.74, 14.37, -2.38], [5.48, 1.55, 4.76], 11)
    cube(bowl, [-3.61, 16.72, -3.05], [7.22, .35, 6.1], 10)
    for x, z, tile in ((-2, -1, 9), (1, 1, 7), (1, -1, 6), (-2, 1, 15)):
        cube(bowl, [x-.64, 16.93, z-.59], [1.28, .56, 1.18], tile)
    appear("serving", 120)
    tracks["serving"]["position"] = keys([(120, [0, -1.5, 0]), (155, [0, .6, 0]),
                                           (160, [0, .6, 0]), (190, [0, 7, 0])])
    cube(bowl, [-4, 15.92, -3.39], [8, .8, 6.78], 11)
    steam = bone("steam", [0, 17, 0], "serving")
    for i in range(3):
        for j in range(3):
            cube(steam, [i*2-2.27+.33*(j % 2), 17.9+j+i%2*.38, .21], [.56, 1, .54], 12)
    tracks["steam"] = {"position": keys([(t, [0, round(.65*math.sin(t*math.pi/10), 3), 0]) for t in range(120, 201, 5)])}

    def single(name, channel, a, b):
        # Isolated parameter previews start without the recipe's transient actors.
        hidden = ["serving", "pointer", *[f"vegetable_{i}" for i in range(3)],
                  *[f"progress_{i}" for i in range(5)]]
        edits = {n: {"scale": [.01]*3} for n in hidden}
        edits["heat"] = {"scale": [.05]*3}
        edits[name] = {channel: {"0": a, "1": b}}
        if name == "heat":
            edits["thermometer"] = {"position": {"0": [0, 0, 0], "1": [0, 5.5, 0]}}
        return dict(animation_length=1, loop=False, bones=edits)

    # The first clip supplies the Native bind pose. Its basis must have unit scale.
    animations = dict(rest=dict(animation_length=1, loop=False, bones={"stove": {"position": [0,0,0]}}),
        lesson=dict(animation_length=10, loop=False, bones=tracks),
        fill=single("fluid", "position", [0,0,0], [0,5.25,0]),
        pressure=single("pressure", "rotation", [0,0,-60], [0,0,60]),
        heat=single("heat", "scale", [.05]*3, [1]*3))
    model = {"format_version": "1.12.0", "minecraft:geometry": [dict(description=dict(
        identifier="geometry.soup_lesson", texture_width=128, texture_height=8), bones=bones)]}
    ui = dict(backend="ray", native_variant="motion", menu_thumbnail=True, menu_clock=True,
              menu_orbit=dict(**{"from": .8}, to=1, degrees=360), component_selection=True,
              component_groups=[["stove", "pot"], ["fluid"], ["pressure"], ["heat", "thermometer"], ["serving"],
                                ["vegetable_0", "vegetable_1", "vegetable_2"], ["pointer"], ["dial"],
                                [f"progress_{i}" for i in range(5)]],
              menu_viewports=[dict(id="pot", padding=5), dict(id="pointer", locator=True, padding=5)],
              runtime_bones=["pressure", "fluid", "serving", "heat"])
    for name, data in (("geo", model), ("animation", dict(animations=animations)), ("ui", ui)):
        (output / ("soup_lesson." + name + ".json")).write_text(json.dumps(data, separators=(",", ":")) + "\n", "utf8")


if __name__ == "__main__":
    create(Path(__file__).parent / "blueprints" / "kitchen")
