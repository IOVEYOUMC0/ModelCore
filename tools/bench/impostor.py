"""Offline SC-18. One public rigid pose, actual Native LOD geometry, optional eight-direction cards.
Usage: python tools/bench/impostor.py build/impostor-trial (new output directory).
"""
import argparse
import json
import shutil
import subprocess
from pathlib import Path
from zipfile import ZipFile

import numpy as np
from PIL import Image

import gl

ROOT = Path(__file__).resolve().parents[2]
NAME = "tide_coffer"
SIDE = 96
WARM, RUNS, N = 20, 3, 100


def compile_pack(work):
    # No changes or additions to the public sources. Keep project-specific data in the trial.
    project = work / "input"
    models = project / "models"
    models.mkdir(parents=True)
    shutil.copyfile(ROOT / f"blueprints/wayfarers/{NAME}.bbmodel", models / f"{NAME}.bbmodel")
    opts = dict(backend="native", animation="static",
                geometry_lod=dict(enabled=True, hysteresis=2, levels=[dict(distance=16, auto=["root"], max_size=3.75)]))
    (models / f"{NAME}.ui.json").write_text(json.dumps(opts), "utf8")
    subprocess.run([gl.JAVA / "java", "-jar", ROOT / "cli/build/libs/ModelCore-CLI.jar", "build-pack",
                    "--project", project, "--profile", "native-only", "--output", work / "native"], check=True)
    return work / "native/ModelCore.zip"

# Axis-aligned native element sides. Vertices are CCW as seen from outside.
SIDES = dict(east=[5,4,6,7], west=[0,1,3,2], south=[1,5,7,3], north=[4,0,2,6],
             up=[3,7,6,2], down=[0,4,5,1])
SHADERS = {"simple": ("""#version 450
layout(location=0) in vec3 pos; layout(location=1) in vec4 color; layout(location=2) in vec2 uv;
out vec2 coord; out vec4 light;
void main(){gl_Position=vec4(pos,1.0); coord=uv; light=color;}
""", """#version 450
in vec2 coord; in vec4 light; uniform sampler2D image; out vec4 frag;
void main(){vec4 c=texture(image,coord); if(c.a<0.06) discard; frag=c*light;}
""")}


def rotation(angles):
    x,y,z = np.radians(angles)
    a,b,c = np.cos([x,y,z])
    d,e,f = np.sin([x,y,z])
    return np.array([[b*c,c*d*e-a*f,d*f+a*c*e],
                     [b*f,a*c+d*e*f,a*e*f-c*d],[-e,b*d,a*b]])


