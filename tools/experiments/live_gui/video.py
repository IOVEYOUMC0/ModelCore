"""Make a silent, time-aligned review copy of the complete session from actual OpenGL samples."""
import sys,subprocess,bisect,csv,json,shutil
from pathlib import Path
from pixels import records
d=Path(sys.argv[1])
ffmpeg=sys.argv[2] if len(sys.argv)>2 else shutil.which('ffmpeg')
out=d/'menu.mp4'
if out.exists():raise FileExistsError(out)
frames=list(csv.DictReader((d/'frames.csv').open()))
times=[int(f['ns'])+int(f['read_ns']) for f in frames]
active=[int(f['frame']) for f in frames if int(f['window'])!=0]
a=max(times[0],times[active[0]]-500000000)
b=min(times[-1],times[active[-1]]+500000000)
fps=60
encoder=None
last=None
num=0
links=[]
for i,im in records(d/'pixels.zlib'):
    stamp=times[i]
    if stamp<a:
        last=(i,im)
        continue
    if not encoder:
        h,w=im.shape[:2]
        encoder=subprocess.Popen([ffmpeg,'-nostdin','-loglevel','error','-f','rawvideo','-s',f'{w}x{h}',
            '-pix_fmt','rgb24','-r',str(fps),'-i','-','-an','-vcodec','libx264','-preset','veryfast','-crf','15',
            '-threads','2','-pix_fmt','yuv420p','-movflags','+faststart','-n',out],stdin=subprocess.PIPE)
    if last is None:last=(i,im)
    while a+num*10**9//fps<min(stamp,b):
        links.append((num,last[0]))
        encoder.stdin.write(last[1].tobytes())
        num+=1
    last=(i,im)
    if stamp>=b:break
encoder.stdin.close()
assert encoder.wait()==0
with (d/'video-frames.csv').open('w',newline='') as f:
    c=csv.writer(f)
    c.writerow(['video_frame','source_frame'])
    c.writerows(links)
print(out,num,num/fps,out.stat().st_size,flush=True)
