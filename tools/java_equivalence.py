"""Compare a Java-built pack with the Python reference encoder and optionally the GPU.

This is a development/reference tool. Production ModelCore builds do not import or execute it.

    python -X utf8 tools/java_equivalence.py --java-dist DIST --python-pack ModelCore.zip --gpu
    python -X utf8 tools/java_equivalence.py --java-dist DIST --build-reference --gpu
"""

import argparse
from contextlib import redirect_stdout
import io
import json
import os
import sys
import tempfile
import zipfile
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
sys.path[:0] = [str(ROOT / "tests"), str(ROOT / "pack"), str(ROOT / "tools/bench"), str(ROOT / "tools")]

import bb  # noqa: E402
import display
import encode  # noqa: E402
import gl  # noqa: E402
import ir  # noqa: E402
import wardrobe  # noqa: E402
import make_pack  # noqa: E402
from reference import CORNERS, Gui, Scene, Tile  # noqa: E402
from verify_runtime_packs import WAYFARERS  # noqa: E402


def reference_models(project):
    """Keep explicit galleries and flat models. Only the public blueprints are test inputs."""
    rows = make_pack.make_catalog(project)
    relative = Path("blueprints/wayfarers")
    if project == ROOT or (project / relative).is_dir():
        for tag in WAYFARERS:
            source = relative / (tag + ".bbmodel")
            config = source.with_suffix(".ui.json")
            for path in (project / source, project / config):
                if path.resolve(strict=True) != path:
                    raise ValueError(f"Redirected public sample: {path.name}")
            options = json.loads((project / config).read_text("utf-8-sig"))
            if (options.get("id") != tag or options.get("backend", "ray") != "ray"
                    or options.get("native_variant") != "motion"
                    or {"file", "animation", "animations"} & options.keys()):
                raise ValueError(f"Expected a paired Ray and Native blueprint: {config}")
            clips = options.get("import_clips")
            if not isinstance(clips, list) or not clips or not all(isinstance(c, str) and c for c in clips):
                raise ValueError(f"Expected explicit import_clips: {config}")
            # The reference encoder uses a primary action followed by ordered extra slots.
            rows.append(dict(options, file=source.as_posix(), animation=clips[0], animations=clips[1:]))
    return make_pack.catalog_entries(rows)


def image(pack, tag):
    with zipfile.ZipFile(pack) as archive:
        return Image.open(io.BytesIO(archive.read(f"assets/modelcore/textures/item/{tag}.png"))).convert("RGBA")


def cloud(scene):
    boxes = [c + CORNERS @ edge.T for c, edge in zip(scene.centre, scene.edge)]
    return boxes + list(scene.points)


def audit_index(tile, k, phase):
    """Test both levels independently of the brute force ray oracle."""
    clip = tile.clip(k)
    w = min(int(phase * clip["windows"]), clip["windows"] - 1)
    base, root, *_ = tile.window(clip, w)
    linear, move, visible = (a[0] for a in tile.pose(k, [phase]))
    found = set()
    for (count, i), top in tile.leaves(base, root, clip["lo"], clip["hi"]):
        assert count == 1 and i < tile.count
        found.add(i)
        if not visible[i]:
            continue
        lo, hi, sub = tile.instance(i)
        for (size, first), path in tile.leaves(tile.nodes, sub, lo, hi):
            assert 1 <= size <= 3 and first + size <= tile.primitives
            for j in range(first, first + size):
                kind, c, edge, _, _ = tile.primitive(j)
                pts = c + (np.array([[0, 0, 0], edge[:, 0], edge[:, 1]])
                           if kind == encode.TRIANGLE else CORNERS @ edge.T)
                for a, b in (*path, (lo, hi)):
                    assert (pts >= a - 1e-6).all() and (pts <= b + 1e-6).all(), ("BLAS", j)
                world = pts @ linear[i].T + move[i]
                for a, b in (*top, (clip["lo"], clip["hi"])):
                    assert (world >= a - 1e-6).all() and (world <= b + 1e-6).all(), ("TLAS", j)
    assert set(np.flatnonzero(visible)) <= found


