"""Local experiments only. Requires the managed Paper and vanilla 26.3 runtime classes, plus Java 25."""
import argparse,os,subprocess,zipfile
from pathlib import Path
here=Path(__file__).resolve().parent
root=here.parents[2]
parser=argparse.ArgumentParser()
parser.add_argument('out',type=Path)
parser.add_argument('--client-classpath',type=Path,default=root/'qa/client/classes/classpath.arg')
parser.add_argument('--lesson',action='store_true',help='Build the separate teaching prototype')
args=parser.parse_args()
o=args.out.resolve()
o.mkdir(exist_ok=True,parents=True)
javac=Path(os.environ['JAVA_HOME'])/'bin/javac'
def build(side,files,cp,resource,contents):
    classes=o/side
    classes.mkdir(exist_ok=True)
    sources=[here/(f+'.java') for f in files]
    if side=='LiveGui' and args.lesson:
        sources.extend(sorted((here.parent/'ponder').glob('*.java')))
        files=[f.stem for f in sources]
        contents=contents.replace('liveqa.LiveGui','liveqa.LessonPlugin')+'softdepend: [PlaceholderAPI]\n'
    subprocess.run([javac,'-proc:none','-d',classes,'-encoding','UTF-8','@'+str(cp),*sources],check=True)
    with zipfile.ZipFile(o/(side+'.jar'),'w',compression=8) as z:
        z.writestr(resource,contents)
        for f in sorted(classes.rglob('*.class')):
            if f.stem.split('$')[0] in files:z.write(f,f.relative_to(classes).as_posix())
cp=o/'server.args'
libs=[root/'api/build/libs/ModelCore-API.jar',*sorted((root/'qa/server/runtime/26.3').glob('*.jar'))]
cp.write_text('-cp "'+os.pathsep.join(p.as_posix() for p in libs)+'"','utf8')
build('LiveGui',['LiveGui','Meter'],cp,'plugin.yml',"""name: LiveGui
version: '1'
main: liveqa.LiveGui
api-version: '26.3'
depend: [ModelCore]
commands:
  liveqa:
    permission: liveqa.use
permissions:
  liveqa.use:
    default: op
""")
build('Readback',['Probe','Observe'],args.client_classpath,'META-INF/MANIFEST.MF',
      'Manifest-Version: 1.0\r\nPremain-Class: liveqa.Probe\r\n\r\n')
