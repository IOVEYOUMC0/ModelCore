"""Two existing QA profiles, one loopback server, a new evidence subfolder."""
import sys,subprocess,time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
runner=Path(__file__).with_name('run.py')
d=Path(sys.argv[1])
label=sys.argv[2]
if (d/label).exists():raise FileExistsError(label)
def run(side):
    if side=='B':time.sleep(4)
    extra=['--backend','vulkan','--capture','vanilla'] if side=='B' and '--alternate' in sys.argv else []
    if '--names-only' in sys.argv:extra.append('--names-only')
    return subprocess.call([sys.executable,'-B',runner,d,label+'/'+side,d/'cases'/(side+'.json'),'--side',side,'--fps','60',*extra])
with ThreadPoolExecutor(2) as pool:
    sys.exit(max(pool.map(run,['A','B'])))