def pose_error(tile, model, motion, k, phases, report):
    """Compare decoded group motion with the source driver's bind-relative matrices."""
    rest = ir.rest(model)
    src, seen = motion.sample(np.array(phases) * motion.period)
    linear, move, visible = tile.pose(k, phases)
    unit, centre = report["unit"], np.array(report["centre"])
    error = 0.
    for i, group in enumerate(report["motion_groups"]):
        bone = group["driver"]
        if bone < 0:
            assert visible[:, i].all() and (linear[:, i] == np.eye(3)).all() and not move[:, i].any()
            continue
        if model.bones[bone].name != group["bone"]:
            matches = [b for b, item in enumerate(model.bones) if item.name == group["bone"]]
            assert len(matches) == 1
            bone = matches[0]
        assert np.array_equal(visible[:, i], seen[:, bone]), ("visibility", i)
        a = src[:, bone, :, :3] @ np.linalg.inv(rest[bone, :, :3])
        b = (a @ (np.array(group["origin"]) - rest[bone, :, 3]) + src[:, bone, :, 3] - centre) * unit
        lo, hi, _ = tile.instance(i)
        corners = np.where(CORNERS < 0, lo, hi)
        delta = (a - linear[:, i]) @ corners.T + (b - move[:, i])[:, :, None]
        error = max(error, float(abs(delta[visible[:, i]]).max(initial=0.)))
    assert error <= report["pose"]["tolerance"] + 1e-6, ("decoded pose", error)
    return error


def decoded_scene(tile, clip, phase, clock):
    scene = tile.scene(clip, phase, clock)
    for book, (page, info) in enumerate(zip(tile.texture_pages(clock / 1200), tile.head["books"]), 1):
        _, columns, _, width, height = info
        x, y = page % max(1, columns) * width, page // max(1, columns) * height
        for index in (book * 2, book * 2 + 1):
            pixels, *_, soft = scene.images[index]
            scene.images[index] = pixels, x, y, len(pixels) - y, soft
    return scene


def check_source_edges(source, start, ray, gui, indices, tolerance, samples):
    """Require each disputed hit to exist on the original within the geometric error bound."""
    if not len(indices):
        return
    # Quantised corners can move the nearest visible texel or surface. Use
    # the source geometry only, with a fixed stencil independent of the colours.
    angles = np.arange(8) * np.pi / 4
    axes = np.outer(np.cos(angles), gui.right) + np.outer(np.sin(angles), gui.up)
    offsets = np.concatenate([np.zeros((1, 3)), axes / 16, axes / 4, axes / 2, axes]) * tolerance
    origins = np.broadcast_to(start, ray.shape)[indices, None] + offsets
    directions = np.broadcast_to(ray[indices, None], origins.shape)
    hits = source.trace(origins.reshape(-1, 3), directions.reshape(-1, 3))
    mask, depth, colour, normal, glow, _ = hits.nearest()
    rgb, alpha = hits.blend()
    for label, result, unit, blended, opacity in samples:
        def expand(values):
            return np.repeat(values[indices], len(offsets), axis=0)

        # One source hit must satisfy every channel simultaneously, including
        # projected depth. The raw central-ray differences remain in the report.
        passed = mask & (glow == expand(result[4]))
        passed &= (normal * expand(result[3])).sum(1) >= .999
        passed &= abs(depth - expand(result[1]) / unit) * abs((normal * directions.reshape(-1, 3)).sum(1)) <= tolerance
        passed &= abs(colour - expand(result[2])).max(1) <= .01
        passed &= abs(rgb - expand(blended)).max(1) <= .01
        passed &= abs(alpha - expand(opacity)) <= .01
        bad = indices[~passed.reshape(len(indices), -1).any(1)]
        assert not len(bad), (label, "unexplained source samples", bad.tolist())


