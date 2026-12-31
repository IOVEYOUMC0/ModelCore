"""Compile a separate expansion in an isolated output directory. Never copies the PAPI dependency."""
from pathlib import Path
import os
import sys
import subprocess
import zipfile

here=Path(__file__).resolve().parent
api=Path(sys.argv[1]).resolve()
out=Path(sys.argv[2]).resolve()
directory=out/'classes'
directory.mkdir(exist_ok=True,parents=True)
cp=os.pathsep.join([str(api),str(here.parents[3]/'qa/server/runtime/26.3/*')])
subprocess.run([Path(os.environ['JAVA_HOME'])/'bin/javac','-proc:none','-encoding','UTF-8','-cp',cp,
                '-d',directory,here/'MeterExpansion.java'],check=True)
with zipfile.ZipFile(out/'MeterExpansion.jar','w',8) as jar:
    jar.writestr('plugin.yml',"""name: MeterExpansion
version: '1'
main: lessonprobe.MeterExpansion
api-version: '26.3'
depend: [PlaceholderAPI]
""")
    for file in (directory/'lessonprobe').glob('MeterExpansion*.class'):
        jar.write(file,file.relative_to(directory).as_posix())
print(out/'MeterExpansion.jar')
