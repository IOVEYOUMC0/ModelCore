"""Measure opt-in rover menu effects. Requires the same local runtime as menu_gpu.py."""
import argparse
import io
import json
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw
import gl

def run(directory, work):
    work.mkdir(exist_ok=True, parents=True)
    pack = gl.Pack(directory / 'ModelCore.zip')
    row = next(x for x in json.loads((directory / 'models-report.json').read_bytes()) if x['id'] == 'trail_rover')
    masks = {x[2]: x[4] for x in row['component_nodes']}
    door = masks['door_l'] & 2047
    wheel = sum(v & 2047 for x,v in masks.items() if x.startswith('wheel_'))
    sprite = Image.open(io.BytesIO(pack.bytes('assets/modelcore/textures/item/trail_rover.png')))
    atlas = Image.new('RGBA',(1024,1024))
    atlas.paste(sprite,(0,0))
    atlas.save(work / 'atlas.png')
    Image.new('RGBA',(16,16),(255,)*4).save(work / 'white.png')
    uv = (0,0,sprite.width/1024,sprite.height/1024)
    program = pack.program('text',('IS_GUI',))
    count = pack.program('text',('IS_GUI',),True)
    # Same scenes and coverage. Counters are read back separately from timed draws.
    traces = count[1].replace('labFetches++;return texelFetch','return texelFetch').replace(
        'vec3 o=start,d=ray,grid,from;', 'labFetches++;vec3 o=start,d=ray,grid,from;')
    programs = {'normal':program,'reads':count,'traces':(count[0],traces)}
    jobs=[]
    clip = next(i for i,x in enumerate(row['animations']) if x['name']=='door_left')
    styles={'off':(0,0),'tint':(1,door),'outline':(4,door),'two':(5,door),'isolate':(3,door),
            'wheels':(1,wheel),'dim':(2,door),'explode':(6,door),'all':(4,2047),'interior':(3,masks['interior'] & 2047)}
    def draw(name,mode,mask,yaw,pose,scale,shader='normal',repeat=1,zoom=1):
        # Match MenuRenderer.selection, pitch 20 degrees. Use an ordinary tag as the control.
        bits=mask|(mode<<12)|(clip<<16)|(yaw<<20)|(2<<25)|(zoom<<27)|(pose<<29)
        tag=0xe00000|(bits>>10)
        advance=1+2*(bits&1023)
        if mode==0:
            tag=(0xdc0000 if pose else 0x400000)|clip|(yaw<<5)|(10<<10)|((6+2*zoom)<<14)
            advance=1+2046*(pose==3) if pose else 0
        points=gl.quad(advance/2048,-1,8,8,uv,[(tag>>n&255)/255 for n in (16,8,0)]+[1])
        cmd=gl.draw(shader,points,{'Sampler0':'atlas','Sampler2':'white'},gl.gui_blocks(90,90,.37))
        jobs.append(dict(name=name,width=90*scale,height=90*scale,draws=[cmd],repeat=repeat))
    for yaw in (20,26):
        for name,(mode,mask) in styles.items():
            draw(f'{name}_{yaw}',mode,mask,yaw,3 if yaw==20 else 1,3)
        for scale in (1,2,4):
            for name in ('off','outline','tint'):
                draw(f'{name}_{yaw}_{scale}',*styles[name],yaw,1,scale,zoom=0 if scale==2 else 2)
    for n in range(3):
        for name in ('off','tint','outline','two'):
            draw(f'{name}_time_{n}',*styles[name],26,1,3,repeat=40)
    for shader in ('reads','traces'):
        for name in ('off','tint','outline','two'):
            draw(name+'_'+shader,*styles[name],26,1,3,shader=shader)
    results, images,_=gl.run(programs,{'atlas':work/'atlas.png','white':work/'white.png'},jobs,work/'gl')
    report={'renderer':results['renderer'],'version':results['version'],'samples_per_round':30,'warmup':10,'rows':{}}
    dec=lambda a: int(a[...,0].astype(np.int64).sum()+256*a[...,1].astype(np.int64).sum())
    for name in ('off','tint','outline','two'):
        times=[results['ns'][f'{name}_time_{i}'][10:]/1000 for i in range(3)]
        report['rows'][name]=dict(us=[np.percentile(t,[50,95,99,100]).round(2).tolist() for t in times],
            reads=dec(images[name+'_reads']),traces=dec(images[name+'_traces']))
    sheet=Image.new('RGB',(4*270,4*292),'#19212C')
    pen=ImageDraw.Draw(sheet)
    for i,name in enumerate(['off','tint','outline','wheels','dim','isolate','explode','interior']):
        for j,yaw in enumerate([20,26]):
            x,y=(i%4)*270,(i//4+j*2)*292
            img=Image.fromarray(images[f'{name}_{yaw}'])
            sheet.paste(img,(x,y),img)
            pen.text((x+12,y+270),f'{name}   {yaw*11.25:g} deg   '+('open' if yaw==20 else 'closed'),fill='white')
    sheet.save(work/'comparison.png')
    report['changed']={k:int(np.count_nonzero(np.any(v!=images['off_'+k.split('_',1)[1]],axis=2)))
                       for k,v in images.items() if k.split('_',1)[0] in styles and '_time_' not in k
                       and not k.endswith(('_traces','_reads'))}
    (work/'report.json').write_text(json.dumps(report,indent=2))
    print(json.dumps(report))
    for mode in ('tint','wheels','outline','isolate','dim','explode'):
        assert any(report['changed'][f'{mode}_{y}'] for y in (20,26)), mode
    for k,v in images.items():
        if k.startswith(('tint_','outline_','wheels_','dim_')) and not k.endswith(('_traces','_reads')) and '_time_' not in k:
            np.testing.assert_array_equal(v[...,3],images['off_'+k.split('_',1)[1]][...,3])
    assert report['rows']['tint']['traces']==report['rows']['off']['traces']
    assert report['rows']['outline']['traces']>report['rows']['off']['traces']

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('pack_directory',type=Path)
    parser.add_argument('output',type=Path)
    args=parser.parse_args()
    run(args.pack_directory,args.output)