def decoded(java_dist, tag, options, report, baseline_dist, strict=False):
    baseline = None
    if baseline_dist:
        old = json.loads((baseline_dist / "models-report.json").read_text("utf8"))
        old_meta = next(row for row in old if row.get("id") == tag)
        baseline = Tile(image(baseline_dist / "ModelCore.zip", tag))
        previous = dict(javaOnly=0, pythonOnly=0, both=0, colourOrGlow=0)
    model = bb.load(Path(options["file"]), options)
    motions = ir.build_motions(model, options)
    names = [motion.name for motion in motions]
    if "import_clips" in options:
        assert names == options["import_clips"], (tag, "import order")
        if tag == "trail_rover":
            # The original blueprint retains all twelve authored clips. The public
            # Ray and Native variants deliberately expose the same six controls.
            assert names == ["idle", "drive", "wheel_left", "wheel_right", "door_left", "door_right"], names
            assert set(model.clips) == set(names) | {"reverse", "steering", "doors", "hood", "tailgate", "wipers"}
        else:
            assert set(names) == set(model.clips), (tag, "incomplete action list")
    assert [a["name"] for a in report["animations"]] == names, (tag, "action slots", names)
    assert report["backend"] == "ray", (tag, "backend")
    ref, meta, space = encode.encode(model, motions, options, display.writer(options))
    other = Tile(ref)
    tile = Tile(image(Path(java_dist) / "ModelCore.zip", tag))
    unit, centre = report["unit"], np.array(report["centre"])
    assert tile.head["clips"] == other.head["clips"] == len(motions)
    assert int((tile.owners() >= 0).sum()) == report["primitives"]
    for key in ("pitch", "yaw", "spin", "texture", "style", "opacity", "light"):
        assert tile.head[key] == other.head[key], (tag, key)
    grid = np.arange(-44, 45, 2.0) + .013
    points = np.stack(np.meshgrid(grid, grid), -1).reshape(-1, 2)
    counts = dict(both=0, sourceOnly=0, javaOnly=0, colourOrGlow=0, coplanar=0,
                  depthOutsideTolerance=0, sameDepthOutlierInPython=0, depthOnDifferentPrimitive=0,
                  differentPrimitive=0, samePrimitiveDifferentNormal=0, sameSurfaceColour=0, javaVsPythonBlend=0,
                  pythonTileOnly=0, javaVsPythonOnly=0, javaVsPythonColour=0, javaVsPythonDepth=0,
                  javaVsPythonNormal=0, maxDecodedDepthDelta=0.)
    max_corner = max_pose = 0.
    samples = 0
    # The rover's two encoders use different rigid groups, coordinate scales
    # and wheel sampling windows. Check all disputed rays against the original.
    check_edges = tag == "trail_rover" and "import_clips" in options
    if check_edges:
        counts["sourceEdgesChecked"] = 0
    for k, motion in enumerate(motions):
        clip = tile.clip(k)
        for key in ("rate", "mode"):
            assert clip[key] == other.clip(k)[key], (tag, key)
        phases = set(np.linspace(0, 1, 17)) | {0., .29, .57}
        if motion.period:
            phases.update(t / motion.period for t in motion.knots if 0 <= t <= motion.period)
            phases.update(max(0., t - 1e-6) / motion.period for t in motion.breaks if t <= motion.period)
        max_pose = max(max_pose, pose_error(tile, model, motion, k, sorted(phases), report))
        for phase in sorted(phases):
            samples += 1
            audit_index(tile, k, phase)
            clock = 3 * k + phase
            source = Scene.posed(model, motion, phase * motion.period, encode.THIN / unit, clock)
            baked = decoded_scene(tile, k, phase, clock)
            # Use the independently encoded reference clock for authored flipbooks.
            animated = [t for t in model.textures if t.frames > 1]
            if animated:
                pages = other.texture_pages(clock / 1200)
                for index, tex in enumerate(model.textures):
                    if tex.frames <= 1:
                        continue
                    pixels, x, _, height, soft = source.images[index]
                    match = [page for page, (frames, _, fps, _, _) in zip(pages, other.head["books"])
                             if frames == tex.frames and fps == max(1, round(tex.fps * 4)) / 4]
                    assert match and len(set(match)) == 1, "Ambiguous reference flipbook"
                    source.images[index] = pixels, x, match[0] * height, height, soft
            # BVH order is free. Match all visible oriented corner sets one-to-one.
            for a, b in ((source.centre, baked.centre), (source.points, baked.points)):
                assert len(a) == len(b), (tag, "geometry count")
            owner = {}
            for vertices in (3, 8):
                ids = baked.item if vertices == 8 else baked.name
                expected_ids = source.item if vertices == 8 else source.name
                candidates = np.array([p for p in cloud(baked) if len(p) == vertices])
                for source_id, src in zip(expected_ids, (p for p in cloud(source) if len(p) == vertices)):
                    errors = np.abs((src - centre) * unit - candidates).max((1, 2))
                    i = errors.argmin()
                    max_corner = max(max_corner, float(errors[i]))
                    candidates[i] = np.inf
                    owner[ids[i]] = source_id
            if phase not in (0., .29, .57):
                continue
            gui = Gui(tile, clock, centre=centre, unit=unit)
            start, ray = gui.rays(points)
            hits = source.trace(start, ray)
            e = hits.nearest()
            actual = baked.trace((start - centre) * unit, ray)
            reference = decoded_scene(other, k, phase, clock).trace((start - space["centre"]) * meta["unit"], ray)
            a, b = actual.nearest(), reference.nearest()
            if baseline:
                # Keep camera, source rays, phase and reference fixed across both Java builds.
                origin = (start - old_meta["centre"]) * old_meta["unit"]
                old_hit = decoded_scene(baseline, k, phase, clock).trace(origin, ray).nearest()
                same = old_hit[0] & b[0]
                previous["both"] += int(same.sum())
                previous["javaOnly"] += int((old_hit[0] & ~b[0]).sum())
                previous["pythonOnly"] += int((b[0] & ~old_hit[0]).sum())
                previous["colourOrGlow"] += int((same & ((abs(old_hit[2] - b[2]).max(1) > .01) |
                                                        (old_hit[4] != b[4]))).sum())
            rgb_a, alpha_a = actual.blend()
            rgb_b, alpha_b = reference.blend()
            blend_diff = (abs(rgb_a - rgb_b).max(1) > .01) | (abs(alpha_a - alpha_b) > .01)
            counts["javaVsPythonBlend"] += int(blend_diff.sum())
            common = e[0] & a[0]
            diff = common & (((np.abs(e[2] - a[2])).max(1) > .01) | (e[4] != a[4]))
            tied = np.bincount(hits.ray[hits.tied(ray, .003 / unit)], minlength=len(ray)) > 1
            switched = np.array([owner.get(idx, -1) for idx in a[5]]) != e[5]
            rotated = (e[3] * a[3]).sum(1) < .999
            counts["differentPrimitive"] += int((diff & switched).sum())
            counts["samePrimitiveDifferentNormal"] += int((diff & ~switched & rotated).sum())
            counts["sameSurfaceColour"] += int((diff & ~switched & ~rotated).sum())
            counts["both"] += int(common.sum())
            counts["sourceOnly"] += int((e[0] & ~a[0]).sum())
            counts["javaOnly"] += int((a[0] & ~e[0]).sum())
            counts["colourOrGlow"] += int(diff.sum())
            counts["coplanar"] += int((diff & tied).sum())
            normal_depth = abs((e[3][common] * ray[common]).sum(1))
            depth = abs(e[1][common] * unit - a[1][common]) * normal_depth
            tolerance = report["pose"]["tolerance"] + .02
            counts["depthOutsideTolerance"] += int((depth > tolerance).sum())
            counts["depthOnDifferentPrimitive"] += int(((depth > tolerance) & switched[common]).sum())
            py_depth = abs(e[1][common] - b[1][common] / meta["unit"]) * unit * normal_depth
            counts["sameDepthOutlierInPython"] += int(((depth > tolerance) & (py_depth > tolerance)).sum())
            pair = a[0] & b[0]
            projection = abs((a[3][pair] * ray[pair]).sum(1))
            gap = abs(a[1][pair] - b[1][pair] * unit / meta["unit"]) * projection
            counts["maxDecodedDepthDelta"] = max(counts["maxDecodedDepthDelta"], float(gap.max(initial=0.)))
            counts["javaVsPythonDepth"] += int((gap > 2 * tolerance).sum())
            normal_diff = (a[3][pair] * b[3][pair]).sum(1) < .999
            counts["javaVsPythonNormal"] += int(normal_diff.sum())
            counts["pythonTileOnly"] += int((b[0] & ~a[0]).sum())
            counts["javaVsPythonOnly"] += int((a[0] & ~b[0]).sum())
            colour_diff = pair & ((np.abs(a[2] - b[2]).max(1) > .01) | (a[4] != b[4]))
            counts["javaVsPythonColour"] += int(colour_diff.sum())
            if check_edges:
                disputed = diff | colour_diff | blend_diff
                disputed[pair] |= (gap > 2 * tolerance) | normal_diff
                disputed[common] |= (depth > tolerance) | (py_depth > tolerance)
                indices = np.flatnonzero(disputed)
                check_source_edges(source, start, ray, gui, indices, tolerance / unit, [
                    ((tag, motion.name, phase, "java"), a, unit, rgb_a, alpha_a),
                    ((tag, motion.name, phase, "python"), b, meta["unit"], rgb_b, alpha_b)])
                counts["sourceEdgesChecked"] += len(indices)
    assert max_corner <= report["pose"]["tolerance"] + .02, (tag, max_corner)
    assert counts["sourceOnly"] == counts["javaOnly"] == 0, (tag, counts)
    assert counts["pythonTileOnly"] == counts["javaVsPythonOnly"] == 0, (tag, counts)
    strict_match = (counts["javaVsPythonColour"] == counts["javaVsPythonDepth"] == counts["javaVsPythonNormal"] == 0
                    and counts["depthOutsideTolerance"] == counts["sameDepthOutlierInPython"]
                    and counts["javaVsPythonBlend"] == 0)
    if strict or not check_edges:
        assert counts["javaVsPythonColour"] == counts["javaVsPythonDepth"] == counts["javaVsPythonNormal"] == 0, (tag, counts)
        assert counts["depthOutsideTolerance"] == counts["sameDepthOutlierInPython"], (tag, counts)
        assert counts["javaVsPythonBlend"] == 0, (tag, counts)
    return dict(strictMatch=strict_match, sourceEdgeBoundDataUnits=report["pose"]["tolerance"] + .02 if check_edges else None,
                actions=names, baselineVsPythonOnSameRays=previous if baseline else None, maxPoseDataUnits=max_pose, size=[tile.width, tile.height], pythonSize=list(ref.size), primitives=tile.primitives,
                instances=tile.count, checkedPoses=samples, maxCornerDataUnits=max_corner,
                unitDelta=abs(unit - meta["unit"]), centreDelta=float(abs(centre - space["centre"]).max()),
                rays=counts, ratio=counts["colourOrGlow"] / max(1, counts["both"]),
                reportError=report["pose"]["max_error"])


