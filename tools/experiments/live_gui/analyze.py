"""Conservative latency at pre-swap readback, separate from simulation timings and display refresh."""
import bisect,csv,json,math,sys,zlib
from collections import Counter
from pathlib import Path
import numpy as np
from pixels import records,roi,header
from PIL import Image
def read(d,file):
    def val(t):
        try:return int(t)
        except ValueError:return t
    return [{k:val(v) for k,v in row.items()} for row in csv.DictReader((d/file).open('r',encoding='utf8'))]
def events(d):return [json.loads(s) for s in (d/'events.jsonl').read_text('utf8').splitlines()]
def dist(a):
    return {} if not len(a) else dict(zip(('p50','p95','p99','max'),np.percentile(a,[50,95,99,100]).round(5).tolist()))
def visual(d,frames):
    cache=d/'visible.csv'
    if cache.exists():return read(d,cache.name)
    images=d/'keyframes'
    images.mkdir(exist_ok=True)
    previous=None
    seq=None
    with (d/'visual.tmp').open('w',encoding='utf8',newline='') as stream:
        out=csv.writer(stream)
        out.writerow('frame,ns,window,state,mode,word,body_crc,changed,level,green,blue,pip,scale'.split(','))
        for index,im in records(d/'pixels.zlib'):
            f=frames[index]
            if f['window']==0:continue
            s=f['scale']
            crop=roi(im,s)
            mode,word=header(crop,s)
            crop=crop[:,:,:3]
            inside=crop[crop.shape[0]-87*s:-s,s:-s]
            # Omit parameter strip, border, hands, pointer, labels, button row and world.
            crc=zlib.crc32(inside.copy())
            delta=-1
            if previous is not None and previous[0].shape==inside.shape:
                delta=0 if previous[1]==crc else int(np.count_nonzero(np.max(np.abs(previous[0]-inside.astype('int16')),axis=2)>10))
            previous=(inside.astype('int16'),crc) if delta!=0 or previous is None else previous
            r,g,b=map(int,crop[10*s,10*s])
            out.writerow([index,f['ns']+f['read_ns'],f['window'],f['state'],mode,word,crc,delta,r,g,b,f['pip'],s])
            if seq!=(f['window'],f['state'],mode,word) and (d.name not in ('motion','cost') or f['state']%40==2):
                Image.fromarray(crop).save(images/f'{index}.png')
            seq=(f['window'],f['state'],mode,word)
    (d/'visual.tmp').replace(cache)
    return read(d,cache.name)
