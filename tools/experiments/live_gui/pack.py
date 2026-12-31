"""Patch a disposable copy of a mixed ModelCore 26.3 archive. Never changes the project pack."""
import hashlib,io,json,zipfile,sys
from pathlib import Path
from PIL import Image
src=Path(__file__).resolve().parent
ns='assets/modelcore/'
inc=ns+'shaders/include/'
def png(img):
    b=io.BytesIO()
    img.save(b,'PNG')
    return b.getvalue()
def make(archive,out,transition=False):
    assert archive.resolve()!=out.resolve()
    with zipfile.ZipFile(archive) as z:files={n:z.read(n) for n in z.namelist()}
    def code(name):return files[inc+name+'.glsl'].decode()
    def put(name,txt):files[inc+name+'.glsl']=txt.encode()
    def asset(path,obj):files[ns+path]=json.dumps(obj,separators=(',',':')).encode()
    # Orthographic inventory test only. Keep text rendering, use vanilla for other cutout items in this QA copy.
    for side in ['vertex','fragment']:
        entry=code('entry_text_'+side)
        entry='#define LAB_LOC_WIRE 7\n#define LAB_LOC_COORD 12\n'+entry
        if side=='vertex':
            text=code('gui_vertex')
            text=text.replace('void labCheckTile(){',(src/'slot.glsl').read_text('utf8')+'\nvoid labCheckTile(){').replace('    labFindTile();','    qaFindTile();')
            assert '    qaFindTile();' in text
            if transition:
                text=text.replace('// QA_INTERPOLATION',(src/'transition.glsl').read_text('utf8'))
            put('live_vertex',text)
            entry=entry.replace('<modelcore:gui_vertex.glsl>','<modelcore:live_vertex.glsl>')
        else:
            diagnostic=(src/'diagnostic.glsl').read_text('utf8')
            if transition:
                # The timing experiment uses no selection, player portrait, world, effects or viewport shader.
                # Only specialize its cutout-item variant. The existing text path stays untouched.
                body=code('gui_fragment').split('vec4 labDraw(){')[0]
                for macro in ['LAB_COMPONENTS','LAB_VIEWPORTS','LAB_MENU_EFFECTS']:
                    body=body.replace('#define '+macro+'\n','')
                put('live_fragment',body)
                entry=entry.replace('modelcore:gui_fragment.glsl','modelcore:live_fragment.glsl')
                diagnostic=diagnostic.replace('vec4 sampleColor=labDraw();',
                    'labReceive(); vec4 sampleColor=labModel((labCoord*vec2(90.,-90.)-labFrame.xy)/labFrame.z);')
                diagnostic=diagnostic.replace('mix(vec3(.064,.09,.12),sampleColor.rgb,sampleColor.a)',
                    'sampleColor.rgb+vec3(.064,.09,.12)*sampleColor.a')
            entry=entry.replace('void main(){',diagnostic+'\nvoid main(){')
            entry=entry.replace('vec4 labPixel=labDraw();','vec4 labPixel=qaPaint();')
        put('entry_item_'+side,entry)
    tick=Image.new('RGBA',(16,32),(0,0,0,0))
    tick.putpixel((0,0),(8,9,10,255))
    tick.putpixel((0,16),(12,13,14,255))
    files[ns+'textures/item/live_tick.png']=png(tick)
    asset('textures/item/live_tick.png.mcmeta',{'animation':{'frametime':1}})
    variants={1:'rover',2:'outline',3:'isolate',4:'fox',5:'press',6:'forward',7:'reverse',8:'constant',9:'clock',10:'clock_animated',11:'probe'}
    if transition:variants.update({12+i:'blend_'+str(i) for i in range(64)})
    for model in ['trail_rover','post_fox','gear_lesson']:
        source=Image.open(io.BytesIO(files[ns+'textures/item/'+model+'.png'])).convert('RGBA')
        w,h=source.size
        h+=2
        image=Image.new('RGBA',(w,h),(0,0,0,255))
        image.paste(source,(0,2))
        for mode,path in variants.items():
            if {4:'post_fox',5:'gear_lesson'}.get(mode,'trail_rover')!=model:continue
            for j in range(4):image.putpixel((mode*2+(j%2),j//2),(211,176+j,mode,255))
            face={'texture':'#data','tintindex':0,'uv':[16*(2*mode+.5)/w,8/h,16*(2*mode+1.5)/w,24/h]}
            elements=[{'from':[-7,-7,8],'to':[23,23,8.25],'shade':False,'faces':{'south':face}}]
            if mode in (6,7,10) or mode>=12:
                elements.append({'from':[7,7,7],'to':[9,9,7.5],'shade':False,'faces':{'north':{'texture':'#tick'}}})
            tex='modelcore:item/live_'+model
            obj={'textures':{'data':tex,'particle':tex,'tick':'modelcore:item/live_tick'},'display':{'gui':{'scale':[3,3,3]}},'elements':elements}
            asset('models/item/live/'+path+'.json',obj)
            asset('items/live/'+path+'.json',{'oversized_in_gui':True,'model':{'type':'minecraft:model',
                'model':'modelcore:item/live/'+path,'tints':[{'type':'minecraft:custom_model_data','index':0,'default':0}]}})
        files[ns+'textures/item/live_'+model+'.png']=png(image)
    with zipfile.ZipFile(out,'w',compression=8) as z:
        for path,b in sorted(files.items()):
            z.writestr(zipfile.ZipInfo(path,(2026,12,31,0,0,0)),b,compress_type=8)
    b=out.read_bytes()
    print(str(out),len(b),hashlib.sha1(b).hexdigest())
if __name__=='__main__':make(Path(sys.argv[1]),Path(sys.argv[2]),'--transition' in sys.argv)
