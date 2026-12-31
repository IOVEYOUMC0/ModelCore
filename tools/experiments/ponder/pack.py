"""Compose a local 26.3 teaching pack. The base pack, vanilla text and production entry points are untouched."""
import argparse
import io
import json
import math
import time
import sheet
import zipfile
from pathlib import Path
from PIL import Image
import typeface as fonts

HERE=Path(__file__).resolve().parent
NS='assets/modelcore/'
INC=NS+'shaders/include/'
MARK=32
MODES=('off','line','fixed','near','independent','number','runtime','clear','hide','pan','outside','meter','native','dual')


def png(im):
    data=io.BytesIO()
    im.save(data,'PNG')
    return data.getvalue()


def assemble(files, native_test=False):
    def get(name):
        return files[INC+name+'.glsl'].decode()
    def put(name,value):
        files[INC+name+'.glsl']=value.encode()
    def patch(s,old,new):
        if s.count(old)!=1:
            raise ValueError('Shader contract changed: '+old)
        return s.replace(old,new)
    original_vertex=get('entry_text_vertex')
    if native_test:
        text=get('entry_text_vertex')
        put('entry_text_vertex',patch(text,'    labCheckTile();',
            '    labCheckTile();\n'+(HERE/'native.glsl').read_text('utf8')))
    # Use the existing GUI wire and real item cutout entry. Do not touch other macro variants.
    for stage in ('vertex','fragment'):
        entry='#define LAB_LOC_WIRE 7\n#define LAB_LOC_COORD 12\n'+(original_vertex if stage=='vertex' else get('entry_text_fragment'))
        body=get('gui_'+stage)
        if '#define LAB_COMPONENTS' not in body or '#define LAB_VIEWPORTS' not in body:
            raise ValueError('Compile selection and viewport records first')
        if stage=='vertex':
            code=(HERE/'project.glsl').read_text('utf8')
            body=patch(body,'void labCheckTile(){',code+'\nvoid labCheckTile(){')
            body=patch(body,'    labFindTile();','    qaLesson();')
            body=patch(body,'    if(labTile.w==0)return;',
                       '    if(qaIsGlyph){labWire[0].x=5u<<28;labWire[3].y=255u<<22;return;}\n    if(labTile.w==0)return;')
        else:
            body=body.split('vec4 labDraw(){')[0]
            model=patch(get('gui/model_fragment'),'        float cover=layered?paint.a:1.;',
                        '        qaMarkSurface(hit,color);\n        float cover=layered?paint.a:1.;')
            model=patch(model,'labFilter=effect==3?1:0;', 'labFilter=qaInfo.x==8?2:(effect==3?1:0);')
            model=patch(model,'    int width=1,flags=0;', '    if(effect!=0)accent=qaAccent();\n    int width=qaMeta(25).y,flags=0;')
            model=patch(model,'if(effect!=0)color=labHighlight(color,hit.prim,layer,effect,flags,width,accent,start,slope,dx,dy);',
                    'if(effect!=0 && qaInfo.x!=8)color=mix(color,labHighlight(color,hit.prim,layer,effect,flags,width,accent,start,slope,dx,dy),qaClock.z);')
            # Only the QA copy of selection gains per-cue strength. Keep the production entry untouched.
            selection=patch(get('gui/selection'),'color=mix(color,accent,.45);','color=mix(color,accent,qaStrength());')
            put('lesson_selection',selection)
            body=patch(body,'#include <modelcore:gui/selection.glsl>','float qaStrength();\n#include <modelcore:lesson_selection.glsl>')
            put('lesson_model',model)
            body=patch(body,'#include <modelcore:gui/model_fragment.glsl>',
                       (HERE/'surface.glsl').read_text('utf8')+'\n#include <modelcore:lesson_model.glsl>')
            body+='\n'+(HERE/'ink.glsl').read_text('utf8')+'\n'+(HERE/'overlay.glsl').read_text('utf8')
        put('lesson_'+stage,body)
        entry=patch(entry,'<modelcore:gui_'+stage+'.glsl>','<modelcore:lesson_'+stage+'.glsl>')
        put('entry_item_'+stage,entry)


