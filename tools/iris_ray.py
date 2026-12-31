"""Build an opt-in Iris reference shader pack for ModelCore V5 world items.

Run python tools/iris_ray.py PATH/TO/ModelCore-Ray.zip and select the ZIP
under Iris in addition to the normal resource pack. This independent demo
renders Ray world entities and their shadows on terrain. Other shader packs
must explicitly integrate the same passes. It does not implement Mesh.

Iris's public frameTimeCounter runs on a local clock. Looping motion and
texture playback can drift or restart on shader reload. Server-timed starts
and one-shot playback are unsupported. Use paused phases for comparisons.
"""

import argparse
import re
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


SHADERS = Path(__file__).resolve().parents[1] / "pack" / "shaders"

VERSION = "#version 330 compatibility\n"

HEADER = """
#define LAB_ATLAS gtexture
uniform sampler2D gtexture;
mat4 labProjection, labModelview;
#ifndef MC_SHADOW
// Both ordinary entities and traced surfaces use the same simple two lights.
float mcDiffuse(vec3 normal) {
    float a = max(0., dot(normal, normalize(vec3(.2, 1., -.7))));
    float b = max(0., dot(normal, normalize(vec3(-.2, 1., .7))));
    return min(1., .4 + .6 * (a + b));
}
#endif
"""

VERTEX = HEADER + """
uniform float frameTimeCounter;
vec3 labPosition, labNormal;
vec4 labColor;
vec2 labUv;
float labTime;
out vec2 mcUV, mcLight;
out vec4 mcColor;
#include <modelcore:world_vertex.glsl>
void main() {
    labPosition = gl_Vertex.xyz;
    labNormal = gl_Normal;
    // The original tint carries V5 playback state. Never bake lighting into it.
    labColor = gl_Color;
    mcColor = gl_Color;
#ifndef MC_SHADOW
    mcColor.rgb *= mcDiffuse(labNormal);
#endif
    labUv = gl_MultiTexCoord0.xy;
    labProjection = gl_ProjectionMatrix;
    labModelview = gl_ModelViewMatrix;
    labTime = fract(frameTimeCounter / 1200.);
    mcUV = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    mcLight = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
    gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
    labCheckProxy();
#ifdef MC_SHADOW
    // The orthographic branch in world_vertex assumes reverse Z. Iris
    // supplies a forward-Z shadow projection to a compatibility program.
    if ((int(labCamera.w) & 1) != 0) labCamera.xyz *= -1.;
#endif
}
"""

FRAGMENT = HEADER + """
#ifndef MC_SHADOW
uniform sampler2D lightmap;
#endif
in vec2 mcUV, mcLight;
in vec4 mcColor;
#ifndef MC_SHADOW
vec3 labLayerLight(vec4 paint, vec3 normal, int mode) {
    vec3 rgb = paint.rgb * textureLod(lightmap, mcLight, 0.).rgb;
    return mode == 1 ? rgb : rgb * mcDiffuse(normal);
}
#else
#define LAB_DEPTH_ONLY
#endif
#include <modelcore:world_fragment.glsl>
/* DRAWBUFFERS:0 */
void main() {
    labProjection = gl_ProjectionMatrix;
    labModelview = gl_ModelViewMatrix;
    vec4 color;
    if (labTile.w != 0) {
        vec3 point;
        if (!labWorld(point, color)) discard;
        gl_FragDepth = labDepth(point);
    } else {
        gl_FragDepth = gl_FragCoord.z;
        color = texture(gtexture, mcUV) * mcColor;
#ifndef MC_SHADOW
        color *= texture(lightmap, mcLight);
#else
        if (color.a < .1) discard;
#endif
    }
    gl_FragData[0] = color;
}
"""

TERRAIN_VERTEX = """
out vec2 mcUV, mcLight;
out vec4 mcColor;
#ifndef MC_SHADOW
uniform mat4 gbufferModelViewInverse;
uniform mat4 shadowProjection;
uniform mat4 shadowModelView;
out vec3 mcShadow;
#endif
void main() {
    mcUV = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
    mcLight = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
    mcColor = gl_Color;
    vec4 view = gl_ModelViewMatrix * gl_Vertex;
    gl_Position = gl_ProjectionMatrix * view;
#ifndef MC_SHADOW
    vec4 clip = shadowProjection * shadowModelView * gbufferModelViewInverse * view;
    mcShadow = .5 + .5 * clip.xyz / clip.w;
#endif
}
"""

TERRAIN_FRAGMENT = """
in vec2 mcUV, mcLight;
in vec4 mcColor;
uniform sampler2D gtexture;
#ifndef MC_SHADOW
const int shadowMapResolution = 2048;
const float shadowDistance = 32.0;
uniform sampler2D lightmap;
uniform sampler2D shadowtex0;
in vec3 mcShadow;
#endif
/* DRAWBUFFERS:0 */
void main() {
    vec4 color = texture(gtexture, mcUV) * mcColor;
#ifndef MC_SHADOW
    color *= texture(lightmap, mcLight);
    if (all(lessThan(abs(mcShadow - .5), vec3(.5))) &&
        mcShadow.z - .0003 > texture(shadowtex0, mcShadow.xy).r)
        color.rgb *= .55;
#else
    if (color.a < .1) discard;
#endif
    gl_FragData[0] = color;
}
"""


def expand(source, chain=(), allowed=None):
    """Use this checkout's protocol and traversal, avoiding a second GLSL fork."""
    if allowed is None:
        allowed = {s + ".glsl" for s in (SHADERS / "includes.txt").read_text("utf8").splitlines() if s}

    def include(match):
        name = match[1]
        if name not in allowed or not re.fullmatch(r"(?:[a-z0-9_]+/)*[a-z0-9_]+\.glsl", name):
            raise ValueError(f"Unknown ModelCore shader include: {name}")
        if name in chain:
            raise ValueError("Cyclic shader include: " + " -> ".join((*chain, name)))
        return expand((SHADERS / name).read_text(encoding="utf-8"), (*chain, name), allowed)

    # Iris links varyings by name. Fixed locations belong to the core shader.
    source = re.sub(r"layout\(location=LAB_LOC_[A-Z]+\) ", "", source)
    return re.sub(r"(?m)^[ \t]*#include[ \t]+<modelcore:([^>\n]+)>[ \t]*$", include, source)


def build(output):
    with ZipFile(output, "x") as pack:
        def write(name, source):
            pack.writestr(ZipInfo("shaders/" + name), source, compress_type=ZIP_DEFLATED)

        for program, shadow, vertex, fragment in (
            ("gbuffers_entities", "shadow_entities", VERTEX, FRAGMENT),
            ("gbuffers_terrain", "shadow", TERRAIN_VERTEX, TERRAIN_FRAGMENT),
        ):
            for extension, source in ((".vsh", vertex), (".fsh", fragment)):
                module = "lib/" + program + extension + ".glsl"
                write(module, expand(source))
                include = f'#include "/{module}"\n'
                write(program + extension, VERSION + include)
                write(shadow + extension, VERSION + "#define MC_SHADOW\n" + include)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="New shader pack ZIP")
    build(parser.parse_args().output)
