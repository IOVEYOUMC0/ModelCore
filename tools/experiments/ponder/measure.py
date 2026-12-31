"""Unedited pre-swap buffers. The cyan line and the magenta paint are measured independently."""
from pathlib import Path
from collections import Counter,defaultdict
import bisect
import csv
import json
import math
import sys
import numpy as np
from PIL import Image

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'live_gui'))
from pixels import records
from analyze import read,events,dist


def save(path,value):
    path.write_text(json.dumps(value,ensure_ascii=False,indent=2),'utf8')


def table(path,rows):
    if not rows:
        return
    with path.open('w',newline='',encoding='utf8') as f:
        w=csv.DictWriter(f,fieldnames=list(rows[0]))
        w.writeheader()
        w.writerows(rows)


def pane(im,s):
    h,w=im.shape[:2]
    # Six-row chest. Unlike the previous compact 168x112 capture this uses the entire 184x230 recording.
    return im[h//2-94*s:h//2-4*s,w//2-81*s:w//2+81*s,:3]


def stamp(c,s):
    bits=c[s//2,np.arange(81)*2*s+s,0]>128
    def unpack(a,b):
        return int(bits[a:b]@(1<<np.arange(b-a)))
    if unpack(65,81)==44117:
        return unpack(0,24),unpack(24,33),unpack(33,49)/128,unpack(49,65)/65535
    # Original recordings used a bottom stamp with eight-bit variant IDs.
    bits=c[-(s+1)//2,np.arange(80)*2*s+s,0]>128
    if unpack(64,80)!=44119:
        return None
    return unpack(0,24),unpack(24,32),unpack(32,48)/128,unpack(48,64)/65535


def ring(c,s):
    """Fit the left arc without using any parameter or coordinates from the reference surface."""
    r,g,b=c[:,:81*s].transpose(2,0,1)
    y,x=np.where((r<46)&(g>227)&(b>232))
    if len(x)<6:
        return None
    # Find the circular outline, excluding the flat connecting line exiting on its right.
    use=x<x.min()+5*s
    a=(x[use]+.5)/s
    b=(y[use]+.5)/s
    if len(a)<5:
        return None
    M=np.column_stack((2*a,2*b,np.ones_like(a)))
    u,v,d=np.linalg.lstsq(M,a*a+b*b,rcond=None)[0]
    rad=math.sqrt(max(0,d+u*u+v*v))
    if not 2.6<rad<3.9:
        return None
    return float(u),float(v)


def paint(c,s):
    r,g,b=c[:,:81*s].transpose(2,0,1)
    y,x=np.where((r>242)&(g<22)&(b>175)&(b<212))
    if not len(x):
        return None,0
    return (float((x.mean()+.5)/s),float((y.mean()+.5)/s)),len(x)


class Recording:
    def __init__(self,d):
        self.d=d
        self.results=json.loads((d/'results.json').read_text("utf8"))
        self.logs=events(d)
        self.packet=read(d,"packets.csv")
        self.frames=read(d,"frames.csv") if (d/'frames.csv').exists() else []
        self.init=read(d,"init.csv") if self.frames else []
        self.clock=read(d,"clock.csv") if self.frames else []
        self.marks={x['tag']:x['ns'] for x in self.logs if x['event']=='mark'}
        self.offset=0
        self.bound=None
        if self.clock:
            lo=max(c['server']-c['receive'] for c in self.clock)
            hi=min(c['server']-c['send'] for c in self.clock)
            if hi<lo:
                raise ValueError('Clock samples disagree')
            self.offset=0 if lo<=0<=hi else (hi+lo)//2
            self.bound=max(abs(lo-self.offset),abs(hi-self.offset))/1e6

    def summary(self):
        rows=self.logs
        op=[v for v in self.packet if v["kind"]=="open"]
        data=[v for v in self.packet if v["window"]>0]
        def count(k,direction="out"):
            return sum(v["kind"]==k and v["direction"]==direction for v in data)
        frames=[f for f in self.frames if f['window']]
        pages=[x for x in rows if x['event']=='page']
        inventories=[x for x in rows if x['event']=='inventory']
        r=self.results
        observed=[v['result'] for v in r['steps'] if v['step'].get("menu_traffic")==False]
        out=dict(steps=len(r["steps"]),ok=r["ok"],finished=r["finished"],strict=r["passed"],loaded=r["pack_loaded"],
                warnings=list(r.get("log",{})),environment=r["environment"],opens=len(op),
                full=count('all'),slots=count('slot'),close_server=count('close'),close_client=count('close','in'),
                clicks=count('click','in'),buttons=[v['slot'] for v in rows if v['event']=='button'],
                server_menus=sorted({v['menu'] for v in rows if v['window']>0 and v['event'] in ('input','page','start','button')}),
                screen_counts=dict(Counter(v["event"] for v in self.init)) if frames else None,
                screens=sorted({v['screen'] for v in frames}) if frames else None,
                menus=sorted({v['menu'] for v in frames}) if frames else None,traffic=observed,
                frame_count=len(frames) if frames else None,captures=sum(f['pixels'] for f in frames) if frames else None,
                max_clock_diff_ms=self.bound,pages=len(pages),layout=[e['key'] for e in pages],
                diagnostics=[v for v in rows if v['event'] in ('reference_error','disposed','message','close','leave')],
                inventory=inventories)
        save(self.d/'evidence.json',out)
        print(self.d.name,{k:out[k] for k in ('steps','strict','warnings','opens','full','close_server','close_client','clicks','buttons','screen_counts','frame_count')})
        return out

    def views(self):
        for index,image in records(self.d/'pixels.zlib'):
            f=self.frames[index]
            if f['window']>0:
                s=f['scale']
                yield f,f['ns']+f['read_ns']+self.offset,pane(image,s),s

    def tracking(self):
        refs=[v for v in self.logs if v["event"]=="reference"]
        times=[v["ns"] for v in refs]
        prior=None
        track=[]
        byname=defaultdict(list)
        picks=self.d/'samples'
        picks.mkdir(exist_ok=True)
        ordered=sorted((t,key) for key,t in self.marks.items())
        def segment(ns):
            if not ordered:
                return 'pilot'
            return next((name for t,name in reversed(ordered) if t<=ns),'initial')
        miss=[]
        for f,ns,c,s in self.views():
            label=stamp(c,s)
            if label is None:
                miss.append(f['frame'])
                continue
            word,variant,position,turn=label
            i=bisect.bisect_right(times,ns)-1
            ref=refs[i] if i>=0 else None
            key=segment(ns)
            dot,count=paint(c,s)
            head=ring(c,s)
            error=math.dist(dot,head) if dot is not None and head is not None else None
            part=c[12*s:79*s,:81*s]
            delta=0 if prior is None else int(np.count_nonzero(np.max(np.abs(part.astype('int16')-prior),axis=2)>10))
            prior=part.astype('int16')
            show=position
            cpu=[ref['x'],ref['y']] if ref else None
            entry=dict(frame=f['frame'],ns=ns,part=key,variant=variant,action=word>>22,
                position=show,turn=turn,paint_px=count,x=dot[0] if dot else None,y=dot[1] if dot else None,
                line_x=head[0] if head else None,line_y=head[1] if head else None,error=error,changed=delta,
                cpu_key=ref['key'] if ref else None,cpu_ms=(ns-ref["ns"])/1e6 if ref else None,
                cpu_delta=math.dist(dot,cpu) if dot and cpu else None,cpu_x=cpu[0] if cpu else None,cpu_y=cpu[1] if cpu else None)
            track.append(entry)
            byname[key].append(entry)
            loss=not dot or not head
            if loss or len(byname[key])%12==1 or (word>>22)==3:
                Image.fromarray(c).save(picks/(f"{f['frame']:05}-{key}.png"))
        table(self.d/'tracking.csv',track)

        def stats(group):
            return dict(n=len(group),missing_paint=sum(not v['paint_px'] for v in group),
                        missing_line=sum(v['line_x'] is None for v in group),
                        measured=sum(v['error'] is not None for v in group),
                        error_px=dist([v['error'] for v in group if v['error'] is not None]),
                        cpu_gap_px=dist([v['cpu_delta'] for v in group if v['cpu_delta'] is not None]),
                        cpu_age_ms=dist([v['cpu_ms'] for v in group if v['cpu_ms'] is not None]),
                        motion=sum(v['changed']>50 for v in group))
        out={name:stats(group) for name,group in byname.items()}
        out["all"]=stats(track)
        out['undecoded_frames']=miss
        out['server_sample_cost_ns']=dist([x['cost'] for x in refs])
        out['camera_motion']=stats([e for e in track if e["action"]==3])
        out['static']=stats([e for e in track if e["action"]==0])
        out['motion']=stats([e for e in track if e["action"]>0])
        save(self.d/'errors.json',out)
        print('Undecoded window frames',len(miss),'CPU references',len(refs))
        for name,item in out.items():
            if type(item)==dict and 'n' in item:
                print(name,item['n'],item['missing_paint'],item['missing_line'],item['error_px'],item['cpu_gap_px'])


if __name__=='__main__':
    for name in sys.argv[1:]:
        rec=Recording(Path(name))
        rec.summary()
        if rec.d.name in ('tracking','first') or (rec.d/'track.flag').exists():
            rec.tracking()