def geometry(files,variant,image,dynamic,languages):
    def store(key, value):
        files[NS+key+'.json']=json.dumps(value,separators=(',',':')).encode()
    def quad(y,tint,z):
        x=variant*2
        w,h=image.size
        face={'texture':'#data','tintindex':tint,'uv':[16*(x+.5)/w,16*(y+.5)/h,16*(x+1.5)/w,16*(y+1.5)/h]}
        return {'from':[-12.25,-7,z],'to':[28.25,23,z+.0625],'shade':False,'faces':{'south':face}}
    elements=[quad(0,0,8),{'from':[7,7,7],'to':[9,9,7.5],'shade':False,'faces':{'north':{'texture':'#tick'}}}]
    elements.extend(quad(26+2*n,n+1,8) for n in range(languages-1))
    if dynamic:
        elements.append(quad(4,languages,7.5))
        elements.extend(quad(2,n+languages+1,7.75) for n in range(fonts.CAPACITY))
    tex='modelcore:item/lesson_glyphs'
    root='lesson/a'+str(variant)
    textures={'data':tex,'particle':tex,'tick':'modelcore:item/lesson_tick'}
    store('models/item/'+root,dict(textures=textures,display={'gui':{'scale':[4,3,1]}},elements=elements))
    tints=[{'type':'minecraft:custom_model_data','index':i,'default':0}
           for i in range(languages+(fonts.CAPACITY+1 if dynamic else 0))]
    store('items/'+root,{'oversized_in_gui':True,'model':{'type':'minecraft:model',
          'model':'modelcore:item/'+root,'tints':tints}})