def outfits(project, java_dist):
    result = {}
    with zipfile.ZipFile(java_dist / "ModelCore.zip") as archive:
        for meta, png in wardrobe.build(project):
            tag = meta["id"]
            java = np.asarray(Image.open(io.BytesIO(
                archive.read(f"assets/modelcore/textures/wardrobe/{tag}.png"))).convert("RGBA"))
            reference = np.asarray(Image.open(io.BytesIO(png)).convert("RGBA"))
            assert java.shape == reference.shape == (256, 256, 4)
            changed = np.any(java != reference, axis=2).ravel()
            n, frames = meta["cubes"], meta["frames"]
            start = wardrobe.HEADER + wardrobe.FACE_STRIDE * n
            stride = wardrobe.BOUNDS + wardrobe.POSE_STRIDE * n
            end = start + stride * frames
            a, b = (x.reshape(-1, 4)[start:end].reshape(frames, stride, 4) for x in (java, reference))
            result[tag] = dict(checkedFrames=frames, cubes=n, differentTexels=int(changed.sum()),
                               headerOrMaterial=int(changed[:start].sum()), differentFrames=int(
                                   (a != b).any(axis=(1, 2)).sum()), artOrPadding=int(changed[end:].sum()))
            assert not changed.any(), (tag, result[tag])
    return result


