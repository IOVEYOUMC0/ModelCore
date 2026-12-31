"""Launch one managed vanilla client. The optional -javaagent counts lifecycle and reads completed OpenGL pixels."""
import argparse, sys, os, json, shutil, pathlib, subprocess, time, hashlib
from pathlib import Path
root=Path(__file__).resolve().parents[3]
sys.path.insert(0,str(root/'tools'))
from qa_workspace import QA, checked
ap=argparse.ArgumentParser()
ap.add_argument('out',type=Path)
ap.add_argument('name')
ap.add_argument('script',type=Path)
ap.add_argument('--side',default='A',choices=['A','B'])
ap.add_argument('--capture',default='menu',choices=['vanilla','menu','none','motion'])
ap.add_argument('--width',type=int,default=1920)
ap.add_argument('--height',type=int,default=1080)
ap.add_argument('--backend',choices=['opengl','vulkan'],default='opengl')
ap.add_argument('--fps',type=int,default=90)
ap.add_argument('--names-only',action='store_true',help='List artifact names and sizes without copying the binaries')
ap.add_argument('--atlas',action='store_true',help='Record the items texture allocation at first open')
ap.add_argument('--player-pack',type=Path,help='Optional local QA player font pack')
a=ap.parse_args()
if a.backend=='vulkan':
    if a.capture!='vanilla':raise ValueError('Pixel probe is OpenGL only')
    os.environ['VK_LOADER_DRIVERS_SELECT']='igvk64.json'
out=a.out.resolve()
run=out/a.name
assert run.is_relative_to(out) and '..' not in run.parts
run.mkdir(parents=True,exist_ok=False)
server=checked(QA,QA/'server')
live=checked(QA,server/'plugins/LiveGui')
log=checked(QA,server/'console.log')
begin=log.stat().st_size
def instances():return set(live.glob('logs/Audit'+a.side+'-*'))
before=instances()
args=[sys.executable,'-B','-X','utf8',root/'tools/client/run.py','--server',a.side,'--retries','1','--timeout','600',
      '--width',str(a.width),'--height',str(a.height),'--jvm=-Xmx1900m','--jvm=-XX:ActiveProcessorCount=5',
      '--jvm=-Dmodelcore.idleFps='+str(a.fps),'--backend',a.backend,'--script',a.script,'--output',run]
if a.capture!='vanilla':
    args+=['--jvm=-javaagent:'+str(out/'Readback.jar')+'='+str(run),'--jvm=-Dliveqa.capture='+a.capture]
    if a.atlas:args+=['--jvm=-Dliveqa.atlas=true']
if a.player_pack:args+=['--pack',a.player_pack.resolve()]
snap=out/'artifacts'
if not a.names_only:snap.mkdir(exist_ok=True)
ident={}
for file in [live/'live.zip',live.parent/'LiveGui.jar',live.parent/'PressLesson.jar',live.parent/'SceneInspector.jar',
             live.parent/'ModelCore.jar',live.parent/'ModelCore/generated/ModelCore.zip',out/'Readback.jar']:
    if a.names_only:
        ident[str(file.relative_to(root))]=file.stat().st_size
        continue
    digest=hashlib.sha256(file.read_bytes()).hexdigest()
    ident[str(file.relative_to(root))]=digest
    if not (snap/digest).exists():shutil.copyfile(file,snap/digest)
info=dict(viewer_alias='Audit'+a.side,run_id=a.name,capture=a.capture)
info['artifact_bytes' if a.names_only else 'hashes']=ident
(run/'identity.json').write_text(json.dumps(info,indent=2),'utf8')
with (run/'execution.log').open('wb') as f:rc=subprocess.call(args,stdout=f,stderr=subprocess.STDOUT)
time.sleep(.8)
with log.open('rb') as f:
    f.seek(begin)
    (run/'server.log').write_bytes(f.read())
after=instances()-before
if len(after)==1:
    for f in next(iter(after)).glob('*'):shutil.copy2(f,run/f.name)
if (run/'results.json').exists():
    r=json.loads((run/'results.json').read_text('utf8'))
    print(a.name,rc,'steps',len(r['steps']),'first error',str(r.get('error',''))[:330],'log',list(r.get('log',{})),flush=True)
else:print((run/'execution.log').read_text('utf8','replace')[-750:])
sys.exit(rc)
