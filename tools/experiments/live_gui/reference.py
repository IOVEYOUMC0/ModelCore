"""Independent fixed-pose control. Original text path and original Ray texture, no live slot/UV/tint decoder.
Only in this offline reference replace two camera inputs with unquantized uniforms in the GL harness."""
from pathlib import Path
import sys,json,csv,math,io
import numpy as np
from PIL import Image,ImageDraw
sys.path.insert(0,str(Path(__file__).resolve().parents[2]/'bench'))
import gl
pack=gl.Pack(Path(sys.argv[1]))
run=Path(sys.argv[2])
dest=run/'reference'
dest.mkdir(exist_ok=True)
sprite=Image.open(io.BytesIO(pack.bytes("assets/modelcore/textures/item/trail_rover.png")))
atlas=Image.new("RGBA",(1024,1024))
atlas.paste(sprite,(0,0))
atlas.save(dest/"atlas.png")
Image.new('RGBA',(16,16),(255,)*4).save(dest/'white.png')
vert,frag=pack.program("text",("IS_GUI",))
marker='labCamera(kind,tag,manualYaw);'
assert vert.count(marker)==1
vert=vert.replace(marker,marker+'''
    float refAngle=radians(ScreenSize.x);
    labSwing=vec4(sin(refAngle),cos(refAngle),sin(radians(20.)),0.);
    labFrame.z*=ScreenSize.y;
''')
tag=0xdc0000|(8<<14)|(10<<10)|4
glyph=gl.quad(1./2048,-1,8,8,(0,0,sprite.width/1024,sprite.height/1024),[(tag>>k&255)/255 for k in [16,8,0]]+[1.])
cases=list(csv.DictReader((run/'links.csv').open()))[:10]
jobs=[]
for row in cases:
    desired=float(row['yaw'])
    zoom=float(row['zoom'])
    snapped=round(desired*1024/360)*360/1024
    for label,y,z in [('exact',desired,zoom),('snapped',snapped,zoom),('minus',desired-1,zoom),('plus',desired+1,zoom),
                      ('out',desired,zoom*.98),('in',desired,zoom*1.02)]:
        u=gl.gui_blocks(90,90,0)
        u['Globals'][8:10]=[y,z]
        draw=gl.draw("reference",glyph,{"Sampler0":"atlas","Sampler2":"white"},u,blend=False)
        jobs.append(dict(name=row['seq']+label,width=270,height=270,draws=[draw],repeat=1,image=True))
r,images,_=gl.run({'reference':(vert,frag)},{'atlas':dest/'atlas.png','white':dest/'white.png'},jobs,dest/'gl')
proof=Image.new('RGB',(220*5,241*4),(21,25,32))
w=ImageDraw.Draw(proof)
summary=[]
for j,row in enumerate(cases):
    live=np.array(Image.open(run/'keyframes'/(row['first_frame']+'.png')).convert('RGB'))
    result={'seq':j+1,'target':float(row['yaw']),'zoom':float(row['zoom'])}
    for label in ['exact','snapped','minus','plus','in','out']:
        im=images[row['seq']+label]
        alpha=im[:,:,3:4].astype(float)/255.
        rgb=(im[:,:,:3]*alpha+[16,23,31]*(1.-alpha)).round().astype('uint8')
        diff=np.abs(live.astype('int16')-rgb)[9:-3,3:-3]
        result[label]=round(float(diff.mean()),5)
        if label=='exact':
            x=(j%5)*220
            y=(j//5)*482
            for idx,array in enumerate((live,rgb)):
                proof.paste(Image.fromarray(array).resize((220,220),Image.Resampling.LANCZOS),(x,y+241*idx))
                w.text((x+5,y+222+241*idx),('#%02d %s  %.2f deg  x%.2f'%(j+1,'game' if not idx else 'GL ref',float(row['yaw']),float(row['zoom']))),fill='#f4d383' if not idx else '#a2defe')
    result['distinguished']=result['exact']<min(result[k] for k in ('minus','plus','in','out'))
    summary.append(result)
proof.save(dest/'comparison.png')
(dest/'metrics.json').write_text(json.dumps(dict(renderer=r['renderer'],rows=summary),indent=2),'utf8')
print(r['renderer'],sum(x['distinguished'] for x in summary),summary[0])
