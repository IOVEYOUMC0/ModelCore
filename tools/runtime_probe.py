"""Offline, loopback-only actor probe for a prepared local Paper-compatible server.
No downloads, no changes to the source server, no production worlds or players.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
import uuid
from contextlib import contextmanager
from qa_workspace import (QA, PORT, PACK_FILES, checked, deploy, ensure_managed, init_server,
                          launch_args, locked, prepare_world, project_root, reset_world)

ROOT = Path(__file__).resolve().parents[1]


def digest(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


@contextmanager
def actor_files(folder, plugin, probe, pack, config):
    """Temporarily swap only the probe inputs. Leave the shared distribution and all other plugins alone."""
    data = folder / "plugins/ModelCore"
    backup = checked(QA, folder / ".actor-restore")
    backup.mkdir()
    files = [data / "config.yml", data.parent / plugin.name, data.parent / probe.name,
             *(data / "generated" / name for name in PACK_FILES)]
    saved = []
    try:
        for path in files:
            checked(QA, path)
            old = backup / path.name
            if path.exists():
                if not path.is_file():
                    raise ValueError(f"Not a QA probe file: {path}")
                path.replace(old)
            saved.append((path, old))
        deploy(folder, plugin, pack)
        shutil.copyfile(probe, data.parent / probe.name)
        (data / "config.yml").write_text(config, encoding="utf8")
        yield
    finally:
        for path, old in reversed(saved):
            checked(QA, path)
            if old.exists():
                old.replace(path)
            else:
                path.unlink(missing_ok=True)
        backup.rmdir()


def run(args):
    variant = "paper-1.21.11" if args.version == "1.21.11" else ""
    plugin = ROOT / "plugin/build" / variant / "libs/ModelCore.jar"
    probe = ROOT / "api/build" / variant / "examples/ActorProbe.jar"
    print(json.dumps({"transport": args.transport, "plugin": digest(plugin), "caller": digest(probe),
                      "pack": digest(args.pack / "ModelCore.zip")}), flush=True)
    dest = ensure_managed("server")
    with locked(dest):
        init_server(dest, args.server, args.classpath, args.version)
        entry = launch_args(dest, args.version)
        reset_world(dest)
        prepare_world(dest, args.version)
        profile = "mixed" if not variant else "native-only"
        config = (f"display-transport: {args.transport}\nconverter:\n  enabled: true\n  target: '{args.version}'\n"
                  f"  project-root: {json.dumps(project_root(dest))}\n"
                  f"  profile: {profile}\n  output-directory: generated\n")
        with actor_files(dest, plugin, probe, args.pack, config):
            probe_actor(dest, entry, args)


def probe_actor(dest, entry, args):
    log = checked(QA, dest / "probe.log")
    with log.open("wb") as out:
        proc = subprocess.Popen([str(args.java), "-Xms192m", "-Xmx1050m", "-XX:ActiveProcessorCount=2",
            "-Dhttp.proxyHost=127.0.0.1", "-Dhttp.proxyPort=1", "-Dhttps.proxyHost=127.0.0.1",
            "-Dhttps.proxyPort=1", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
            "-Dterminal.jline=false", "-Dterminal.ansi=false",
            *entry], cwd=dest, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        marker = checked(QA, dest / "run.json")
        marker.write_text(json.dumps(dict(pid=proc.pid, mode="actor")), encoding="utf8")
        print("pid", proc.pid, "loopback", PORT, flush=True)

        def send(command):
            proc.stdin.write((command + "\n").encode())
            proc.stdin.flush()

        def wait_for(pattern, seconds):
            end = time.monotonic() + seconds
            while proc.poll() is None and time.monotonic() < end:
                content = log.read_text(encoding="utf8", errors="replace")
                result = re.search(pattern, content)
                if result:
                    return result
                if "ACTOR_FAIL" in content:
                    break
                time.sleep(.25)
            raise RuntimeError("Server did not reach " + pattern)

        try:
            wait_for(r"Done \(", 120)
            send("forceload add 0 0")
            time.sleep(3)
            send("setblock 0 80 0 minecraft:stone")
            send("summon minecraft:cow 0.5 81 0.5 {NoAI:1b,PersistenceRequired:1b}")
            time.sleep(1)
            send("data get entity @e[type=minecraft:cow,sort=nearest,limit=1,x=0,y=81,z=0] UUID")
            match = wait_for(r"\[I;\s*(-?\d+),\s*(-?\d+),\s*(-?\d+),\s*(-?\d+)\]", 10)
            mob = uuid.UUID(bytes=b"".join(int(x).to_bytes(4, "big", signed=True) for x in match.groups()))
            send("actorprobe " + str(mob))
            wait_for("ACTOR_PASS hits=1 faults=0 host=true", 20)
            wait_for("ACTOR_START virtual=" + ("true" if args.transport == "packet" else "false"), 1)
        finally:
            if proc.poll() is None:
                try:
                    send("stop")
                    proc.wait(timeout=50)
                except (subprocess.TimeoutExpired, BrokenPipeError):
                    proc.terminate()
                    proc.wait(timeout=15)
            marker.unlink(missing_ok=True)
            lines = log.read_text(encoding="utf8", errors="replace").splitlines()
            for line in lines:
                if re.search(r"ACTOR_|Loading (Paper|Purpur)|ModelCore|ActorProbe|Exception|ERROR|Stopping server", line):
                    print(line)
            if not any("ACTOR_PASS" in line for line in lines):
                print("\n".join(lines[-45:]))
            print("exit", proc.returncode)
    if proc.returncode or not any("Stopping server" in line for line in lines):
        raise RuntimeError("Server did not shut down normally")



if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server", type=Path, help="Prepared distribution. Required on first use only.")
    parser.add_argument("--pack", type=Path, required=True)
    parser.add_argument("--java", type=Path, required=True)
    parser.add_argument("--transport", choices=["packet", "bukkit"], required=True)
    parser.add_argument("--version", choices=["26.3", "1.21.11"], default="26.3")
    parser.add_argument("--classpath", type=Path, help="Optional list of local server dependencies, one JAR per line")
    run(parser.parse_args())