def gpu_compare(java_dist, python_pack, tags, clothing):
    java_dist, python_pack = Path(java_dist), Path(python_pack)
    java_pack, py_pack = gl.Pack(java_dist / "ModelCore.zip"), gl.Pack(python_pack)
    programs = {
        "text java": java_pack.program("text", ("IS_GUI",)),
        "text python": py_pack.program("text", ("IS_GUI",)),
    }
    with tempfile.TemporaryDirectory(prefix="modelcore-java-gpu-") as work:
        return render(Path(work), java_dist, python_pack, tags, clothing, programs)


def probe_pixels(work, programs, jobs, textures, differences):
    """Replay exactly the differing rays. Instrument copies of the expanded shader only."""
    variants, probes = {}, []
    for name, (vert, frag) in programs.items():
        debug = frag.replace("vec4 labArtwork(", "vec2 probeUV; vec4 labArtwork(").replace(
            "int book=(head>>19)&3;", "probeUV=uv; int book=(head>>19)&3;")
        debug = debug.replace("vec4 labModel(", "int probe=0; vec4 labModel(")
        debug = debug.replace("vec4 labPixel=labDraw();", """vec4 labPixel=labDraw();
        LAB_OUTPUT=vec4(vec3(probe&255,(probe>>8)&255,(probe>>16)&255)/255.,1.);
        return;""")
        for axis in ("start.x", "start.y", "start.z", "ray.x", "ray.y", "ray.z"):
            marker = "vec3 inv=labSafeInv(ray),a=(labLow.xyz-start)*inv"
            assert marker in debug
            ray_debug = debug.replace(marker, f"probe=floatBitsToInt({axis}); "+marker)
            variants[name+axis] = vert, ray_debug.replace(
                "(probe>>16)&255)/255.,1.", "(probe>>16)&255)/255.,float((probe>>24)&255)/255.")
        for kind, expr in {
            "hit": "1+hit.prim+((hit.place>>16)<<20)",
            "depth": "int(round(hit.t*16384.))",
            "uv": "1+int(floor(probeUV.x))+(int(floor(probeUV.y))<<12)",
            "edge": "int(round(fract(probeUV.x)*4095.))+(int(round(fract(probeUV.y)*4095.))<<12)",
            "alpha": "int(round(paint.a*255.))+(1<<8)",
        }.items():
            marker = "vec4 paint=labSurface(hit,ref,head);"
            assert marker in debug and "probeUV=uv;" in debug
            variants[name+kind] = vert, debug.replace(marker, marker+" if(layer==0) probe="+expr+";")
        # Tie-policy control. Only the primitive preference changes, never the acceptance threshold.
        hit = variants[name+"hit"][1]
        assert "i>hit.prim?" in hit
        variants[name+"reverse"] = vert, hit.replace("i>hit.prim?", "i<hit.prim?")
    for job in jobs:
        if job["name"].rsplit("|", 1)[0] not in differences:
            continue
        draw = job["draws"][0]
        for kind in ("hit", "depth", "uv", "edge", "alpha", "reverse",
                     "start.x", "start.y", "start.z", "ray.x", "ray.y", "ray.z"):
            probes.append(dict(job, name=job["name"]+kind, draws=[
                dict(draw, program=draw["program"]+kind, blend=False)]))
    if not probes:
        return []
    _, images, _ = gl.run(variants, textures, probes, work / "probes")
    def info(key, x, y):
        def value(kind):
            r, g, b = map(int, images[key+kind][y, x, :3])
            return r + (g << 8) + (b << 16)
        if not value("hit"):
            return None
        edge = value("edge")
        uv = value("uv")-1
        return dict(primitive=(value("hit") & 1048575)-1, side=value("hit") >> 20,
                    depth=value("depth")/16384, uv=[uv & 4095, uv >> 12],
                    fraction=[edge & 4095, edge >> 12], alpha=value("alpha") & 255,
                    tie=value("hit") != value("reverse"))
    result = []
    for key, coords in differences.items():
        tag, seconds = key.split("|")
        clock = float(seconds)
        rays = {}
        for kind in ("java", "python"):
            tile = Tile(Image.open(textures[f"{tag}-{kind}"]).convert("RGBA"))
            phase = float(np.float32(clock/1200)*np.float32(tile.clip(0)["rate"])) % 1
            scene = decoded_scene(tile, 0, phase, clock)
            def vector(field):
                return np.column_stack([images[key+"|"+kind+field+"."+axis][coords[:, 0], coords[:, 1]]
                                        .copy().view("<f4") for axis in "xyz"])
            start, direction = vector("start"), vector("ray")
            np.testing.assert_allclose(np.linalg.norm(direction, axis=1), 1, atol=1e-5)
            hits = scene.trace(start, direction, near=.01)
            mask, depth, *_ = hits.nearest()
            rays[kind] = [float(z) if m else None for m, z in zip(mask, depth)]
        for i, (y, x) in enumerate(coords):
            a, b = (info(key+"|"+k, x, y) for k in ("java", "python"))
            if not a or not b:
                reason = "coverage"
            elif a["tie"] or b["tie"]:
                reason = "coplanar-candidate"
            elif a["alpha"] < 255 or b["alpha"] < 255:
                reason = "alpha-layer"
            elif a["side"] != b["side"] or abs(a["depth"]-b["depth"]) > .07:
                reason = "surface-change"
            elif a["uv"] != b["uv"]:
                reason = "uv-cell"
            else:
                reason = "shading"
            result.append(dict(frame=key, x=int(x), y=int(y), java=a, python=b, cause=reason,
                               bruteDepth={k: v[i] for k, v in rays.items()}))
    return result


