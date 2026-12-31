"""Generate the original mechanical teaching fixture from API-emitted block faces. Python 3 and Pillow."""
from pathlib import Path
from PIL import Image, ImageDraw
import json
import math
import sys

floor = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
out = Path(__file__).parent / "blueprints" / "press"
out.mkdir(parents=True, exist_ok=True)
model = floor["minecraft:geometry"][0]
bones = model["bones"]
for cube in bones[0]["cubes"]:
    cube["origin"][0] -= 2
    cube["origin"][2] -= 2
tracks = {"platform": {"position": {"0": [0,-5,0], "1": [0,0,0]}}}
colors = ["#b7458d", "#797e80", "#243546", "#d8843e", "#efbb55", "#328179",
          "#974e36", "#607786", "#f6eee0", "#c75137", "#96dfcb", "#ec984b",
          "#ff5188", "#b9ef43", "#325b61", "#b4a17b"]
atlas = Image.new("RGBA", (128, 8))
draw = ImageDraw.Draw(atlas)
for i, color in enumerate(colors):
    draw.rectangle([i * 8, 0, i * 8 + 7, 7], color)


def tile(index, colors, rows):
    palette = colors.split()
    for y, row in enumerate(rows):
        for x, tone in enumerate(row):
            draw.point((index * 8 + x, y), "#" + palette[int(tone)])


# Foundation.java and /presslesson check both use a 7 x 7 stone-brick
# foundation. Keep mortar close in value to the stones at 90 px.
tile(1, "5d6468 70777a 797f81 828787", (
    "22212222",
    "22212233",
    "12212222",
    "00000000",
    "33222221",
    "22222221",
    "22221121",
    "00000000",
))
# The fixed frame is darker than the moving ram.
tile(2, "182c3c 253b4a 324957 465f69", (
    "22222222",
    "22222222",
    "21111112",
    "21111112",
    "21111112",
    "21111112",
    "11111111",
    "00000000",
))
# The leading two rows supply tooth faces. Rows 2-5 give the paired
# wheels a continuous rim without a separate bright spot on every tooth.
for index, palette in (
    (3, "875034 a76639 c78043 e39e50"),
    (5, "194a53 245e62 307970 429583"),
):
    tile(index, palette, (
        "33333333",
        "22222222",
        "21111112",
        "22111122",
        "22111122",
        "21111112",
        "11111111",
        "00000000",
    ))
tile(6, "6f3932 984431 bc5831 d4763e", (
    "33333333",
    "22222222",
    "22222222",
    "22222222",
    "22222222",
    "11111111",
    "11111111",
    "00000000",
))
tile(7, "263d47 3b5360 4f6975 61818a", (
    "33333333",
    "22222222",
    "22222222",
    "22222222",
    "22222222",
    "22222222",
    "11111111",
    "11111111",
))
# Two square bushings. Keep the single angular cue on the coloured tooth.
for index, palette in (
    (14, "18323d 26444c 326463 478679"),
    (15, "64392e 8f4c32 b96c36 e5a355"),
):
    tile(index, palette, (
        "12222221",
        "22222222",
        "22111122",
        "22100122",
        "22100122",
        "22111122",
        "22222222",
        "12222221",
    ))
# Raw billet and flat finished plate, seen on different timeline steps.
for index, palette in (
    (9, "8d3d32 b95135 dc6e3a f79752"),
    (10, "337d76 4ea491 74ceaa a5ebbd"),
):
    tile(index, palette, (
        "22333322",
        "23333332",
        "22222222",
        "22222222",
        "22222222",
        "22222222",
        "11111111",
        "00000000",
    ))


def key(t):
    return format(t,".4f").rstrip("0").rstrip(".") or "0"

def bone(name,pivot,t=0,parent=None):
    b = {"name":name,"pivot":pivot,"cubes":[]}
    if parent:
        b["parent"] = parent
    bones.append(b)
    if t:
        tracks[name] = {"scale":{"0":[.06]*3,key(t-.05):[.06]*3,key(t):[1]*3}}
    return b

def cube(b,pos,size,tile,angle=0):
    c = {"origin":pos,"size":size,"uv":{face:{"uv":[tile*8,0],"uv_size":[8,8]}
        for face in ("north","south","east","west","up","down")}}
    if angle:
        c.update(pivot=b["pivot"],rotation=[0,0,angle])
    b["cubes"].append(c)

def profile(part, x, y, w, h):
    for face in ("north", "south"):
        part["uv"][face] = dict(uv=[x, y], uv_size=[w, h])


