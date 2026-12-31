"""Cross-check processed experiments. Leaves all raw data and first results in place."""
import csv, json, math, sys
from pathlib import Path
from collections import Counter, defaultdict
from itertools import groupby
from analyze import read, events, dist
def analyze_transitions(folder):
    meta=json.loads((folder/'summary.json').read_text())
    corr=meta['clock']['correction']
    logs=events(folder)
    frames=read(folder,'visible.csv')
    packets=read(folder,'packets.csv')
    rows=[]
    updates=[e for e in logs if e['event']=='update']
    commands={(e['window'],e['seq']):e for e in logs if e['event']=='transition'}
    frame_groups=defaultdict(list)
    for f in frames:frame_groups[f['window'],f['state']].append(f)
    slot_groups={(p['window'],p['state']):p for p in packets if p['kind']=='slot' and p['slot']==20}
    for step,u in enumerate(updates):
        msg=commands.get((u['window'],u['seq']))
        if msg is None:continue
        # For these modes the only writes are successive real slot 20 changes.
        key=(u['window'],u['state']+1)
        pkt=slot_groups.get(key)
        limit=updates[step+1]['begin'] if step+1<len(updates) else math.inf
        group=[v for v in frame_groups[key] if v['mode']==12+int(msg['scale']) and v['ns']+corr>=u['begin']]
        moving=[v for v in group if v['changed']>50]
        def coord(row):
            return round(.5+((row['word']>>10)&127)/100.,3) if msg['scale'] else round(360*(row['word']&1023)/1024,4)
        def timing(v):return round((v['ns']+corr-u['input'])*1e-6,4) if v else None
        end=[v for v in group if v['word']>>17==127]
        stable=[]
        for sample in reversed(group):
            if sample['body_crc']!=group[-1]['body_crc']:break
            stable.append(sample)
        previous=frame_groups[key[0],key[1]-1]
        first=group[0] if group else None
        last=group[-1] if group else None
        val=coord(previous[-1]) if previous and previous[-1]['word']>=0 else None
        ticks=[coord(v) for v in group]
        delta=[b-a if msg['scale'] else (b-a+180)%360-180 for a,b in zip(ticks,ticks[1:])]
        rows.append(dict(run=folder.name,viewer=u['viewer'],mode=u['mode'],window=u['window'],gen=u['gen'],seq=u['seq'],
            game=u['game'],tick=u['tick'],server_t=u['t'],start=msg['from'],target=msg['to'],duration_ms=msg['duration']*50,
            input_ns=u['input'],applied_ns=u['end'],packet_ns=pkt['ns'] if pkt else '',
            first_frame=first['frame'] if first else None,first_change_frame=moving[0]['frame'] if moving else None,
            final_frame=stable[-1]['frame'] if end and stable else None,first_update_ms=timing(first),first_motion_ms=timing(moving[0]) if moving else None,
            stable_ms=timing(stable[-1]) if end and stable else None,complete_ms=timing(end[0]) if end else None,
            before=val,first=coord(first) if first else None,last=coord(last) if last else None,
            shown=len(group),changes=len(moving),signed_path=round(sum(delta),4),path=round(sum(map(abs,delta)),4),
            changed_before_next=sum(1 for v in moving if v['ns']+corr<limit)))
    if not rows:
        return {'segments':0,'status':'no transition captured'}
    with (folder/'transitions.csv').open('w',newline='',encoding='utf8') as out:
        w=csv.DictWriter(out,fieldnames=list(rows[0]))
        w.writeheader();w.writerows(rows)
    counts={}
    for label,group in groupby(rows,key=lambda v:v['mode']):
        g=list(group)
        counts[label]={'segments':len(g),'packets':sum(bool(v['packet_ns']) for v in g),'sampled':sum(bool(v['shown']) for v in g),
                       'complete':sum(v['complete_ms']!=None for v in g),'first_motion_ms':dist([v['first_motion_ms'] for v in g if v['first_motion_ms']!=None]),
                       'arrivals_ms':[v['complete_ms'] for v in g] if len(g)<15 else [],
                       'before_next':sum(bool(v['changed_before_next']) for v in g)}
    return counts
def review(base):
    totals={}
    for case in ['transition','lowfps','smooth','sample60','D2/overlap','D2/wrap','D2/wrap96']:
        folder=base/case
        if (folder/'summary.json').exists():totals[case]=analyze_transitions(folder)
    timings=read(base/'latency','links.csv')
    assert len(timings)==100 and all(r['packet_ns'] and r['visible_ns'] for r in timings)
    totals['latency']={k:dist([float(v[k]) for v in timings]) for k in ('input_ms','render_ms','total_ms','angle_error','zoom_error_pct')}
    times=read(base/'clock','visible.csv')
    marks=[v for v in events(base/'clock') if v['event'] in ('mark','close')]
    intervals={}
    for m1,m2 in zip(marks,marks[1:]):
        block=[v for v in times if m1['ns']<=v['ns']<m2['ns']]
        held=max([list(g) for _,g in groupby(block,key=lambda v:v['level'])],key=len)
        intervals[m1['tag']]=dict(levels=len(set(v['level'] for v in block)),frames=len(block),
                max_held_ms=round((held[-1]['ns']-held[0]['ns'])*1e-6,2))
    totals['clock']=intervals
    for case in ['script','clicks']:
        logs=events(base/case)
        inputs=[v['slot'] for v in logs if v['event']=='input' and v['valid']]
        buttons=[v['slot'] for v in logs if v['event']=='button']
        assert inputs==buttons
        updates=[v for v in logs if v['event']=='update']
        groups=[list(g) for _,g in groupby(updates,key=lambda v:v['tick'])]
        effective=[g[-1] for g in groups]
        unchanged=sum(a['model']==b['model'] and a['data']==b['data'] for a,b in zip(effective,effective[1:]))
        totals[case]=dict(actions=len(buttons),total=len(updates),same_tick=len(updates)-len(effective),repeat=unchanged,
                          final=[effective[-1][k] for k in ('model','yaw','zoom','phase')])
    return totals
if __name__=='__main__':
    root=Path(sys.argv[1])
    (root/'review.json').write_text(json.dumps(review(root),indent=2),'utf8')
