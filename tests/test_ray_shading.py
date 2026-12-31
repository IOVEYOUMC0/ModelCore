"""Ray coverage and lighting regressions. Uses the same offscreen pass as test_render."""

import math

import numpy as np
from PIL import Image

import test_render as render
from reference import zoo
import ir


def cutout(triangles):
    pixels = np.full((8, 8, 4), 255, np.uint8)
    pixels[2:6, 2:6, 3] = 0
    model = ir.Model(bones=[ir.Bone("root")], textures=[ir.Texture(Image.fromarray(pixels))])
    if triangles:
        a, b, c, d = (-8, 0, 0), (8, 0, 0), (8, 16, 0), (-8, 16, 0)
        model.triangles = [
            ir.Triangle("a", 0, (a, b, c), ((0, 8), (8, 8), (8, 0)), 0),
            ir.Triangle("b", 0, (a, c, d), ((0, 8), (8, 0), (0, 0)), 0),
        ]
    else:
        faces = [None] * 6
        faces[4] = ir.Face(0, (0, 0, 8, 8))
        model.cubes = [ir.Cube("face", 0, (-8, 0, -1), (8, 16, 0), ir.ZERO, ir.ZERO, faces)]
    return model


class RayShadingTest(render.Rendered):
    @classmethod
    def plan_menu_poses(cls):
        # Red 222 encodes pause and zoom 8, green 36 selects +10 degrees.
        # A hold clip jumps on its last sample, exposing accidental wrap to zero.
        subject = render.Bench.subject("clips")
        for code in (0, 665, 1023):
            for clock in (.37, 912.41):
                render.Bench.gui(f"pose_{code}_{clock}", subject, clock, (222, 36, 2),
                                 at=((2 * code + 1) / 2048, -1))
        for x in (0., .5):
            for red in (222, 255):
                render.Bench.gui(f"ordinary_{red}_{x}", subject, .37, (red, 36, 2), at=(x, -1))

    def test_menu_pose_tracks_phase_and_stays_paused(self):
        subject = render.Bench.subject("clips")
        camera = self.view(subject, 0.)
        camera.look(0., math.radians(10))
        images = render.Bench.images
        for code in (0, 665, 1023):
            with self.subTest(phase=code):
                name = f"pose_{code}_0.37"
                self.compare(name, (90, 90), lambda p: camera.rays(render.card(p)),
                             subject.scene(0., 2, phase=code / 1023))
                np.testing.assert_array_equal(images[name], images[f"pose_{code}_912.41"])
        self.assertFalse(np.array_equal(images["pose_0_0.37"], images["pose_1023_0.37"]))
        for x in (0., .5):
            np.testing.assert_array_equal(images[f"ordinary_222_{x}"], images[f"ordinary_255_{x}"])

    @classmethod
    def plan_shading(cls):
        for name in ("box", "triangles"):
            sub = render.Subject(name, cutout(name == "triangles"), {}, False)
            render.Bench.subjects[name] = sub
            for program in ("item", "rendertype_outline"):
                options = {} if program == "item" else {"tag_color": (1, .5, 0, 1)}
                render.Bench.level(name + program, [(sub, (0, 0, 0), options)],
                                   (0, .5, 2), 180, 0, program=program)
        for mode in ("ambient", "emissive"):
            model, options = zoo("glass")
            model.cubes[1].emissive = True
            options.update(lighting=mode, light={"ambient": .7})
            sub = render.Subject(mode, model, options, False)
            render.Bench.subjects[mode] = sub
            render.Bench.gui(mode, sub, .37, (5, 0, 0))

    def test_outline_respects_transparent_texels(self):
        for name in ("box", "triangles"):
            with self.subTest(shape=name):
                mask = render.Bench.images[name + "item"][..., 3] > 0
                outline = render.Bench.images[name + "rendertype_outline"][..., 3] > 0
                y, x = np.array(mask.shape) // 2
                self.assertFalse(outline[y-4:y+4, x-4:x+4].any())
                self.assertGreater(outline.sum(), 500)
                np.testing.assert_array_equal(mask, outline)

    def test_gui_layer_lighting(self):
        for mode in ("ambient", "emissive"):
            with self.subTest(mode=mode):
                sub = render.Bench.subjects[mode]
                camera = self.view(sub, .37)

                def shade(hits, ray):
                    factor = np.array([.64, .66, .71]) * .7
                    return hits.colour[:, :3] * np.where(hits.glow[:, None], 1., factor)

                self.compare(mode, (90, 90), lambda p: camera.rays(render.card(p)), sub.scene(.37),
                             blend=True, shade=shade if mode == "ambient" else None)
