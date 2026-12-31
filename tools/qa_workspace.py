"""One managed QA server, one reusable client per concurrent viewer. No production paths."""
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import socket
import stat
import uuid

ROOT = Path(__file__).resolve().parents[1]
QA = ROOT / "qa"
HOST, PORT, PACK_PORT = "127.0.0.1", 29731, 29732
LEVEL = "qa_world"
VERSIONS = ("26.3", "26.2", "26.4", "1.21.11")
PACK_FILES = ("build.json", "ModelCore.zip", "ModelCore-module.zip", "models.tsv", "models-report.json")
MANAGED = ".modelcore-qa"
PROPERTIES = {
    "server-ip": HOST, "server-port": str(PORT), "level-name": LEVEL,
    "white-list": "true", "enforce-whitelist": "true", "online-mode": "false",
    "enable-query": "false", "enable-rcon": "false", "management-server-enabled": "false",
}


def checked(root, path):
    """Reject links (including Windows junctions) on every existing path component."""
    root, path = Path(root).absolute(), Path(path).absolute()
    if not path.is_relative_to(root) or ".." in path.parts:
        raise ValueError(f"Outside QA area: {path}")
    p = root
    for part in ("", *path.relative_to(root).parts):
        p = p / part
        try:
            st = p.lstat()
        except FileNotFoundError:
            continue
        if stat.S_ISLNK(st.st_mode) or getattr(st, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
            raise ValueError(f"Linked QA path: {p}")
    if not path.resolve().is_relative_to(root.resolve()):
        raise ValueError(f"Outside QA area: {path}")
    return path


def require_managed(folder):
    marker = checked(QA, folder / MANAGED)
    if not marker.is_file() or marker.read_text("utf8") != folder.name + "/1\n":
        raise ValueError(f"Not a managed ModelCore QA folder: {folder}")


def ensure_managed(name):
    if name not in ("server", "client", "client-b"):
        raise ValueError("Unknown QA role")
    folder = checked(QA, QA / name)
    folder.mkdir(parents=True, exist_ok=True)
    marker = checked(QA, folder / MANAGED)
    if not any(folder.iterdir()):
        with marker.open("x", encoding="utf8") as out:
            out.write(name + "/1\n")
    require_managed(folder)
    return folder


@contextmanager
def locked(folder):
    """Hold an OS lock until Java has exited. A second launch/reset must fail closed."""
    require_managed(folder)
    with checked(QA, folder / ".lock").open("a+b") as handle:
        if not handle.tell():
            handle.write(b"0")
            handle.flush()
        handle.seek(0)
        try:
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as error:
            raise RuntimeError(f"QA {folder.name} is busy") from error
        yield


def validate_tree(root):
    checked(QA, root)
    if not root.exists():
        return
    if not root.is_dir():
        raise ValueError(f"Expected QA directory: {root}")
    def fail(error):
        raise error
    for parent, dirs, files in os.walk(root, onerror=fail):
        for name in dirs + files:
            checked(root, Path(parent) / name)


def offline_id(name):
    return str(uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:" + name).encode()).digest(), version=3))


def project_root(folder):
    """Share the existing QA project with temporary probes, including legacy installs."""
    data = folder / "plugins/ModelCore"
    if checked(QA, data / "project/blueprints").is_dir():
        return "project"
    return "" if checked(QA, data / "blueprints").is_dir() else "project"


def server_files(folder):
    require_managed(folder)
    if folder != QA / "server":
        raise ValueError("Unexpected server location")
    props = checked(QA, folder / "server.properties").read_text("utf8")
    for key, value in PROPERTIES.items():
        entries = re.findall(r"(?m)^\s*" + re.escape(key) + r"[ \t]*[=:][ \t]*(.*)$", props)
        if entries != [value]:
            raise ValueError(f"QA requires {key}={value}")
    if "eula=true" not in checked(QA, folder / "eula.txt").read_text("utf8").splitlines():
        raise ValueError("Existing QA EULA acceptance required")
    for name in ("plugins", "plugins/ModelCore", "plugins/ModelCore/generated", "queue", "console.log",
                 "run.json", ".world-version"):
        checked(QA, folder / name)


def offline(folder):
    server_files(folder)
    if (folder / "run.json").exists():
        raise RuntimeError("QA run marker present. Check the server process before recovery.")
    with socket.socket() as probe:
        if os.name == "nt":
            probe.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        probe.bind((HOST, PORT))


def reset_world(folder):
    """Caller holds the lock. Validate all siblings before removing even the first world."""
    offline(folder)
    worlds = [checked(QA, folder / (LEVEL + suffix)) for suffix in ("", "_nether", "_the_end")]
    for world in worlds:
        validate_tree(world)
    for world in worlds:
        if world.exists():
            shutil.rmtree(world)


def prepare_world(folder, version):
    """Never open an existing world with the wrong game version. Caller holds the server lock."""
    offline(folder)
    if version not in VERSIONS:
        raise ValueError("Unknown QA version")
    stamp = checked(QA, folder / ".world-version")
    previous = stamp.read_text("utf8").strip() if stamp.is_file() else None
    for suffix in ("", "_nether", "_the_end"):
        world = checked(QA, folder / (LEVEL + suffix))
        if world.exists() and previous != version:
            raise ValueError("QA world version differs or is unknown. Use qa.py reset-world before switching.")
    if previous != version:
        stamp.write_text(version + "\n", encoding="utf8")


def init_server(folder, source, classpath=None, version="26.3"):
    """Seed the distribution once. Only binaries and an existing EULA are imported."""
    require_managed(folder)
    if folder != QA / "server" or version not in VERSIONS:
        raise ValueError("Unsupported QA server")
    entry = checked(QA, folder / f"launch-{version}.json")
    if entry.exists():
        offline(folder)
        return
    if source is None:
        raise ValueError("Initialize this version with --server <prepared-test-server>")
    source = source.resolve(strict=True)
    if "eula=true" not in (source / "eula.txt").read_text("utf8").splitlines():
        raise ValueError("Use an existing test installation with accepted EULA")
    if (folder / "server.properties").exists():
        offline(folder)
    if classpath:
        spec = classpath.read_text(encoding="utf-8-sig").strip()
        if spec.startswith(("-cp\n", "-classpath\n")):
            spec = spec.split("\n", 1)[1].strip().strip('"').split(os.pathsep)
        else:
            spec = spec.splitlines()
        jars = [Path(p).resolve(strict=True) for p in spec if p]
        if not jars or not all(p.is_file() and p.suffix == ".jar" for p in jars):
            raise ValueError("Expected a list of local server JAR files")
        lib = checked(QA, folder / "runtime" / version)
        lib.mkdir(parents=True, exist_ok=True)
        local = []
        for i, jar in enumerate(jars):
            target = checked(QA, lib / f"{i}.jar")
            shutil.copyfile(jar, target)
            local.append(target.relative_to(folder).as_posix())
        args = checked(QA, folder / f"server-{version}.args")
        args.write_text('-cp\n"' + os.pathsep.join(local) + '"\n', encoding="utf8")
        launch = ["@" + args.name, "org.bukkit.craftbukkit.Main", "nogui"]
    else:
        jar = checked(QA, folder / f"paper-{version}.jar")
        shutil.copyfile(source / "paper.jar", jar)
        for name in ("cache", "libraries", "versions"):
            if (source / name).is_dir():
                target = checked(QA, folder / name)
                validate_tree(target)
                shutil.copytree(source / name, target, dirs_exist_ok=True)
        launch = ["-jar", jar.name, "nogui"]
    if not (folder / "server.properties").exists():
        shutil.copyfile(source / "eula.txt", checked(QA, folder / "eula.txt"))
        defaults = dict(PROPERTIES)
        defaults.update({"level-type": "minecraft:flat", "level-seed": "12345", "generate-structures": "false",
                         "generator-settings": '{"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:stone","height":3}]}',
                         "pause-when-empty-seconds": "-1", "spawn-protection": "0", "difficulty": "peaceful",
                         "view-distance": "5", "simulation-distance": "4", "max-players": "4", "allow-flight": "true",
                         "gamemode": "creative", "motd": "ModelCore QA", "enforce-secure-profile": "false"})
        checked(QA, folder / "server.properties").write_text(
            "".join(f"{key}={value}\n" for key, value in defaults.items()), encoding="utf8")
        names = [{"name": name, "uuid": offline_id(name)} for name in ("AuditA", "AuditB")]
        checked(QA, folder / "whitelist.json").write_text(json.dumps(names), encoding="utf8")
    server_files(folder)
    (folder / "plugins/ModelCore").mkdir(parents=True, exist_ok=True)
    (folder / "queue").mkdir(exist_ok=True)
    entry.write_text(json.dumps(launch), encoding="utf8")


def launch_args(folder, version):
    server_files(folder)
    if version not in VERSIONS:
        raise ValueError("Unknown QA version")
    entry = checked(QA, folder / f"launch-{version}.json")
    command = json.loads(entry.read_text("utf8"))
    if command == ["@" + f"server-{version}.args", "org.bukkit.craftbukkit.Main", "nogui"]:
        checked(QA, folder / f"server-{version}.args")
    elif command == ["-jar", f"paper-{version}.jar", "nogui"]:
        checked(QA, folder / f"paper-{version}.jar")
    else:
        raise ValueError("Unexpected QA launch command")
    return command


def deploy(folder, plugin, pack=None):
    offline(folder)
    data = folder / "plugins/ModelCore"
    files = {data.parent / "ModelCore.jar": plugin}
    if pack:
        files.update({data / "generated" / name: pack / name for name in PACK_FILES})
    for target, source in files.items():
        checked(QA, target)
        if not source.is_file() or source.stat().st_size == 0:
            raise ValueError(f"Missing QA artifact: {source}")
    for target, source in files.items():
        target.parent.mkdir(exist_ok=True, parents=True)
        temp = checked(QA, target.with_name(target.name + ".install"))
        shutil.copyfile(source, temp)
        temp.replace(target)
