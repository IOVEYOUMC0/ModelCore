# Ray fragment optimization and offscreen validation

[简体中文](../zh-CN/ray-patch.md) · [Rendering](rendering.md) · [Building](building.md)

Rebuild the plugin or CLI, regenerate the 26.3 resource pack with Ray enabled, deploy it and reload the client pack. Replacing the server JAR alone leaves the old shaders loaded on clients. Native-only packs do not use these shaders. Regenerate the separate Iris demo pack if you use it.

## Shader changes

- [trace.glsl](../../pack/shaders/trace.glsl) reads rotation data only for candidates that need a local transform. Outlines stop at the first covered surface after testing box face visibility and alpha cutouts on boxes and triangles.
- The [GUI](../../pack/shaders/gui_fragment.glsl) and [world](../../pack/shaders/world_fragment.glsl) passes share material, lighting and normal decoding. Emissive, ambient and depth-only passes skip normal reconstruction. Directional lighting retains the handling of mirrored geometry and the back of single-face sheets.
- Translucent world models still shade and composite each contributing layer. Dithering selects which layer supplies depth. Iris shadows use the same depth rule.

## Measurements

The baseline was the local shader directory before merging these changes. On Intel RaptorLake-S Mobile, OpenGL 4.5.0, driver 32.0.101.7085, the offscreen comparison covered 453 views and 5,967,926 pixels. Every view contained visible pixels. RGBA8 results and depth readbacks for depth-enabled views were identical.

| Pass | Views | Original explicit reads | Updated | Reduction |
| --- | ---: | ---: | ---: | ---: |
| GUI text | 220 | 36,092,608 | 31,803,493 | 11.88% |
| World items | 187 | 30,677,611 | 26,884,911 | 12.36% |
| Outlines | 46 | 7,787,099 | 5,023,481 | 35.49% |
| Total | 453 | 74,557,318 | 63,711,885 | 14.55% |

Instrumentation counts explicit `texelFetch` calls in the final surviving fragment per pixel. It excludes discarded and overwritten fragments and cannot predict texture cache behavior, bandwidth or frame rate. Many reference views use emissive materials. In the separate directional-light group, GUI and world item reads fell by 4.86% and 4.66% respectively.

ShaderC compilation and SPIR-V interface reflection passed for 37 affected pipeline instances in each of four configurations, covering both depth conventions and 26.3 packs with and without Mesh. These checks leave Vulkan device pipeline creation, Iris client translation and in-game frame rates unverified.

## Reproduction

Use JDK 25, Python, NumPy, Pillow and an OpenGL 4.5 driver. Set `JAVA_HOME`, `MODELCORE_CLIENT_JAR` pointing to the vanilla 26.3 client JAR, and `MODELCORE_RUNTIME_ROOT` containing `1.21.11/runtime.json`. Its `classpath` must include LWJGL, GLFW, OpenGL, platform natives and Gson. The offscreen harness uses integer attribute pointers for UV1 and UV2 because the tested driver misread overlay coordinates with direct state access.

Run these commands from the repository root. The first uses the pre-merge shader folder and requires a new report file. The second requires a pack built with `menu_thumbnail` enabled on all three Wayfarers models.

```sh
python tools/bench/ray_compare.py path/to/before/pack/shaders --report ray-comparison.json
python tools/bench/menu_gpu.py path/to/ModelCore.zip --scale 3
python -m unittest discover -s tests -p test_ray_shading.py
```

The menu benchmark draws only the selected 90×90 portrait and three 36×36 cards at a fixed time of 0.37 seconds. It alternates the three strategies, discards 10 warmup draws per strategy, then records 100 GPU samples each. It also checks each region of the mixed page against the corresponding dynamic or static region pixel by pixel.