def mesh(archive, name):
    # Narrow reader for the actual one-texture 26.3 export of the selected sample.
    model = json.loads(archive.read(f"assets/modelcore/models/item/{name}.json"))
    result = []
    for element in model["elements"]:
        corners = np.array([[element["to" if i & bit else "from"][a] for a, bit in enumerate((4,2,1))]
                            for i in range(8)])
        if "rotation" in element:
            r = element["rotation"]
            corners = (corners - r["origin"]) @ rotation([r.get(axis,0) for axis in "xyz"]).T + r["origin"]
        for side, face in element["faces"].items():
            assert face["texture"] == "#d"
            points = corners[SIDES[side]]
            normal = np.cross(points[1] - points[0], points[3] - points[0])
            norm = np.linalg.norm(normal)
            assert norm > 0
            normal /= norm
            u,v,U,V = np.array(face["uv"])/16
            coords = np.roll([[u,V],[U,V],[U,v],[u,v]], -face.get("rotation",0)//90,axis=0)
            for point, uv in zip(points, coords):
                result.append([*point,*uv,*normal])
    return np.array(result)


class Viewer:
    """One independent viewer state. Return the replacement only when the choice changes."""
    def __init__(self):
        self.current = None
        self.changes = 0

    def update(self, distance, angle, *, selected=False, interacting=False, bones=False):
        last = self.current
        if selected or interacting or bones or distance < (18 if last == "full" else 14):
            result = "full"
        elif distance < (30 if isinstance(last,int) else 34):
            result = "lod"
        elif isinstance(last,int) and abs((angle - last * 45 + 180) % 360 - 180) < 25:
            result = last
        else:
            result = int((angle+22.5)//45) % 8
        if result == last:
            return None
        self.current = result
        self.changes += 1
        return result


def check_viewers():
    first, second = Viewer(), Viewer()
    assert first.update(40, 21) == 0 and second.update(40, 24) == 1
    assert first.update(40, 23) is None and second.update(40, 21) is None
    assert first.update(40, 26) == 1
    for flag in ["selected", "interacting", "bones"]:
        assert first.update(40, 26, **{flag:True}) == "full"
        assert first.update(40, 26) == 1
        assert second.changes == 1
    first = Viewer()
    path = [first.update(d,0) for d in [5,16,18,33,34,32,30,29,16,13]]
    assert path == ["full",None,"lod",None,0,None,None,"lod",None,"full"]
    second = Viewer()
    # Full sweep while a precisely anchored observer stays on the same low-detail geometry.
    exact = Viewer()
    for angle in range(361):
        second.update(40,angle)
        exact.update(25,angle)
    assert second.changes==9 and exact.changes==1
    return dict(independent=True, distance_changes=first.changes-1,
                sweep_changes=second.changes-1, geometry_sweep_changes=exact.changes-1)


def project(mesh_data, angle, light):
    cam = rotation([-12, angle, 0])
    projected = mesh_data[:,:3] @ cam
    projected[:,2] = .5 + projected[:,2]*.4
    shade = .45 + .55*np.clip((mesh_data[:,5:8] @ light/np.linalg.norm(light)), 0, 1)
    vertices = np.array([gl.vertex(p, color=(s,s,s,1), uv=uv)
                         for p,s,uv in zip(projected,shade,mesh_data[:,3:5])])
    return vertices


def job(label, vertices, texture, side=SIDE, grid=1, layers=1, timed=False):
    batches = []
    for y in range(grid):
        for x in range(grid):
            for layer in range(layers):
                part=vertices.copy()
                part[:,0]=(part[:,0]+2*x+1-grid)/grid+layer*.04
                part[:,1]=(part[:,1]+2*y+1-grid)/grid-layer*.04
                part[:,2]-=layer*.025
                batches.append(part)
    data=np.concatenate(batches).round(7).flatten().tolist()
    draw=gl.draw("simple",data,{"image":texture},{},attributes={"0":"Position","1":"Color","2":"UV0"},
                 depth=True,blend=False,cull=True)
    return dict(name=label,width=side,height=side,draws=[draw],repeat=WARM+RUNS*N if timed else 1)


def compare(ref,other):
    mask = ref[...,3]>0
    test = other[...,3]>0
    common = mask & test
    rgb = np.abs(ref[common,:3].astype(float)-other[common,:3].astype(float))
    return dict(alpha_diff=int((mask!=test).sum()), overlap=int(common.sum()), rgb_mae=round(float(rgb.mean()),3))


def measure(pack, work):
    checks=check_viewers()
    texture=work/"texture.png"
    with ZipFile(pack) as archive:
        meshes = {"full":mesh(archive, NAME), "lod":mesh(archive, f"native_lod/{NAME}/1/0")}
        texture.write_bytes(archive.read(f"assets/modelcore/textures/item/{NAME}.png"))
    src=meshes["full"][:,:3]
    center=(src.max(0)+src.min(0))*.5
    radius=np.linalg.norm(src-center,axis=1).max()
    for m in meshes.values():
        m[:,:3]=(m[:,:3]-center)*(.92/radius)
    faces={k:len(v)//4 for k,v in meshes.items()}
    assert faces["full"]>faces["lod"]>1
    # Fixed pivot, fixed framing for all eight poses. Flash or zoom caused by fitting each pose is avoided.
    sun=np.array([.75,.8,.5])
    jobs=[job(str(n),project(meshes["full"],n*45,sun),"source") for n in range(8)]
    _, views, _=gl.run(SHADERS,{"source":texture},jobs, work/"bake")
    textures={"source":texture}
    atlas=Image.new("RGBA",(SIDE*4,SIDE*2))
    for name, image in views.items():
        assert image[...,3].any() and not np.concatenate([image[0],image[-1],image[:,0],image[:,-1]])[:,3].any()
        card=Image.fromarray(image)
        path=work/f"card-{int(name)*45:03}.png"
        card.save(path)
        textures[name]=path
        atlas.paste(card,(int(name)%4*SIDE,int(name)//4*SIDE))
    atlas.save(work/"cards.png")
    assert not np.array_equal(views["0"],views["1"])
    card=np.array(gl.quad(-1,1,2,-2,z=.5)).reshape(4,16)
    jobs=[]
    for name, points in {**meshes,"card":None}.items():
        vertices=card if points is None else project(points,0,sun)
        source="0" if points is None else "source"
        for case,side,grid,layers in [("near",192,1,1),("far100",480,10,1),("overlap",192,1,4)]:
            jobs.append(job(case+"_"+name,vertices,source,side,grid,layers,True))
    jobs.append(job("front",card,"0"))
    jobs.append(job("turn",project(meshes["full"],22,sun),"source"))
    jobs.append(job("sun",project(meshes["full"],0,np.array([-.8,.4,-.6])),"source"))
    jobs.append(job("reduced",project(meshes["lod"],0,sun),"source"))
    gpu, images, _=gl.run(SHADERS,textures,jobs,work/"gpu")
    assert np.array_equal(views["0"],images["front"])
    summary=dict(renderer=gpu["renderer"],driver=gpu["version"],warmup=WARM,rounds=RUNS,samples=N,
                 faces=faces,views=checks,png_bytes=sum(textures[str(i)].stat().st_size for i in range(8)),
                 rgba_bytes=SIDE*SIDE*4*8,source_png=texture.stat().st_size,opaque=[int(np.count_nonzero(v[...,3])) for v in views.values()],
                 angle_jump=compare(views["0"],views["1"]),error_22_deg=compare(images["turn"],views["0"]),
                 lighting_change=compare(images["sun"],views["0"]),reduction=compare(views["0"],images["reduced"]),gpu_us={})
    for label, times in gpu["ns"].items():
        if len(times)==1: continue
        assert images[label][...,3].any()
        sample=(times[WARM:]/1000).reshape(RUNS,N)
        summary["gpu_us"][label]=dict(round_p50=np.median(sample,axis=1).round(3).tolist(),
            p50_p95_p99_peak=np.percentile(sample,[50,95,99,100]).round(3).tolist(),
            covered_pixels=int(np.count_nonzero(images[label][...,3])))
    (work/"results.json").write_text(json.dumps(summary,indent=2),"utf8")
    return summary


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("work",type=Path)
    args=parser.parse_args()
    work=args.work.resolve()
    work.mkdir(parents=True)
    print(json.dumps(measure(compile_pack(work),work),indent=2))