def render(work, java_dist, python_pack, tags, clothing, programs):
    white = work / "white.png"
    Image.new("RGBA", (4, 4), (255, 255, 255, 255)).save(white)
    textures, jobs = {"white": white}, []
    all_tags = [(tag, "item") for tag in tags] + [(tag, "wardrobe") for tag in clothing]
    for tag, folder in all_tags:
        for kind, pack in (("java", java_dist / "ModelCore.zip"),
                           ("python", python_pack)):
            path = work / f"{tag}-{kind}.png"
            with zipfile.ZipFile(pack) as archive:
                path.write_bytes(archive.read(f"assets/modelcore/textures/{folder}/{tag}.png"))
            textures[f"{tag}-{kind}"] = path
            for seconds in (0, .58, 1.73):
                color = (41 / 255, 212 / 255, 128 / 255, 1) if folder == "wardrobe" else (2 / 255, 0, 0, 1)
                quad = gl.quad(20, 20, 420, 230, uv=(0, 0, 1, 1), color=color)
                draw = gl.draw(f"text {kind}", quad,
                               {"Sampler0": f"{tag}-{kind}", "Sampler1": "white", "Sampler2": "white"},
                               gl.gui_blocks(480, 270, seconds), attributes=gl.TEXT)
                jobs.append(dict(name=f"{tag}|{seconds}|{kind}", width=480, height=270, draws=[draw]))
    _, images, _ = gl.run(programs, textures, jobs, work / "gl")
    differences = {}
    rows = {}
    for tag, folder in all_tags:
        for seconds in (0, .58, 1.73):
            a, b = images[f"{tag}|{seconds}|java"], images[f"{tag}|{seconds}|python"]
            assert a[..., 3].any() and b[..., 3].any(), "empty GPU readback"
            coords = np.argwhere((a != b).any(2))
            if len(coords):
                differences[f"{tag}|{seconds}"] = coords
            rows[f"{tag}@{seconds}"] = dict(differentPixels=int((a != b).any(2).sum()),
                                            maximumChannelDelta=int(np.abs(a.astype(int) - b.astype(int)).max()))
            assert rows[f"{tag}@{seconds}"]["differentPixels"] <= 480 * 270 * .0002, (tag, seconds)
            if folder == "wardrobe":
                assert not rows[f"{tag}@{seconds}"]["differentPixels"], (tag, seconds)
    return dict(renderer="desktop OpenGL offscreen", width=480, height=270, rows=rows,
                pixels=probe_pixels(work, programs, jobs, textures, differences),
                note="Offscreen readback measures differences "
                     "instead of claiming pixel identity.")


