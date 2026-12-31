"""Offline package checks. Iris shader translation still needs a real client."""

import io
import re
import sys
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
import iris_ray  # noqa: E402


class IrisRayTest(unittest.TestCase):
    def test_expand_nested_world_module_only_from_manifest(self):
        self.assertIn("labPlacement(", iris_ray.expand("#include <modelcore:world/placement.glsl>"))
        for name in ("../trace.glsl", "world/missing.glsl", "/trace.glsl"):
            with self.assertRaises(ValueError):
                iris_ray.expand(f"#include <modelcore:{name}>")
        with self.assertRaisesRegex(ValueError, "Cyclic"):
            iris_ray.expand("#include <modelcore:trace.glsl>", ("trace.glsl",))

    def archive(self):
        result = io.BytesIO()
        iris_ray.build(result)
        return result.getvalue()

    def test_link_both_passes_to_one_decoder(self):
        with ZipFile(io.BytesIO(self.archive())) as pack:
            files = {name: pack.read(name).decode("utf-8") for name in pack.namelist()}
        self.assertEqual(len(files), 12)
        for program, shadow in (("gbuffers_entities", "shadow_entities"), ("gbuffers_terrain", "shadow")):
            for ext in ("vsh", "fsh"):
                entry = files[f"shaders/{program}.{ext}"]
                shadow_entry = files[f"shaders/{shadow}.{ext}"]
                self.assertTrue(entry.startswith("#version 330 compatibility\n"))
                self.assertIn("#define MC_SHADOW\n", shadow_entry)
                self.assertEqual(entry, shadow_entry.replace("#define MC_SHADOW\n", ""))
                module = re.search(r'#include "(/[^"]+)"', entry)[1]
                source = files["shaders" + module]
                self.assertNotIn("#include", source)
                self.assertNotIn("LAB_LOC_", source)
                self.assertNotIn("iris_", source)
                if program == "gbuffers_entities":
                    if ext == "vsh":
                        self.assertIn("labCheckProxy();", source)
                        self.assertIn("float labSpeed(", source)
                    else:
                        self.assertIn("labWorld(point, color)", source)
                        self.assertIn("gl_FragDepth = labDepth(point);", source)
                        self.assertIn("bool labTrace(", source)

    def test_reproducible_and_never_replace_a_users_pack(self):
        self.assertEqual(self.archive(), self.archive())
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "existing.zip"
            path.write_bytes(b"original")
            with self.assertRaises(FileExistsError):
                iris_ray.build(path)
            self.assertEqual(path.read_bytes(), b"original")