class Tile:
    """Read the exact fit record and the motion group used by each compiled geometric component."""
    def __init__(self, source, report):
        self.im=Image.open(io.BytesIO(source)).convert('RGB')
        self.meta=report
        if self.head(2)[0]!=5 or not self.addr(52):
            raise ValueError('Missing v5 fit table')
    def head(self,i):
        return self.im.getpixel((i,0))
    def addr(self,i):
        return int.from_bytes(bytes(self.head(i)),'little')
    def val(self,i):
        return self.im.getpixel((i%self.im.width,2+i//self.im.width))
    def word(self,i):
        return int.from_bytes(bytes(self.val(i)),'little')
    def vec(self,i):
        return [(a*256+b-32768)/512 for a,b in zip(self.val(i),self.val(i+1))]
    def resolve(self,cue):
        code=next(row[-1] for row in self.meta["component_nodes"] if row[0]==cue['target'])
        table=self.addr(52)
        row=next(k for k in range(self.word(table)) if self.word(table+1+k*8)==code)
        ref=table+1+row*8
        info=self.word(ref+1)
        local=[a*2**(info>>8)+b*self.meta["unit"] for a,b in zip(self.vec(ref+6),cue['offset'],strict=True)]
        witness=cue.get("witness",[65535,255])
        if witness[0]!=65535:
            # This QA patch is on the real surface. Never silently retarget a changed model.
            if self.word(self.addr(51)+witness[0])!=code:
                raise ValueError('Surface marker no longer belongs to '+cue['target'])
            prim=self.addr(4)+(self.head(9)[2]&15)*witness[0]
            center=self.vec(prim)
            axis=witness[1]//2
            center[axis]+=self.vec(prim+2)[axis]*(-1 if witness[1]%2 else 1)
            if math.dist(local,center)>.025:
                raise ValueError(('Review independent face witness',cue['id'],center,local))
        return row,info&255,code,local


def build(a):
    start=time.perf_counter()
    out=a.out
    data=a.data or out.parent/'data'
    sheetdata=sheet.Sheet(a)
    im=sheetdata.im
    lessons=sheetdata.lessons
    report={row['id']:row for row in json.loads((data/'models-report.json').read_text('utf8'))}
    with zipfile.ZipFile(data/'ModelCore.zip') as z:
        files={n:z.read(n) for n in z.namelist()}
    assemble(files,a.native_test)
    files.update(sheetdata.licenses)
    language=sheetdata.language
    languages=len(language.locales)
    files.update(language.controls)
    sheet.write_json(out/'sources.json',sheetdata.sources)
    tick=Image.new('RGBA',(16,32),(0,0,0,0))
    tick.putpixel((0,0),(8,9,10,255))
    tick.putpixel((0,16),(12,13,14,255))
    files[NS+'textures/item/lesson_tick.png']=png(tick)
    files[NS+'textures/item/lesson_tick.png.mcmeta']=b'{"animation":{"frametime":1}}'
    variants={}
    diagnostics={}
    references={}
    models={}
    for lesson in lessons:
        model=lesson['model']
        tiles=report[model]
        tile=Tile(files[NS+'textures/item/'+model+'.png'],tiles)
        slot=models.setdefault(model,len(models))
        if slot>1 or tile.im.width>512 or tile.im.height+MARK>432:
            raise ValueError("The two QA Ray fixtures must each fit in 512 x 400")
        im.paste(tile.im,(slot*512,MARK))
        clip=next(row.split('\t')[3].split(',').index(lesson['clip'])
                  for row in (data/'models.tsv').read_text("utf8").splitlines() if row.split('\t')[0]==model)
        camera=lesson['camera']
        lesson['waitAt']=lesson['wait']
        starts=[c['from'] for c in lesson['cues']]+[lesson['duration']+1]
        for ix,cue in enumerate(lesson['cues']):
            name=lesson['id']+'/'+cue['id']
            row,instance,mask,point=tile.resolve(cue)
            # Public sampler control. Visual leaves inherit the containing motion group.
            bone=cue['target']
            offset=cue['offset']
            if bone.startswith("visual:"):
                bone="bone:"+tiles['motion_groups'][instance]['bone']
                proxy=tile.resolve(dict(target=bone,id=cue['id'],offset=[0,0,0]))[3]
                offset=[(a-b)/tiles["unit"] for a,b in zip(point,proxy)]
            centre=[c+(a*256+b-32768)/512/tiles["unit"]
                    for c,a,b in zip(tiles['centre'],tile.head(17),tile.head(18))]
            references[name]={'model':model,'bone':bone,'clip':clip,'offset':offset,'center':centre,
                'factor':tile.addr(19)/65536*tiles["unit"]*camera['scale'],
                'from':lesson['range'][0]/lesson['clipTicks'],'to':lesson['range'][1]/lesson['clipTicks'],
                'heading':-camera["rootYaw"],'pitch':camera["pitch"],'pan':camera["offset"]}
            skin=cue.get('style',sheetdata.default)
            diagnostics[name]=dict(filename=tiles['file'],node=cue['target'],fitRow=row,instance=instance,
                mask=mask,local=point,lines=sheetdata.boxes[name+'/'+skin]['message']['rows'],marker=cue.get("witness"))
            def fixed(c):
                offset=[round(32768+b*512*tiles['unit']) for b in c['offset']]
                if len(offset)!=3 or any(v<0 or v>65535 for v in offset):raise ValueError('Invalid offset '+name)
                return tuple(v>>8 for v in offset),tuple(v&255 for v in offset)
            key=sheetdata.default
            variants_for=[(key,mode) for mode in MODES if mode not in ('dual','native')]
            if 'independent' not in lesson:variants_for.remove((key,'independent'))
            if 'companion' in cue:variants_for.append(('pair','dual'))
            if a.native_test:variants_for.append((key,'native'))
            variants_for.extend((k,m) for k in sheetdata.styles if k not in (key,'pair')
                                for m in ('fixed','near','runtime','number'))
            for skin,mode in variants_for:
                suffix='' if skin in (key,'pair') else '@'+skin
                variant=len(variants)+1
                if variant>511:raise ValueError("Too many style combinations in this QA atlas")
                variants[name+'/'+mode+suffix]=variant
                x=variant*2
                for layer,y in enumerate([0,2,4,*[26+2*n for n in range(languages-1)]]):
                    for j in range(4):
                        im.putpixel((x+j%2,y+j//2),(211+2*layer+(variant>>8),176+j,variant&255))
                witness,side=cue.get('witness',[65535,255])
                primary=lesson['id']+'/__tip_'+cue['id']+'/'+skin if mode=='independent' else name+'/'+skin
                box=sheetdata.boxes[primary]
                msg=box['message']
                left,top=box["left"],box["top"]
                sec=[(0,0,0)]*5
                if mode=='dual':
                    secondary=sheetdata.pairs[primary]
                    other=sheetdata.cues[secondary][1]
                    second=sheetdata.boxes[secondary]
                    other_top=second["top"]
                    if cue.get("companionAbove"):
                        if msg["height"]!=second['message']['height']:
                            raise ValueError("Use equal card heights for companionAbove")
                        top,other_top=other_top,top
                    sec=[(tile.resolve(other)[0],sheetdata.cards[secondary],other['step']),*fixed(other),
                         (second['left'],other_top,second['message']['width']),(second['message']['height'],0,0)]
                light={**lesson.get('highlight',{}),**cue.get('highlight',{})}
                effect=sheet.HIGHLIGHTS.index(light.get('mode','tint'))
                fade=cue.get('fadeTicks',lesson.get('fadeTicks',3))
                if not 0<=fade<=16:raise ValueError("Invalid fade length")
                values=[
                    (clip,row,MODES.index(mode)),(*lesson['range'],lesson['clipTicks']),
                    (lesson['duration'],starts[ix],starts[ix+1]),
                    (round(-camera['rootYaw']*256/360)%256,camera['pitch']+90,round(camera['scale']*100)),
                    (128+camera['offset'][0],128+camera['offset'][1],lesson["waitAt"]),
                    *fixed(cue),
                    (sheetdata.cards[primary],cue["step"],sheetdata.ids[skin]),(witness&255,witness>>8,side),tuple(lesson["keys"]),
                    (slot,fade,effect),(left,top,msg["width"]),(msg["height"],box["table"],sheet.unit(light.get('strength',.45))),
                    *sec,sheet.rgb(light.get('color','#1af2ff')),(cue['until'],light.get('width',1),0)]
                for y,pixel in enumerate(values,6):
                    if len(pixel)!=3 or not all(type(v) is int and 0<=v<=255 for v in pixel):
                        raise ValueError((name,y,pixel))
                    im.putpixel((x,y),pixel)
                geometry(files,variant,im,mode=='runtime',languages)
    sprite=png(im)
    files[NS+'textures/item/lesson_glyphs.png']=sprite
    catalog=dict(lessons={lesson["id"]:lesson for lesson in lessons},variants=variants,references=references,
                 fonts=sheetdata.fonts,styles=sheetdata.styles,defaultStyle=sheetdata.default,
                 locales=language.locales,dictionary=language.dictionary,dynamic=language.dynamic,
                 placeholders=language.options)
    sheet.write_json(out/'catalog.json',catalog)
    (out/'bindings.json').write_text(json.dumps(diagnostics,indent=2,ensure_ascii=False),'utf8')
    with zipfile.ZipFile(out/'live.zip','w',compression=8) as z:
        for key,value in sorted(files.items()):
            z.writestr(zipfile.ZipInfo(key,(2026,12,31,0,0,0)),value,compress_type=8)
    sizes=dict(variants=len(variants),layouts=len(sheetdata.cards),fonts=sheetdata.stats,
               metadataRows=sheetdata.font_y,width=im.width,height=im.height,rawRGBBytes=im.width*im.height*3,
               spriteBytes=len(sprite),archiveBytes=(out/'live.zip').stat().st_size,
               serverCatalogBytes=(out/'catalog.json').stat().st_size,buildMs=round((time.perf_counter()-start)*1000,2))
    (out/'sizes.json').write_text(json.dumps(sizes,indent=2,ensure_ascii=False),'utf8')
    print("pack",out,sizes)


if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('out',type=Path)
    p.add_argument('--config',type=Path,default=HERE/'classroom.yml')
    p.add_argument('--font',type=Path,help='Optional local outline font, for measurements')
    p.add_argument('--charset',choices=('lesson','gb','cjk'))
    p.add_argument('--chars',default='',help='Extra live characters')
    p.add_argument('--text',type=Path,action='append',default=[],help='Additional UTF-8 corpus, repeatable')
    p.add_argument('--bits',type=int,choices=(1,2,4,8))
    p.add_argument('--runtime',type=Path,default=fonts.RUNTIME)
    p.add_argument('--data',type=Path)
    p.add_argument('--lessons',type=Path,help='Optional lesson array from JSON or YML')
    p.add_argument('--native-test',action='store_true',help='Enable the separate native title control')
    build(p.parse_args())