def main():
    if not __debug__:
        raise RuntimeError("Equivalence checks require Python assertions")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", type=Path, default=ROOT)
    parser.add_argument("--java-dist", type=Path, required=True)
    reference = parser.add_mutually_exclusive_group()
    reference.add_argument("--python-pack", type=Path)
    reference.add_argument("--build-reference", action="store_true",
                           help="Build a temporary GPU reference from the same gallery and public blueprints")
    parser.add_argument("--baseline-dist", type=Path)
    parser.add_argument("--strict", action="store_true",
                        help="Require exact central-ray agreement even at quantised rover edges")
    parser.add_argument("--gpu", action="store_true")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    args.project, args.java_dist = args.project.resolve(), args.java_dist.resolve()
    if args.baseline_dist:
        args.baseline_dist = args.baseline_dist.resolve()
    if args.output:
        args.output = args.output.resolve()
    if args.build_reference and not args.gpu:
        parser.error("--build-reference requires --gpu")
    if args.gpu and not (args.python_pack or args.build_reference):
        parser.error("--gpu requires --python-pack or --build-reference")
    if args.python_pack:
        args.python_pack = args.python_pack.resolve()
    os.chdir(args.project)
    rows = reference_models(args.project)
    reports = json.loads((args.java_dist / "models-report.json").read_text("utf8"))
    selected, models = [], {}
    for model in rows:
        if model.options.get("backend", "ray") != "ray":
            continue
        report, = [row for row in reports if row.get("id") == model.tag and row.get("kind") != "outfit"]
        if model.tag in WAYFARERS and "import_clips" in model.options:
            native, = [row for row in reports if row.get("id") == model.tag + ".native"]
            assert report["native_variant"] == native["id"] and native["backend"] == "native", model.tag
            assert [a["name"] for a in native["animations"]] == model.options["import_clips"], (model.tag, "Native slots")
        models[model.tag] = decoded(args.java_dist, model.tag, model.options, report, args.baseline_dist, args.strict)
        if not models[model.tag]["strictMatch"]:
            print(f"{model.tag}: strict comparison failed. Bounded source-edge check passed.", file=sys.stderr)
        selected.append(model.tag)
    assert selected, "No Ray models compared"
    result = dict(models=models, outfits=outfits(args.project, args.java_dist))
    if args.build_reference:
        # The ordinary Python gallery does not import the paired Native blueprints.
        # Reuse the explicit reference list above without modifying the project or
        # contaminating the JSON written to stdout with build progress.
        with tempfile.TemporaryDirectory(prefix="modelcore-reference-") as temp:
            folder = Path(temp)
            with redirect_stdout(sys.stderr):
                make_pack.write_gallery(args.project, folder, make_pack.find_client(args.project), rows)
            make_pack.validate_artifacts(folder)
            result["gpu"] = gpu_compare(args.java_dist, folder / make_pack.PACK, selected, result["outfits"])
    elif args.gpu:
        result["gpu"] = gpu_compare(args.java_dist, args.python_pack, selected, result["outfits"])
    rendered = json.dumps(result, ensure_ascii=False, indent=2)
    if args.output:
        args.output.write_text(rendered + "\n", "utf8")
    print(rendered)


if __name__ == "__main__":
    main()
