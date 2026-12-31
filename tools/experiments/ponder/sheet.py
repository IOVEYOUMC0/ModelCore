"""A single QA item sprite. Static layout indices and live text share the same compressed glyphs."""
import json
import math
import os
from pathlib import Path
import subprocess
import classroom
import language
import numpy as np
from PIL import Image, ImageColor

import typeface

W,UI=1024,512
ROW_H=11
COLOR_FIELDS=('titleColor','bodyColor','shadowColor','background','borderColor','lineColor')
SHAPES=('ring','diamond','dot','none')
HIGHLIGHTS=('off','tint','dim','outline')
ROUTES=('elbow','straight')


def rgb(s):
    color=ImageColor.getrgb(s)
    if len(color)!=3:
        raise ValueError('Use an RGB color and a separate alpha')
    return color


def unit(x):
    if type(x) not in (int,float) or not 0<=x<=1:
        raise ValueError('Opacity and strength are fractions in [0,1]')
    return round(x*255)


def style(base,overrides):
    unknown=overrides.keys()-base.keys()
    if unknown:
        raise ValueError(f"Unknown style fields: {unknown}")
    s={**base,**overrides}
    classroom.validate_style(s)
    if not .25<=s['scale']<=3 or not .25<=s['lineWidth']<=4 or not 1<=s['radius']<=6:
        raise ValueError("Scale, line width or radius is outside the supported range")
    for key in ('titleSize','bodySize'):
        s[key]=math.floor(s[key]*s['scale']+.5)
    for key in ('titleSize','bodySize','padding','leading','tracking','margin','offsetX','offsetY','width',
                'height','minWidth','maxWidth','maxLines','border','reserveDigits','slice'):
        if type(s[key]) is not int:
            raise ValueError(f"Expected integer GUI pixels: {key}")
    for key in COLOR_FIELDS:
        rgb(s[key])
    if s["texture"] and (not s["width"] or not s["height"]):
        raise ValueError("Use a fixed rectangle for textured runtime backgrounds")
    SHAPES.index(s["icon"])
    ROUTES.index(s["route"])
    unit(s['textAlpha'])
    unit(s['backgroundAlpha'])
    return s


def write_json(path,data):
    path.write_text(json.dumps(data,ensure_ascii=False,separators=(',',':')),'utf8')


