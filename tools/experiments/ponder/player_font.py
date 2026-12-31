"""Local QA control: a hand-drawn diamond in place of G, with a distinct advance."""
import io
import json
import sys
import zipfile
from pathlib import Path
from PIL import Image, ImageDraw

def build(out):
    icon=Image.new("RGBA",(8,8))
    d=ImageDraw.Draw(icon)
    d.polygon([(3,0),(6,3),(3,6),(0,3)],fill="#fff568")
    d.point((3,3),fill="#2c5279")
    data=io.BytesIO()
    icon.save(data,"PNG")
    with zipfile.ZipFile(out/"player.zip","w",compression=8) as z:
        with zipfile.ZipFile(out/"live.zip") as base:
            z.writestr("pack.mcmeta",base.read("pack.mcmeta"))
        z.writestr("assets/minecraft/font/default.json",json.dumps(dict(providers=[
            dict(type="bitmap",file="lesson:font/diamond.png",height=8,ascent=7,chars=["G"])])))
        z.writestr("assets/lesson/textures/font/diamond.png",data.getvalue())

if __name__=="__main__":
    build(Path(sys.argv[1]))
