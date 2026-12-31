"""Lesson font subsets. Read the installed open Unifont asset or a developer supplied outline.
The vanilla bitmap sheets, font pages and client code are never written to an item atlas.
"""
from dataclasses import dataclass
from pathlib import Path
import io
import json
import math
import time
import zipfile
import numpy as np
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[3]
RUNTIME = ROOT / 'qa/runtime/26.3/runtime.json'
CAPACITY = 54
STATES = ("已暂停", "播放中", "倒放中", "已结束")
REQUIRED = " ?…0123456789 · 第步"+''.join(STATES)


def characters(kind, lessons, extra=""):
    """Collect actual visible strings, including localized cards and independently displayed hints."""
    wanted = set(REQUIRED+extra)
    for lesson in lessons:
        wanted.update(lesson["title"])
        for cue in [*lesson["cues"],lesson.get("independent",{})]:
            for k in ("name","body","short","hint"):
                wanted.update(cue.get(k,""))
    if kind == "cjk":
        wanted.update(map(chr,range(0x4e00,0xa000)))
        wanted.update(map(chr,range(0xff01,0xff5f)))
    elif kind == "gb":
        for a in range(0xb0,0xf8):
            for b in range(0xa1,0xff):
                wanted.update(bytes([a,b]).decode("gb2312","ignore"))
    elif kind != "lesson":
        raise ValueError(kind)
    return sorted(ord(c) for c in wanted if ord(c)>=32 and c!='\x7f')


@dataclass
class Face:
    name: str
    cell: int
    glyphs: dict
    licence: bytes = b""


def unifont(wanted, runtime=RUNTIME):
    """Use the same 16-row GNU Unifont and size overrides as the local 'uniform', non-JP variant."""
    r=json.loads(runtime.read_text("utf8"))
    root=Path(r["assets"])
    index=json.loads((root/"indexes"/(r["asset_index"]+".json")).read_text("utf8"))["objects"]
    def asset(key):
        name=index[key.replace(':','/')]["hash"]
        return (root/"objects"/name[:2]/name).read_bytes()
    definition=json.loads(asset("minecraft:font/include/unifont.json"))
    provider=next(p for p in definition["providers"] if p["type"]=="unihex" and not p.get("filter"))
    overrides=provider.get("size_overrides",[])
    with zipfile.ZipFile(r["client"]) as client:
        space=json.loads(client.read("assets/minecraft/font/include/space.json"))["providers"][0]["advances"][" "]
    glyphs={32:(np.zeros((16,16),dtype=np.uint8),space)}
    wanted=set(wanted)-{32}
    with zipfile.ZipFile(io.BytesIO(asset(provider["hex_file"]))) as archive:
        name=next(n for n in archive.namelist() if n.endswith('.hex'))
        for line in archive.read(name).splitlines():
            key,data=line.split(b":")
            cp=int(key,16)
            if cp not in wanted:
                continue
            raw=bytes.fromhex(data.decode("ascii"))
            if len(raw) not in (16,32,48,64):
                raise ValueError("Unexpected hex width")
            mask=np.unpackbits(np.frombuffer(raw,dtype=np.uint8)).reshape(16,-1)
            cols=mask.any(axis=0).nonzero()[0]
            if not len(cols):
                continue
            left,right=int(cols[0]),int(cols[-1])
            for ov in overrides:
                if ord(ov["from"])<=cp<=ord(ov["to"]):
                    left,right=ov["left"],ov["right"]
                    break
            width=right-left+1
            if width>16 or left<0:
                continue  # This experiment never cuts a double-wide glyph to fit.
            cell=np.zeros((16,16),dtype=np.uint8)
            ink=mask[:,left:right+1]
            cell[:,:ink.shape[1]]=ink*255
            glyphs[cp]=(cell,width//2+1)
        return Face(name,16,glyphs,archive.read("LICENSE.txt"))


def outline(path,wanted):
    font=ImageFont.truetype(str(path),20)
    try:
        font.set_variation_by_axes([570])
    except (AttributeError,OSError):
        pass
    def bitmap(cp):
        im=Image.new("L",(24,24))
        left,top,right,bottom=font.getbbox(chr(cp),anchor="ls")
        # Preserve the baseline and account for e.g. the negative left bearing of a lowercase j.
        x=max(1,-left)
        if right+x>24 or top < -19 or bottom>5:
            return None,0
        ImageDraw.Draw(im).text((x,19),chr(cp),font=font,fill=255,anchor="ls")
        advance=max(right+x,font.getlength(chr(cp)))
        return np.asarray(im),max(2,math.ceil(advance*8/24))
    fallback,_=bitmap(0x10ffff)
    missing=None if fallback is None else fallback.tobytes()
    glyphs={}
    for cp in wanted:
        tile,advance=bitmap(cp)
        if tile is None or ((tile.tobytes()==missing or not tile.any()) and cp!=32):
            continue
        glyphs[cp]=tile,advance
    return Face(path.name,24,glyphs)


def compress(face, wanted, bits):
    """Pack 24 / bits samples per opaque RGB texel. One-based IDs make zero a transparent sentinel."""
    if bits not in (1,2,4,8):
        raise ValueError("Expected 1, 2, 4 or 8 bit coverage")
    ids={}
    unique={}
    advances=[0]
    raw=[]
    lost=[]
    for cp in wanted:
        if cp not in face.glyphs:
            lost.append(f"U+{cp:04X}")
            continue
        pixels,adv=face.glyphs[cp]
        quant=((pixels.astype(np.uint16)*((1<<bits)-1)+127)//255).astype(np.uint8)
        if cp!=32 and not quant.any():
            lost.append(f"U+{cp:04X}")
            continue
        key=(quant.tobytes(),adv)
        if key not in unique:
            unique[key]=len(advances)
            advances.append(int(adv))
            raw.append(quant)
        ids[cp]=unique[key]
    for c in REQUIRED:
        if ord(c) not in ids:
            raise ValueError(f"Required character missing: {c!r}")
    size=len(unique)
    if size>32767:
        raise ValueError("The 24-bit slot fits at most 32767 distinct glyphs")
    values=np.stack(raw).reshape(-1,8//bits)
    packed=(values.astype(np.uint16) << (np.arange(8//bits)*bits)).sum(axis=1).astype(np.uint8)
    return packed,dict(glyphs=ids,advances=advances,capacity=CAPACITY),dict(
        font=face.name,cell=face.cell,maskBits=bits,requested=len(wanted),mapped=len(ids),
        missing=lost,unique=size,duplicates=len(ids)-size,indexBits=size.bit_length(),
        originalMaskBytes=len(ids)*face.cell**2,packedBytes=len(packed))


def atlas(path, kind, lessons, extra="", bits=None, runtime=RUNTIME):
    start=time.perf_counter()
    wanted=characters(kind,lessons,extra)
    face=unifont(wanted,runtime) if path is None else outline(path,wanted)
    if bits is None:
        bits=1 if path is None else 4
    masks,table,metrics=compress(face,wanted,bits)
    metrics["fontMs"]=round(1000*(time.perf_counter()-start),2)
    return masks,table,metrics,face.licence