class Sheet:
    def __init__(self,args):
        self.out=args.out
        self.root=args.config.resolve().parent
        cfg=classroom.read_yaml(args.config)
        self.lessons=cfg['lessons']
        if args.lessons:
            self.lessons=classroom.read_yaml(args.lessons)
        classroom.validate(cfg,self.lessons)
        self.language=language.Languages(self.root,cfg,self.lessons)
        self.default=cfg['default']
        self.styles={k:style(cfg['base'],v) for k,v in cfg['styles'].items()}
        if self.default not in self.styles or self.default=='pair' or len(self.styles)>32:
            raise ValueError("Missing default style or too many styles")
        self.ids={k:n for n,k in enumerate(self.styles)}
        self.fonts={}
        self.stats={}
        self.licenses={}
        self.texts={}
        self.cues={}
        self.cards={}
        self.masks={}
        self.sources={}
        extra=self.language.extra+cfg.get('extra','')+args.chars+''.join(p.read_text('utf8') for p in args.text)
        for name in dict.fromkeys(row['font'] for row in self.styles.values()):
            source=cfg["fonts"][name]
            file=None if source["source"]=="unifont" else self.root/source["source"]
            bits=source.get("bits")
            if args.font:
                file=args.font
                bits=None
            data,table,stats,lic=typeface.atlas(file,args.charset or source.get("charset","lesson"),self.lessons,
                extra+source.get('extra',''),args.bits or bits,args.runtime)
            self.masks[name]=data
            self.fonts[name]=table
            self.stats[name]=stats
            if lic:
                self.licenses["font-notices/"+name+".txt"]=lic
            elif source.get("license") and not args.font:
                self.licenses["font-notices/"+name+".txt"]=(self.root/source["license"]).read_bytes()
            self.sources[name]=dict(source=stats["font"],licenseBundled="font-notices/"+name+".txt" in self.licenses)
        self.prepare()
        self.layout()

    def add(self,lesson,cue,skin,near=False,second=False,small=False):
        k=lesson["id"]+"/"+cue["id"]+"/"+skin+("/secondary" if second else "")
        if k in self.texts:
            if second:
                k+=str(len(self.texts))
            else:
                return k
        self.texts[k]=dict(style=skin,near=near,second=second)
        self.cues[k]=lesson,cue
        self.cards[k]=len(self.cards)
        return k

    def prepare(self):
        self.pairs={}
        for lesson in self.lessons:
            cues={c['id']:c for c in lesson['cues']}
            for cue in lesson['cues']:
                if cue.get('style',self.default) not in self.styles or cue.get('style')=='pair':
                    raise ValueError("Unknown single-caption style in "+cue["id"])
                if not 1<=cue['step']<=9:
                    raise ValueError("One-digit teaching step expected")
                for skin in self.styles:
                    if skin!='pair':
                        self.add(lesson,cue,skin,near=True)
                if 'companion' in cue:
                    other=cues[cue["companion"]]
                    if other is cue:
                        raise ValueError("A companion must be another cue")
                    primary=self.add(lesson,cue,'pair',small=True)
                    self.pairs[primary]=self.add(lesson,other,'pair',second=True,small=True)
                if 'short' in cue:
                    cue['shortText']=cue['short']
        for lesson in self.lessons:
            independent=lesson.get("independent")
            if independent:
                for cue in lesson["cues"]:
                    self.add(lesson,dict(independent,id="__tip_"+cue["id"],step=cue["step"]),self.default)
        self.stride=len(self.cards)
        if self.stride>255:
            raise ValueError("At most 255 layouts per language")
        # Every language has the same card indices and its own measured dimensions.
        source=self.texts
        self.texts={}
        self.localized={}
        for i,name in enumerate(self.language.locales):
            for key,info in source.items():
                lesson,cue=self.cues[key]
                title,body=self.language.caption(name,cue,info['style']=='pair')
                k=key if i==0 else name+':'+key
                self.texts[k]=dict(info,title=title,body=body)
                self.cards[k]=i*self.stride+self.cards[key]
                self.localized[k]=name,lesson,cue

    def layout(self):
        request=dict(fonts=self.fonts,styles=self.styles,texts=self.texts)
        write_json(self.out/"layout-input.json",request)
        cp=os.pathsep.join(map(str,[self.out/"LiveGui.jar",typeface.ROOT/"api/build/libs/ModelCore-API.jar",
            typeface.ROOT/"qa/server/runtime/26.3/*"]))
        command=[Path(os.environ["JAVA_HOME"])/"bin/java","-cp",cp,"liveqa.Layout",self.out]
        subprocess.run(command,check=True)
        self.boxes=json.loads((self.out/"layout.json").read_text("utf8"))
        if set(self.boxes)!=set(self.cards):
            raise ValueError("Incomplete text layout")
        lut=(self.out/"layout.bin").read_bytes()
        grid=np.frombuffer(lut,dtype=np.uint8).reshape(-1,67,82,2)
        # For these right-side placements X and Y are independent. Assert the property for every built cell.
        self.lut=np.zeros((len(grid),82,3),dtype=np.uint8)
        self.lut[:,:,0]=grid[:,0,:,0]
        self.lut[:,:67,1]=grid[:,:,0,1]
        if (not np.all(grid[:,:,:,0]==self.lut[:,None,:,0]) or
                not np.all((grid[:,:,:,1]==self.lut[:,:67,None,1]) | (grid[:,:,:,0]==255))):
            raise ValueError("Nonseparable near layout. Review the coordinate table encoding.")
        self.grid_y=UI+math.ceil(len(self.cards)/6)*ROW_H
        self.font_y=self.grid_y+math.ceil(len(grid)/12)
        start=self.font_y
        self.rows={}
        for key,mask in self.masks.items():
            self.rows[key]=start
            start+=math.ceil(len(mask)/(3*W))
        if start>4096:
            raise ValueError("This QA sheet exceeds 4096 px in height")
        self.im=Image.new("RGB",(W,start))
        self.draw_layout()

    def draw_layout(self):
        im=self.im
        im.putpixel((0,0),(211,138,193))
        im.putpixel((0,1),(im.height&255,im.height>>8,0))
        im.putpixel((0,2),(self.grid_y&255,self.grid_y>>8,0))
        im.putpixel((0,3),(self.stride,len(self.language.locales),0))
        for j,axes in enumerate(self.lut):
            im.paste(Image.fromarray(axes[None,:,:]),(82*(j%12),self.grid_y+j//12))
        for key,arr in self.masks.items():
            h=math.ceil(len(arr)/(3*W))
            padded=np.pad(arr,(0,W*h*3-len(arr))).reshape(h,W,3)
            im.paste(Image.fromarray(padded),(0,self.rows[key]))
        for skin,s in self.styles.items():
            self.draw_style(s,self.ids[skin])
        for key,(locale,lesson,cue) in self.localized.items():
            self.draw_card(key,locale,lesson,cue)

    def draw_style(self,s,i):
        x=i*32
        key=s["font"]
        stats=self.stats[key]
        table=self.fonts[key]
        origin=self.rows[key]
        tex=(0,0,0)
        if s['texture']:
            path=self.root/s['texture']
            with Image.open(path) as image:
                w,h=image.size
                if w>32 or h>32 or 2*s["slice"]>=min(w,h) or s["slice"]<0:
                    raise ValueError("Provide a 1..32 pixel patch with a nonempty centre")
                if s['slice'] and min(s['width'],s['height'])<=2*s['slice']:
                    raise ValueError("Caption cannot fit texture corners")
                tmp=image.convert('RGBA')
                self.im.paste(tmp.convert('RGB'),(x,448))
                self.im.paste(tmp.getchannel('A').convert('RGB'),(x,480))
                tex=(w,h,s["slice"])
        def triplet(n):return n&255,(n>>8)&255,(n>>16)&255
        fields=[(s["titleSize"],s["bodySize"],s["leading"]),
                (s["padding"],s["border"],s["tracking"]),
                (s["area"][0]+s["margin"]+s["offsetX"],s["area"][1]+s["margin"]+s["offsetY"],int(s["snap"])),
                (s["width"],s["height"],int(s['shadow'])),
                (unit(s["backgroundAlpha"]),unit(s["textAlpha"]),ROUTES.index(s['route'])),
                *(rgb(s[k]) for k in COLOR_FIELDS),
                (round(32*s['lineWidth']),SHAPES.index(s['icon']),round(32*s['radius'])),tex,
                (origin&255,origin>>8,stats['cell']),
                (stats['maskBits'],table['advances'][table['glyphs'][48]],0),
                triplet(len(table['advances'])),triplet(table['glyphs'][48])]
        for j in range(10):
            if table['glyphs'][48+j]!=table['glyphs'][48]+j:
                raise ValueError("Digit range is not contiguous")
        for col,field in enumerate(fields):self.im.putpixel((x+col,432),field)

    def draw_card(self,key,locale,lesson,cue):
        n=self.cards[key]
        ox=n%6*162
        oy=UI+n//6*ROW_H
        box=self.boxes[key]
        self.im.putpixel((n,433),(box['message']['width'],box['message']['height'],box['table']))
        style=self.styles[self.texts[key]['style']]
        f=self.fonts[style["font"]]
        def mark(x,y,idx,adv):
            if x<0 or x+adv>162:raise ValueError("Text extends outside the canvas: "+key)
            for dx in range(adv):self.im.putpixel((ox+x+dx,oy+y),(idx&255,idx>>8,x))
        def label(row,s,x,right=False):
            ids=[f["glyphs"][ord(c)] for c in s]
            width=sum(f['advances'][i] for i in ids)
            if right:x-=width
            start=x
            for i in ids:
                advance=f['advances'][i]
                mark(x,row,i,advance)
                x+=advance
            return start,x
        title,states,hint=self.language.labels(locale,lesson,cue)
        for r,state in enumerate(states):
            end=label(r,title,4)[1]
            start=label(r,state,158,True)[0]
            if start<end+4 or end>76 or start<76:
                raise ValueError("Status collides with heading: "+key)
        if label(4,hint,4)[1]>158:
            raise ValueError("Hint too wide: "+key)
        for m in box['message']['marks']:
            mark(m['x'],5+m['row'],m['id'],m['advance'])
