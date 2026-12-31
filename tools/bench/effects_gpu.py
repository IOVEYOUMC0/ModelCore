"""Opt-in viewport effects in a compiled 26.3 pack. GL timer and trace counts are independent jobs."""
from pathlib import Path
from io import BytesIO
import argparse
import json
import numpy as np
from PIL import Image, ImageDraw
import gl


def run(folder, target):
    target.mkdir(exist_ok=True, parents=True)
    pack = gl.Pack(folder / "ModelCore.zip")
    catalog = json.loads((folder / "models-report.json").read_bytes())
    entry = next(r for r in catalog if r["id"] == "trail_lab")
    node = next(x for x in entry["component_nodes"] if x[2] == "door_l")
    mask = node[4] & 2047
    clip = next(i for i,x in enumerate(entry["animations"]) if x["name"] == "door_left")
    sprite = Image.open(BytesIO(pack.bytes("assets/modelcore/textures/item/trail_lab.png")))
    atlas = Image.new("RGBA", (1024, 1024))
    atlas.paste(sprite,(0,0))
    atlas.save(target/"atlas.png")
    Image.new("RGBA",(16,16),(255,)*4).save(target/"white.png")
    uv=(0,0,sprite.width/1024,sprite.height/1024)
    common=pack.program("text",("IS_GUI",))
    vert,frag=pack.program("text",("IS_GUI",), True)
    code="vec3 o=start,d=ray,grid,from;"
    if frag.count(code)!=1:
        raise ValueError("Expected a single trace entry point")
    counter=frag.replace("labFetches++;return texelFetch","return texelFetch").replace(code,"labFetches++;"+code)
    programs={"draw":common,"count":(vert,counter)}
    colors={"off":0,"local2":5,"local4":4,"full4":4,"outside":4}
    profiles=["off","tint","local2","local4","full4","pulse","flow","hide","emissive","fault","fade",
              "translucent","outside","cut","slice"]
    jobs=[]
    for key in profiles:
        mode=colors.get(key,1)
        index=entry["menu_viewports"].index("fit" if key in profiles[:5] else key)
        bits=(0 if mode==0 else 2047 if key=="full4" else mask) | (mode<<12) | (clip<<16)
        bits|=(26<<20)|(2<<25)|(1<<27)|(1<<29)
        tag=0x200000|(bits>>10)
        advance=1+2*(bits&1023)
        glyph=gl.quad(7+index+advance/2048,-12,8,8,uv,[(tag>>n&255)/255 for n in (16,8,0)]+[1])
        for i in range(4):
            counted=i==3
            draw=gl.draw("count" if counted else "draw",glyph,{"Sampler0":"atlas","Sampler2":"white"},gl.gui_blocks(176,90,.37))
            jobs.append(dict(name=f"{key}-{i}",width=528,height=270,draws=[draw],repeat=1 if counted else 40,image=i in (0,3)))
    result,images,_=gl.run(programs,{"atlas":target/"atlas.png","white":target/"white.png"},jobs,target/"gl")
    summary=dict(renderer=result["renderer"],version=result["version"],warmup=10,samples=30,rows={})
    sheet=Image.new("RGB",(5*224,3*247),"#121922")
    text=ImageDraw.Draw(sheet)
    for i,key in enumerate(profiles):
        shot=images[key+"-0"]
        counts=images[key+"-3"].astype(np.int64)
        times=[result["ns"][f"{key}-{n}"][10:]/1000 for n in range(3)]
        traces=int(counts[...,0].sum()+256*counts[...,1].sum())
        summary["rows"][key]=dict(us=[np.percentile(t,[50,95,99]).round(3).tolist() for t in times],
            calls=traces,pixels=int(np.count_nonzero(shot[...,3])),changed=int(np.any(shot!=images["off-0"],axis=2).sum()))
        part=Image.fromarray(shot).crop((21,0,291,270)).resize((220,220),Image.Resampling.LANCZOS)
        x,y=(i%5)*224,(i//5)*247
        sheet.paste(part,(x,y),part)
        text.text((x+3,y+222),f"{key}   {traces} calls",fill="#F1CF8B")
    sheet.save(target/"effects.png")
    (target/"summary.json").write_text(json.dumps(summary,indent=2),"utf8")
    report=summary["rows"]
    assert report["off"]["pixels"]>1000
    for key in profiles[1:]:
        assert report[key]["changed"]>0,key
    assert report["tint"]["calls"]==report["off"]["calls"]
    assert report["local4"]["calls"]>report["local2"]["calls"]>report["tint"]["calls"]
    assert report["outside"]["calls"]>report["off"]["calls"]
    print(json.dumps(summary))


if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("pack", type=Path)
    p.add_argument("output", type=Path)
    a=p.parse_args()
    run(a.pack,a.output)