def analyze(d):
    packets=read(d,'packets.csv')
    journal=events(d)
    frames=read(d,'frames.csv') if (d/'frames.csv').exists() else []
    ini=read(d,'init.csv') if (d/'init.csv').exists() else []
    pixels=visual(d,frames) if (d/'pixels.zlib').exists() else []
    clock=read(d,'clock.csv') if (d/'clock.csv').exists() else []
    out={'run_id':d.name,'viewer_alias':journal[0]['viewer'],'file':journal[0].get('file','live.zip'),'windows':[]}
    corr=0
    if clock:
        # If all intervals contain zero, the two JVMs agree within this measured bound.
        lo=max(c['server']-c['receive'] for c in clock)
        hi=min(c['server']-c['send'] for c in clock)
        corr=0 if lo<=0<=hi else (hi+lo)//2
        out['clock']=dict(lower_ns=lo,upper_ns=hi,correction=corr,uncertainty_ms=max(abs(lo-corr),abs(hi-corr))/1e6)
        if hi<lo:raise ValueError('no intersection in clock estimates')
    groups=[]
    active=[]
    for p in packets:
        if not active and p['kind']!='open':continue
        active.append(p)
        if p['kind']=='close':
            groups.append(active);active=[]
    if active:groups.append(active)
    links=[]
    for gi,group in enumerate(groups):
        first=group[0]
        start=first['ns']
        end=group[-1]['ns']
        duration=(end-start)/1e9
        perf=[f for f in frames if start<=f['ns']+corr<end and f['window']>0]
        shown=[f for f in pixels if start<=f['ns']+corr<end]
        init=[f for f in ini if start<=f['ns']+corr<end]
        logs=[r for r in journal if start<=r['ns']<end]
        updates=[r for r in logs if r['event']=='update']
        updates=[r for r in updates if 'begin' in r]
        sent=[p for p in group if p['kind'] in ('slot','all') and p['window']>0]
        m=next((r['mode'] for r in journal if r['event']=='start' and r['window']==first['window'] and start-100000000<=r['ns']<end),'-')
        item=dict(index=gi+1,mode=m,duration=round(duration,4),
            open=sum(p['kind']=='open' for p in group),close=[p['direction'] for p in group if p['kind']=='close'],
            all=sum(p['kind']=='all' for p in sent),slots=sum(p['kind']=='slot' for p in sent),
            clicks=sum(p['kind']=='click' for p in group),wire_s2c=group[-1]['tx']-first['tx'],wire_c2s=group[-1]['rx']-first['rx'],
            window_ids=[p['window'] for p in group if p['kind']=='open'],
            servers=len(set(r['menu'] for r in logs if r['window']>0)),init=dict(Counter(f['event'] for f in init)),
            screen=len(set(r['screen'] for r in perf)),menu=len(set(r['menu'] for r in perf)),
            frames=len(perf),updates=len(updates),render_us=dist([r['cost']/1000 for r in updates]))
        item['s2c_Bps']=round(item['wire_s2c']/duration,1)
        item['c2s_Bps']=round(item['wire_c2s']/duration,1)
        if perf:
            times=np.array([p['ns']+p['read_ns'] for p in perf],dtype=np.int64)
            item['frame_ms']=dist(np.diff(times)*1e-6)
            item['read_ms']=dist([p['read_ns']*1e-6 for p in perf])
            item['fps']=round((len(times)-1)*1e9/(times[-1]-times[0]),2) if len(times)>1 else None
            item['scale']=sorted(set(p['scale'] for p in perf))
            item['draws']=perf[-1]['pip']-perf[0]['pip']+1 if perf[-1]['pip'] else 0
        if shown:
            item['unique_body']=len(set(p['body_crc'] for p in shown))
            item['visual_changes']=sum(p['changed']>50 for p in shown[1:])
            item['modes']=dict(Counter(p['mode'] for p in shown))
            if m in ('probe','full'):
                item['levels']={str(i):len(set(p['level'] for p in shown if p['state']==i)) for i in range(1,13)}
                item['probe']=[dict(state=p['state'],rgb=[p['level'],p['green'],p['blue']]) for j,p in enumerate(shown) if not j or p['state']!=shown[j-1]['state']]
            if m in ('motion','oldturn','interpolated','keys','overlap','idle') and duration>=30:
                anchor=updates[0]['begin'] if updates else start+1000000000
                changes=[r['ns']+corr for r in shown if r['ns']+corr>=anchor and r['ns']+corr<anchor+30000000000 and r['changed']>50]
                item['visible_hz']=round(len(changes)/30,2)
                item['by_second']=[sum(1 for v in changes if k<=(v-anchor)/1e9<k+1) for k in range(30)]
                item['visible_spacing_ms']=dist(np.diff(changes)/1e6)
            # Pair each frame with the most recent matching state, never a future change after the next input.
            image_times=[r['ns']+corr for r in shown]
            for j,u in enumerate(updates):
                if u['model'] not in ('rover','outline','isolate','fox','press','forward','reverse'):continue
                target=['','rover','outline','isolate','fox','press','forward','reverse'].index(u['model'])
                stop=updates[j+1]['begin'] if j+1<len(updates) else end
                ix=bisect.bisect_left(image_times,u['begin'])
                iy=bisect.bisect_left(image_times,stop)
                matches=[v for v in shown[ix:iy] if v['mode']==target and v['word']==u['data']]
                earliest=next((v for v in matches if v['changed']>50),None)
                packet=next((v for v in sent if v['ns']>=u['begin'] and v['ns']<stop and (v['slot']==20 or v['kind']=='all')),None)
                if matches:
                    word=matches[0]['word']
                    yaw=360*(word&1023)/1024
                    zoom=.5+((word>>10)&127)*.01
                    yawerr=abs((yaw-u['yaw']+180)%360-180)
                    zoomerr=abs(zoom/u['zoom']-1)*100
                else:yawerr=zoomerr=None
                links.append(dict(run=d.name,viewer=u['viewer'],group=gi+1,seq=u['seq'],tick=u['tick'],t=u['t'],window=u['window'],
                    model=u['model'],data=u['data'],yaw=u['yaw'],zoom=u['zoom'],phase=u['phase'],start_ns=u['input'],applied_ns=u['end'],
                    packet_ns=packet['ns'] if packet else '',visible_ns=earliest['ns']+corr if earliest else '',
                    first_frame=earliest['frame'] if earliest else '',last_frame=matches[-1]['frame'] if matches else '',
                    changed=earliest['changed'] if earliest else 0,angle_error=yawerr,zoom_error_pct=zoomerr,
                    input_ms=(u['end']-u['input'])/1e6,render_ms=(earliest['ns']+corr-u['end'])/1e6 if earliest else None,
                    total_ms=(earliest['ns']+corr-u['input'])/1e6 if earliest else None))
            paired=[x for x in links if x['group']==gi+1 and x['total_ms']!=None]
            item['matched_changes']=len(paired)
            if paired:
                item['timing']={key:dist([x[key] for x in paired]) for key in ('angle_error','zoom_error_pct','input_ms','render_ms','total_ms')}
        out['windows'].append(item)
        print(d.name,gi+1,m,item['open'],item['slots'],item['all'],item['init'],item.get('fps'),item.get('visible_hz'),item.get('matched_changes'),flush=True)
    out['inventory']=[{k:e[k] for k in ('bag','cursor','drops','active','pending','style','listeners','tasks')} for e in journal if e['event']=='inventory']
    out['cleanup_us']=dist([e['cleanup_ns']/1e3 for e in journal if e['event']=='close' and e['owned']])
    if links:
        with (d/'links.csv').open('w',newline='',encoding='utf8') as f:
            w=csv.DictWriter(f,fieldnames=list(links[0]));w.writeheader();w.writerows(links)
    (d/'summary.json').write_text(json.dumps(out,indent=2),'utf8')
if __name__=='__main__':
    for case in sys.argv[1:]:analyze(Path(case))