for name, x, r, tooth, t, rpm, tile in (("input", -6, 3, 8, 1, 32, 3), ("output", 4, 6, 16, 3, -16, 5)):
    post = bone(name+"_frame", [x, 4, 4], 1)
    cube(post, [x-1.05, 6, 3.45], [2.1, 6.23, 2.15], 2)
    cube(post, [x-2.96, 4, 2.05], [5.92, .94, 4.95], 7)
    cube(post, [x-1.87, 4.94, 2.8], [3.74, 1.06, 3.45], 2)
    cube(post, [x-1.79, 12.23, 2.59], [3.58, 3.54, 3.95], 14)
    cube(post, [x-1.19, 12.81, 6.54], [2.38, 2.38, 1.1], 7)
    if name == "output":
        # Side guides and crossbar surround the moving ram.
        for px in (-1.02, 7.88):
            cube(post, [px, 4.89, -7.69], [1.14, 5.96, 2.19], 2)
            cube(post, [px-.33, 4, -8.24], [1.8, .89, 3.28], 7)
        cube(post, [-1.26, 10.85, -8.76], [10.52, .91, 1.64], 2)
    shaft = bone(name+"_shaft", [x, 14, 0], 1)
    cube(shaft, [x-.76, 13.24, -4.28], [1.52, 1.52, 11.16], 4 if name == "input" else 7)
    gear = bone(name+"_gear", [x, 14, 0], t if t > 1 else 0, name+"_shaft")
    # Leave clearance for the corners of both rotating octagonal blanks.
    radius = 2.91 if name == "input" else 5.74
    for j in range(4):
        cube(gear, [x-radius, 14-radius*.4, -2+j*.04], [radius*2, radius*.8, 3-j*.08], tile, j*45)
        profile(gear["cubes"][-1], tile*8, 2, 8, 4)
    marker = 12 if name == "input" else 13
    phase = 0 if name == "input" else 11.25
    for j in range(tooth):
        cube(gear, [x-.525, 14+radius-.23, -2.12], [1.05, round(r+.98-radius, 3), 2.96],
             marker if j == 0 else tile, j*360/tooth+phase)
        if j:
            profile(gear["cubes"][-1], tile*8, 0, 3, 2)
    cube(gear, [x-1.43, 12.57, -2.49], [2.86, 2.86, .72], 14 if name == "input" else 15)
    cube(gear, [x-1.11, 12.89, -2.96], [2.22, 2.22, 4.76], 2)
    # Continue each marker onto the wheel, aligned with its actual tooth.
    cube(gear, [x-.39, 15.14, -2.64], [.78, r-.79, .91], marker, phase)
    cube(shaft, [x-.94, 13.06, -4.79], [1.88, 1.88, .51], 15 if name == "input" else 14)
    tracks[name+"_shaft"]["rotation"]={key(i*.5):[0,0,round(rpm*6*(i*.5-3),4)] for i in range(6,21)}

press = bone("press", [4, 14, -6], 5)
cube(press, [1.42, 9.1, -8.04], [5.16, 1.08, 4.08], 2)
cube(press, [3.08, 10.18, -6.94], [1.84, 2.66, 1.88], 7)
# The bottom plane stays at y=4.93 at the lower stop, 0.13 above the product.
cube(press, [.74, 7.63, -8.43], [6.52, 1.47, 4.86], 6)
cube(press, [.74, 7.63, -8.72], [6.52, .46, .29], 3)
tracks["press"]["position"]={key(5+i*.5):[0,0 if i%2==0 else -2.7,0] for i in range(11)}
arrow = bone("arrow",[11,15,-6],0,"press")
cube(arrow, [10.56, 11.73, -7.67], [.88, 3.24, .92], 4)
cube(arrow, [9.66, 10.74, -7.67], [2.68, .99, .92], 4)
cube(arrow, [10.5, 9.82, -7.67], [1, .92, .92], 4)
raw = bone("raw", [4, 4, -6], 1)
cube(raw, [2.33, 4, -7.36], [3.34, 1.71, 2.72], 9)
tracks["raw"]["scale"].update({"4.95":[1]*3,"5":[.06]*3})
product = bone("product",[4,4,-6],5)
cube(product, [1.12, 4, -8.12], [5.76, .8, 4.24], 10)
anim = {"animations":{"rest":{"animation_length":1,"loop":True,"bones":{"platform":{"position":[0,0,0]}}},"lesson":{"animation_length":10,"loop":False,"bones":tracks}}}
for name,data in (("geo",floor),("animation",anim),("ui",{"backend":"ray","native_variant":"motion",
        "menu_thumbnail":True,"menu_clock":True,"menu_orbit":{"from":.8,"to":1,"degrees":360},
        "runtime_bones":["press","input_shaft","output_shaft"]})):
    (out/("gear_lesson."+name+".json")).write_text(json.dumps(data,separators=(",",":"))+"\n",encoding="utf8")
atlas.save(out/"gear_lesson.png")
