"""Manage the one local, loopback-only ModelCore test installation."""
import argparse
import hashlib
import http.server
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import threading
import time
import uuid
from qa_workspace import (HOST, PORT, PACK_PORT, QA, ROOT, VERSIONS, checked, deploy, ensure_managed,
                          init_server, launch_args, locked, prepare_world, project_root, reset_world, server_files)


class Pack(http.server.BaseHTTPRequestHandler):
    # Never echo arbitrary query strings into the QA log.
    def log_request(self, code="-", size="-"):
        self.log_message("ModelCore.zip status=%s bytes=%s", code, size)

    def do_GET(self):
        route = re.fullmatch(r"/ModelCore\.zip(?:\?sha1=([0-9a-f]{40}))?", self.path)
        if not route:
            return self.send_error(404)
        path = checked(QA, QA / "server/plugins/ModelCore/generated/ModelCore.zip")
        try:
            handle = path.open("rb")
        except FileNotFoundError:
            return self.send_error(404)
        # The same open file supplies the digest, length and response, even across
        # a directory swap. A late versioned request must never receive the new ZIP.
        with handle as archive:
            length = os.fstat(archive.fileno()).st_size
            digest = hashlib.file_digest(archive, "sha1").hexdigest()
            archive.seek(0)
            if route[1] and route[1] != digest:
                return self.send_error(410, "Deployment retired")
            self.send_response(200)
            self.send_header("Content-Length", str(length))
            self.send_header("ETag", '"' + digest + '"')
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Type", "application/zip")
            self.end_headers()
            sent = 0
            try:
                while chunk := archive.read(65536):
                    sent += self.wfile.write(chunk)
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                self.log_message("Download interrupted")
            finally:
                self.log_message("ModelCore.zip sha1=%s written=%d/%d", digest, sent, length)


def run_server(folder, java, version):
    prepare_world(folder, version)
    command = [java, "-Xms384m", "-Xmx1600m", "-XX:ActiveProcessorCount=4",
               "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
               "-Dterminal.jline=false", "-Dterminal.ansi=false",
               *launch_args(folder, version)]
    run = folder / "run.json"
    token = uuid.uuid4().hex
    with http.server.ThreadingHTTPServer((HOST, PACK_PORT), Pack) as web, \
            (folder / "console.log").open("wb") as out:
        threading.Thread(target=web.serve_forever, daemon=True).start()
        process = subprocess.Popen(command, cwd=folder, stdin=subprocess.PIPE, stdout=out,
                                   stderr=subprocess.STDOUT, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        try:
            run.write_text(json.dumps(dict(pid=process.pid, token=token, version=version)), encoding="utf8")
            while process.poll() is None:
                for request in sorted((folder / "queue").glob(token + "-*.txt")):
                    line = checked(QA, request).read_text("utf8").strip()
                    request.unlink()
                    if line and "\n" not in line and "\r" not in line:
                        process.stdin.write((line + "\n").encode("utf8"))
                        process.stdin.flush()
                    if line == "stop":
                        process.wait(timeout=90)
                        break
                time.sleep(.1)
        finally:
            web.shutdown()
            if process.poll() is None:
                process.stdin.write(b"stop\n")
                process.stdin.flush()
                process.wait(timeout=90)
            run.unlink(missing_ok=True)
        if process.returncode:
            raise RuntimeError(f"Server exit {process.returncode}, see {folder / 'console.log'}")


def send(folder, command):
    server_files(folder)
    if not command.strip() or any(c in command for c in "\r\n\0"):
        raise ValueError("Expected one console command")
    marker = folder / "run.json"
    if not marker.is_file():
        raise RuntimeError("QA server is stopped")
    state = json.loads(marker.read_text("utf8"))
    if not state.get("token"):
        raise RuntimeError("The active QA probe controls its own console and shutdown")
    name = f"{state['token']}-{time.time_ns()}-{uuid.uuid4().hex}"
    target = checked(folder / "queue", folder / "queue" / (name + ".txt"))
    temp = target.with_suffix(".tmp")
    with temp.open("x", encoding="utf8") as out:
        out.write(command)
    temp.replace(target)


def configure_pack(folder):
    config = checked(QA, folder / "plugins/ModelCore/config.yml")
    if config.exists():
        return
    text = (ROOT / "plugin/src/config.yml").read_text("utf8")
    start = "converter:\n  enabled: false"
    if text.count(start) != 1:
        raise ValueError("Cannot find converter defaults for QA")
    root = json.dumps(project_root(folder))
    text = text.replace(start, f'converter:\n  project-root: {root}\n  resource-pack:\n'
                        f'    url: "http://{HOST}:{PACK_PORT}/ModelCore.zip"\n  enabled: true')
    with config.open("x", encoding="utf8") as out:
        out.write(text)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    tasks = parser.add_subparsers(dest="action", required=True)
    init = tasks.add_parser("init", help="Import a prepared distribution once")
    init.add_argument("--server", type=Path, required=True)
    init.add_argument("--classpath", type=Path, help="Local Paper server JAR list or a -classpath argument file")
    serve = tasks.add_parser("serve", help="Stay in this terminal. Stop from another with qa.py stop")
    home = os.environ.get("JAVA_HOME")
    serve.add_argument("--java", default=str(Path(home) / "bin/java") if home else shutil.which("java"))
    install = tasks.add_parser("deploy", help="Update the QA plugin and optionally a complete prebuilt pack")
    install.add_argument("--plugin", type=Path, default=ROOT / "plugin/build/libs/ModelCore.jar")
    install.add_argument("--pack", type=Path)
    for task in (init, serve):
        task.add_argument("--version", choices=VERSIONS, default="26.3")
    tasks.add_parser("reset-world", help="Remove only the three QA world folders while stopped")
    tasks.add_parser("stop")
    tasks.add_parser("status")
    tasks.add_parser("command").add_argument("command")
    args = parser.parse_args()
    folder = ensure_managed("server")
    if args.action == "status":
        marker = folder / "run.json"
        if checked(QA, marker).exists():
            print(f"{HOST}:{PORT}", marker.read_text("utf8"))
        else:
            print("stopped")
        return
    if args.action in ("command", "stop"):
        send(folder, "stop" if args.action == "stop" else args.command)
        if args.action == "stop":
            until = time.monotonic() + 95
            while (folder / "run.json").exists() and time.monotonic() < until:
                time.sleep(.2)
            if (folder / "run.json").exists():
                raise RuntimeError("No stop confirmation. Inspect console.log and run.json.")
            print("stopped")
        return
    with locked(folder):
        if args.action == "init":
            init_server(folder, args.server, args.classpath, args.version)
        elif args.action == "deploy":
            deploy(folder, args.plugin, args.pack)
            if args.pack:
                configure_pack(folder)
        elif args.action == "reset-world":
            reset_world(folder)
        elif args.action == "serve":
            run_server(folder, args.java, args.version)
        print(args.action, folder)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, RuntimeError, OSError) as error:
        sys.exit(str(error))
