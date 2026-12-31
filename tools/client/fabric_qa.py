"""Opt-in compatibility driver for the existing 26.3 QA clients.

Use the matching locally installed Fabric runtime and explicitly selected local mod JARs.
No loader, mod or shader pack is downloaded, and none is linked by ModelCore.
"""
import contextlib
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

from qa_workspace import QA, checked, validate_tree

HERE = Path(__file__).resolve().parent


def inspect_mods(paths):
    found = {}
    for path in paths:
        with zipfile.ZipFile(path) as z:
            entry = z.getinfo("fabric.mod.json")
            if entry.file_size > 1024 * 1024:
                raise ValueError(f"Unexpected metadata size in {path.name}")
            info = json.loads(z.read(entry))
        name = info["id"]
        if name not in ("sodium", "iris", "fabric-api") or name in found:
            raise ValueError(f"Expected one of each selected QA mod, got {name}")
        with path.open("rb") as stream:
            found[name] = dict(version=info['version'], file=path.name, sha256=hashlib.file_digest(stream, "sha256").hexdigest())
    if 'sodium' not in found:
        raise ValueError('Select the matching Sodium and Fabric API jars for the compatibility driver')
    return found


def compile_driver(args, runtime, work):
    """Keep the game-facing driver identical to vanilla, except for the loader entry point."""
    src = (HERE / "Bench.java").read_text("utf8")
    guard = src[src.index("    private static final class Aside"):src.index("    /** The client locks")]
    launch = "import java.nio.charset.StandardCharsets;\nimport java.util.Set;\npublic class AsideLaunch {\n" + guard + """
    public static void main(String[] args) throws Throwable {
        long driver=Long.getLong("modelcore.driver");
        boolean hide=System.getProperty("os.name").startsWith("Windows") && !Boolean.getBoolean("modelcore.visible");
        Aside aside=hide?new Aside():null;
        if(hide) aside.hook();
        Thread guard=new Thread(()->{
            try {
                while(ProcessHandle.of(driver).map(ProcessHandle::isAlive).orElse(false)) {
                    for(int i=0;i<100;i++) {
                        if(hide) aside.keep();
                        Thread.sleep(2);
                    }
                }
                Runtime.getRuntime().halt(98);
            } catch(Throwable bad) {
                bad.printStackTrace();
                Runtime.getRuntime().halt(97);
            }
        },"qa-window");
        guard.setDaemon(true);
        guard.start();
        net.fabricmc.loader.impl.launch.knot.KnotClient.main(args);
    }
}
"""
    src = 'package lab.qa;\n' + src.replace('public final class Bench {',
        'public final class Bench implements net.fabricmc.api.ClientModInitializer {')
    src = src[:src.index("    public static void main(")] + """
    public void onInitializeClient() {
        out=Path.of(System.getProperty("modelcore.results"));
        daemon("qa-unfocus",()->{while(true){unfocus(); Thread.sleep(2);}});
        daemon("qa-script",()->drive(JsonParser.parseString(Files.readString(out.resolve("steps.json"))).getAsJsonObject()));
    }
""" + src[src.index("    interface Job"):]
    (work/'AsideLaunch.java').write_text(launch, 'utf8')
    (work/'Bench.java').write_text(src, 'utf8')
    cp = work/'classpath.arg'
    cp.write_text('-cp "' + runtime['original_classpath'].replace('\\', '/') + '"', 'utf8')
    javac = os.environ.get('MODELCORE_JAVAC', args.java.with_name('javac.exe' if os.name == 'nt' else 'javac'))
    for name, destination in [('AsideLaunch', 'launcher'), ('Bench', 'mod')]:
        subprocess.run([javac, '-proc:none', '-encoding', 'UTF-8', '-d', work/destination, '@'+str(cp),
                        work/(name+'.java')], check=True, timeout=120)
    with zipfile.ZipFile(work/'qa-driver.jar','x') as z:
        z.writestr('fabric.mod.json', json.dumps(dict(schemaVersion=1, id="modelcore_field_qa", version="1.0.0",
                   environment="client", entrypoints=dict(client=["lab.qa.Bench"]))))
        for p in (work/'mod').rglob('*.class'):
            z.write(p,p.relative_to(work/'mod').as_posix())


@contextlib.contextmanager
def prepared(args, runtime, version):
    if not args.server or version['id'] != '26.3' or 'fabric-loader-' not in runtime['original_classpath']:
        raise ValueError('The optional driver needs --server and a 26.3 Fabric classpath in MODELCORE_RUNTIME')
    paths = [path.resolve(strict=True) for path in args.qa_mod]
    info = inspect_mods(paths)
    shader = args.qa_shader
    if shader and ('iris' not in info or not shader.is_file() or shader.suffix.lower() != '.zip'
                   or not shader.name.isascii() or any(ch in shader.name for ch in '\r\n\\')):
        raise ValueError('Select a local shader ZIP with an ASCII filename and an Iris jar')
    work = args.output/'fabric'
    work.mkdir()
    compile_driver(args,runtime,work)
    game = checked(QA,args.profile/'game')
    # Existing config, mods and packs may belong to the operator. Refuse to mix or overwrite them.
    for name in ('mods','config','shaderpacks'):
        if checked(QA,game/name).exists():
            raise ValueError(f"Shared client already has {name}, leave it untouched")
    created = []
    try:
        for name in ('mods','config','shaderpacks'):
            checked(QA,game/name).mkdir()
            created.append(name)
        config = game/'config/iris.properties'
        if 'iris' in info:
            config.write_text('disableUpdateMessage=true\nmaxShadowRenderDistance=32\n'
                              + ('enableShaders=true\nshaderPack='+shader.name+'\n' if shader else 'enableShaders=false\n'), 'ascii')
        if shader:
            shutil.copyfile(shader,game/'shaderpacks'/shader.name)
        for jar in [*paths,work/'qa-driver.jar']:
            shutil.copyfile(jar,game/'mods'/jar.name)
        (work/'selected.json').write_text(json.dumps(dict(mods=info,shader=shader.name if shader else ''),indent=2),'utf8')
        yield
    finally:
        # Preserve everything the run produced. Never remove a pre-existing profile directory.
        for name in created:
            folder = checked(QA,game/name)
            validate_tree(folder)
            if (work/name).exists():
                raise FileExistsError(work/name)
            folder.rename(work/name)
