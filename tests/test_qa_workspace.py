"""QA lifecycle tests use temporary markers and fixtures, never the actual server."""
import json
import hashlib
from http.client import HTTPConnection
from http.server import ThreadingHTTPServer
import threading
from pathlib import Path
import stat
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
import qa_workspace as workspace
import qa
import runtime_probe
from client import scenes


class WorkspaceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.qa = self.root / "qa"
        for module in (workspace, qa, runtime_probe):
            self.enterContext(patch.object(module, "QA", self.qa))
        # Do not depend on whether a real test server happens to be running.
        self.enterContext(patch.object(workspace, "PORT", 0))
        self.server = workspace.ensure_managed("server")
        self.props = self.server / "server.properties"
        self.props.write_text("".join(f"{k}={v}\n" for k, v in workspace.PROPERTIES.items()), "utf8")
        (self.server / "eula.txt").write_text("eula=true\n", "utf8")
        self.data = self.server / "plugins/ModelCore"
        self.data.mkdir(parents=True)
        (self.server / "queue").mkdir()

    def test_only_marked_roles_and_exclusive_lock(self):
        unknown = self.qa / "client"
        unknown.mkdir()
        (unknown / "existing").write_text("mine")
        with self.assertRaises(ValueError):
            workspace.ensure_managed("client")
        self.assertFalse((unknown / workspace.MANAGED).exists())
        with self.assertRaises(ValueError):
            workspace.ensure_managed("server2")
        with workspace.locked(self.server):
            with self.assertRaises(RuntimeError):
                with workspace.locked(self.server):
                    self.fail("second writer entered")
        with workspace.locked(self.server):
            self.assertEqual(self.server, workspace.ensure_managed("server"))

    def test_versioned_and_unversioned_downloads_follow_the_open_archive(self):
        archive = self.data / "generated/ModelCore.zip"
        archive.parent.mkdir()
        with ThreadingHTTPServer(("127.0.0.1", 0), qa.Pack) as http:
            worker = threading.Thread(target=http.serve_forever, daemon=True)
            worker.start()
            def read(expected, suffix=""):
                conn = HTTPConnection(*http.server_address, timeout=5)
                try:
                    conn.request("GET", "/ModelCore.zip" + suffix)
                    response = conn.getresponse()
                    body = response.read()
                    self.assertEqual(expected, response.status)
                    if expected == 200:
                        self.assertEqual(int(response.getheader("Content-Length")), len(body))
                        self.assertEqual(response.getheader("ETag"), '"' + hashlib.sha1(body).hexdigest() + '"')
                        return body
                finally:
                    conn.close()
            try:
                read(404)
                one, two = b"abc" * 40000, b"other" * 15000
                tag = "?sha1=" + hashlib.sha1(one).hexdigest()
                archive.write_bytes(one)
                self.assertEqual(one, read(200, tag))
                self.assertEqual(one, read(200))
                archive.write_bytes(two)
                read(410, tag)
                read(404, "?token=private")
                self.assertEqual(two, read(200))
                archive.write_bytes(one)
                self.assertEqual(one, read(200, tag))
            finally:
                http.shutdown()
                worker.join()

    def test_preview_catalog_keeps_world_entries_and_legacy_tsv(self):
        ids = ["display", "first", "next"]
        (self.root / "models.tsv").write_text("".join(
            f"{name}\t{name}\tmodelcore:item/{name}\tidle\t1\n" for name in ids), "utf8")
        self.assertEqual(ids, [m["id"] for m in scenes.previews(scenes.catalog(self.root)[0])])
        report = self.root / "models-report.json"
        rows = [{"id": "display", "capabilities": {"gui": False}},
                {"id": "first", "capabilities": {"gui": True, "clip_page": True, "clip_page_primary": True}},
                {"id": "next", "capabilities": {"gui": True, "clip_page": True}},
                {"id": "first", "kind": "outfit"}]
        report.write_text(json.dumps(rows), "utf8")
        models, outfits = scenes.catalog(self.root)
        self.assertEqual(ids, [m["id"] for m in models])
        self.assertEqual(["first"], [m["id"] for m in scenes.previews(models)])
        shots = [s["screenshot"] for s in scenes.gui(models, outfits, only=["dialog-"]) if "screenshot" in s]
        self.assertEqual(["dialog-first.png"], shots)
        self.assertEqual(3, sum("command" in step for step in scenes.world(models, outfits)))
        with self.assertRaises(SystemExit):
            scenes.previews(models[:1])
        report.write_text(json.dumps(rows[1:]), "utf8")
        with self.assertRaises(SystemExit):
            scenes.catalog(self.root)

    def test_reset_checks_all_worlds_before_removal_and_preserves_nonworld_files(self):
        worlds = [self.server / (workspace.LEVEL + end) for end in ("", "_nether", "_the_end")]
        for world in worlds:
            world.mkdir()
            (world / "level.dat").write_bytes(b"test")
        other = self.server / "other_world"
        other.mkdir()
        keep = [self.data / "local.txt", other / "level.dat", self.server / "test.jar"]
        for file in keep:
            file.write_bytes(b"unchanged")
        with workspace.locked(self.server):
            state = self.server / "run.json"
            state.write_text("{}")
            with self.assertRaises(RuntimeError):
                workspace.reset_world(self.server)
            state.unlink()
            original = self.props.read_text("utf8")
            for line in ("level-name=../other_world", "server-ip=0.0.0.0", "enable-rcon=true"):
                self.props.write_text(original + line + "\n", "utf8")
                with self.assertRaises(ValueError):
                    workspace.reset_world(self.server)
            self.props.write_text(original, "utf8")
            with self.assertRaises(ValueError):
                workspace.checked(self.qa, self.qa / "../outside")
            # Simulate a Windows junction on the final sibling, even in Linux CI.
            original_lstat = Path.lstat
            def lstat(path):
                if path == worlds[-1] / "level.dat":
                    class Reparse:
                        st_mode = stat.S_IFREG
                        st_file_attributes = stat.FILE_ATTRIBUTE_REPARSE_POINT
                    return Reparse()
                return original_lstat(path)
            with patch.object(Path, "lstat", lstat), self.assertRaises(ValueError):
                workspace.reset_world(self.server)
            self.assertTrue(all((world / "level.dat").exists() for world in worlds))
            workspace.reset_world(self.server)
            self.assertFalse(any(world.exists() for world in worlds))
            self.assertTrue(all(file.read_bytes() == b"unchanged" for file in keep))

    def test_version_switch_requires_explicit_world_reset(self):
        with workspace.locked(self.server):
            workspace.prepare_world(self.server, "26.3")
            world = self.server / workspace.LEVEL
            world.mkdir()
            workspace.prepare_world(self.server, "26.3")
            with self.assertRaisesRegex(ValueError, "reset-world"):
                workspace.prepare_world(self.server, "1.21.11")
            self.assertTrue(world.is_dir())
            workspace.reset_world(self.server)
            workspace.prepare_world(self.server, "1.21.11")
            self.assertEqual("1.21.11", (self.server / ".world-version").read_text().strip())

    def test_each_client_version_needs_its_own_world(self):
        with workspace.locked(self.server):
            for v in ("26.2", "26.3", "26.4", "1.21.11"):
                with self.subTest(version=v):
                    workspace.prepare_world(self.server, v)
                    self.assertEqual(v, (self.server / ".world-version").read_text().strip())
                    with self.assertRaises(ValueError):
                        workspace.prepare_world(self.server, v + "/..")
                    world = self.server / workspace.LEVEL
                    world.mkdir()
                    for other in set(workspace.VERSIONS) - {v}:
                        with self.assertRaises(ValueError):
                            workspace.prepare_world(self.server, other)
                    world.rmdir()

    def test_actor_restore_on_failure_and_console_isolation(self):
        plugin, probe = self.root / "ModelCore.jar", self.root / "ActorProbe.jar"
        pack = self.root / "pack"
        pack.mkdir()
        for path in [plugin, probe, *(pack / name for name in workspace.PACK_FILES)]:
            path.write_bytes(b"fresh")
        (self.data / "generated").mkdir()
        old = [self.data / "config.yml", self.data.parent / "ModelCore.jar", self.data / "generated/models.tsv"]
        for path in old:
            path.write_bytes(b"previous")
        with workspace.locked(self.server), self.assertRaisesRegex(RuntimeError, "probe controls"):
            with runtime_probe.actor_files(self.server, plugin, probe, pack, "actor: true\n"):
                self.assertEqual(b"fresh", old[-1].read_bytes())
                (self.server / "run.json").write_text(json.dumps({"mode": "actor"}))
                qa.send(self.server, "stop")
        self.assertFalse((self.server / ".actor-restore").exists())
        self.assertFalse((self.data.parent / probe.name).exists())
        self.assertTrue(all(path.read_bytes() == b"previous" for path in old))
        self.assertEqual([old[-1]], list((self.data / "generated").iterdir()))

    def test_pack_config_is_written_only_once(self):
        path = self.data / "config.yml"
        qa.configure_pack(self.server)
        text = path.read_text("utf8")
        self.assertIn("layout-version: 2", text)
        self.assertIn('project-root: "project"', text)
        self.assertIn("enabled: true", text)
        self.assertIn(f"http://127.0.0.1:{workspace.PACK_PORT}/ModelCore.zip", text)
        path.write_text("old: true")
        qa.configure_pack(self.server)
        self.assertEqual("old: true", path.read_text())
        path.unlink()
        (self.data / "blueprints").mkdir()
        qa.configure_pack(self.server)
        self.assertIn('project-root: ""', path.read_text("utf8"))
        path.unlink()
        (self.data / "project/blueprints").mkdir(parents=True)
        qa.configure_pack(self.server)
        self.assertIn('project-root: "project"', path.read_text("utf8"))
        self.assertEqual("project", runtime_probe.project_root(self.server))
