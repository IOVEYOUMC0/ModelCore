# Choose a rendering backend

[简体中文](../zh-CN/rendering.md) · [Documentation](README.md)

Use Ray for the postal fox in menus. Prepare a Native world variant for players who may enable shader packs. Keep Mesh for geometry experiments. Both recent client runs produced an empty image. A 26.3 `mixed` pack accepts different backends. Each entry produces the outputs you request.

| Use | Ray | Native | Mesh (experimental) |
|---|---|---|---|
| 3D catalog GUI | Yes | No | No |
| Hand, inventory, item frames, drops and world displays | Yes | Yes | Compiles, display check failed |
| Boxes, triangles, rotations and shear | Yes | Boxes expressible as vanilla elements | Static geometry |
| Skeletal motion | Client sampling | Optional rigid groups in the world | None |
| Animated textures | V5 per-texture rates and optional baked interpolation | Vanilla PNG animation clock | Static materials |
| Lighting | Directional, ambient, emissive and per-face emission | Directional with [per-element light floors](models.md#native-light) | Same as Ray |
| Glowing outline | Default animation clock | Vanilla item silhouette | Actual geometry |
| Requires ModelCore core shaders in the world | Yes | No | Yes |

Inspect `models-report.json` or run `/modelcore catalog info post_fox`. The Python reference exposes `backends.capabilities(name)`. For an all-Native project, build a complete `native-only` directory for the [target release](building.md#targets). This profile rejects non-Native entries and retains tracks, the report and the receipt. The CLI `native` subcommand exports only an item resource pack. It omits Ray headers, Mesh descriptors and the shader-dependent GUI and wardrobe.

[Player preferences](commands.md) affect previews that consult the selection. With a shader pack active, try compatibility mode and verify Native variants and thumbnails before deployment. The cross fixture covered about 4.90% of the frame in Native and 4.94% in Ray. With Mesh the carrier arrived, but no geometry was visible on Vulkan or OpenGL. Discard empty-frame timings when choosing a backend.

## Trace the rendering path

Use `/mcore admin paths` to locate the project and deployment. Run `/mcore admin status rendering` to check the active transport, bundle size, distances and Native sampling settings. Restart after changing global range or sampling options in [settings/rendering.yml](../../plugin/src/settings/rendering.yml). Compare two viewers at different positions on the [shared QA server](qa.md).

| Symptom | Where to look |
|---|---|
| A menu and a tooltip frame the model differently | [MenuCarrier](../../plugin/src/lab/modelcore/render/menu/MenuCarrier.java) encodes the viewport, camera, phase and selection. [PreviewSprites](../../plugin/src/lab/modelcore/render/menu/PreviewSprites.java) reuses untinted components and thumbnails within one catalog generation |
| One viewer cannot see a model | Check chunk delivery and pack readiness, then [visibility settings](configuration.md) and [DeliveryPolicy](../../plugin/src/lab/modelcore/render/packet/DeliveryPolicy.java). Radius and vertical limits use the model origin. Only existing viewers receive the exit margin. Bukkit entities use server tracking |
| A visible model updates less often | [ViewerPlan](../../plugin/src/lab/modelcore/ViewerPlan.java) ranks displays per connection. Native [sampling and sleep](../../plugin/src/lab/modelcore/render/motion/MotionSettings.java) also apply. [Near and far pose caches](../../plugin/src/lab/modelcore/render/motion/NativePoseFrame.java) rebuild display transforms when the parent changes |
| A shader change differs between pack builders | Java and Python read the [same include list](../../pack/shaders/includes.txt). See [gui/](../../pack/shaders/gui/) for camera, viewport, lighting and selection and [world/placement.glsl](../../pack/shaders/world/placement.glsl) for world placement. Register each new include and rebuild the complete pack |

<a id="shader-box"></a>

## A box appears with shaders on

If the model looks right in the menu but turns into a box in the world, disable your shader pack. If that fixes it, check whether you built a Native variant. If both views fail, check the active ZIP, resource pack order and [versions](compatibility.md) first.

1. The [postal fox blueprint](../../blueprints/wayfarers/post_fox.ui.json) already enables `"native_variant": "motion"`. Build the default project to get `post_fox` and `post_fox.native`. Avoid a second entry in the gallery.
2. For a separate empty project, copy [post_fox.bbmodel](../../blueprints/wayfarers/post_fox.bbmodel) to `blueprints/post_fox.bbmodel`. Save the complete file below beside it as `post_fox.ui.json`. The `native_frames` field is optional.
3. [Build](building.md) for 26.3 `mixed`, [deploy the entire directory](configuration.md), update the players' resource pack and confirm loading. A lone `models.tsv` lacks the rigid tracks. Re-enable the shader pack and run the commands below. Watch the tail move, then clear the display.

```json
{"import_clips":["idle"],"native_variant":"motion","native_frames":10}
```

```text
/modelcore catalog info post_fox.native
/modelcore world place post_fox.native idle
/modelcore world clear
```

The server cannot detect shader settings. Before spawning, a plugin can request `ModelDisplay.Renderer.NATIVE` through `worldModel`. A missing variant returns an empty result. See [world displays](world-displays.md) for per-player selection and [compatibility](compatibility.md) for vanilla controls and eight tested shader packs.

## Native geometry and motion

`"backend": "native"` turns geometry into vanilla item elements with `from`, `to` and a pivot. Each cuboid can have one Euler rotation in 26.3. Java clamps source half extents to at least 0.003 author pixels before scaling. Static art is cropped, edged with 2 extra texels and assigned new UVs. Vanilla faces omit custom model data tint indices. UVs can turn in 90° steps. Animated textures require an external PNG and matching `.png.mcmeta`. If a ribbon disappears from behind, check the [two-sided plane option](models.md#decorations-with-one-textured-face) `native_double_sided_planes`.

Triangles, reflections or negative determinants, shear, bone transforms that cannot be decomposed, ambient-only lighting and `world.stretch` cannot be reproduced directly. Find the node in the diagnostic, split it into rigid boxes with positive scale or keep the source model on Ray. Set `"animation":"static"` for a still export.

With `native_motion` enabled, `NativeMotion.plan` compares transforms relative to the first visible pose and visibility changes across all chosen clips. The exporter rejects hidden states it cannot represent. Cubes that move together can share one `ItemDisplay`. A branching rig can approach one per moving bone. Groups share a timeline for each clip. The Python reference is `native_dynamic.plan(model, motions, options)`.

- `PARTS` interpolates multiple parts. Prefer it up close. By default a model may use 64 parts. Updates run every 2 ticks within 24 blocks, every 4 ticks out to 48 blocks and stop beyond that, with hysteresis at the thresholds.
- `FRAMES` bakes eligible closed loops at normal speed into discrete poses on one entity in 26.x. Pausing, changing speed or selecting an ineligible clip restores parts. The client still draws all layers. Measure [frame rate](performance.md) separately from bandwidth.
- `RAY` lets a compatible viewer see the same packet display through the 26.3 dual output and working core shaders. Extra representations also count toward quotas.

`display-transport` selects delivery. `auto` tries CraftEngine, Paper packets and Bukkit entities in order. Packet mode checks chunk delivery, pack readiness and visibility. A new viewer receives the full state. Later updates send changes and required interpolation triggers. Small moves use deltas and large moves use absolute positions. Adjacent models can share a submission. A departing viewer receives a removal list per model. Each connection still receives the bytes.

The Paper main thread processes a due queue per world. Bukkit checks actual trackers. Packet mode refreshes viewers each tick. Empty audiences skip full pose updates. All viewers of a display share one logical clock. Adjacent instances with the same rig, clip, phase and parent transform can share immutable poses. See [quotas, visibility and retirement](world-displays.md).

## Ray color, depth and outlines

[GUI](dialog.md) and world carriers encode animation state in color channels. The shader recognizes the marker, reads poses and textures, traverses a bounding volume hierarchy (BVH) and writes the color and depth of the surface hit. The layered path in the [world fragment shader](../../pack/shaders/world_fragment.glsl) samples up to 6 layers. It composites by opacity and selects depth with a 4×4 Bayer threshold. For missing transparent faces, simplify overlapping surfaces and compare viewing angles.

In 26.3, `ItemFeatureRenderer.prepareOutlineSubmit` overwrites the tint with the outline color. With only position, color and UV0, the outline pass cannot recover the 24-bit animation state. Ray outlines use clip 0, default speed and start tick 0. Pausing, changing speed or switching clips can put them out of sync. Prefer Native for synchronized outlines.

## How Mesh reconstructs vertices

The [raster path](../../pack/shaders/raster.glsl) reserves 4×6 texels per face. The south and east basis faces map 2×2 UV rectangles to the top-left descriptor and top-right basis blocks. A descriptor holds a 16-bit signature, 2 lighting bits and two signed 3-bit offsets into a 2×2 vertex record. A record contains three signed fixed-point coordinates, signed 11-bit UV deltas and a normalized normal in three signed bytes. Ordinary items exit at the signature check.

The 8 vertices of both faces already carry CPU-baked item and display transforms, rotation, translation and nonuniform scale. The vertex shader identifies roles by UV, recovers the affine transform by centered least squares, transforms normals by its inverse transpose and retains ordinary projection. Negative source scales reverse winding before storage. A negative carrier determinant swaps opposite corners. Mirroring was checked off screen only. Public display options reject negative scale.

The vertex stage needs `GL_KHR_shader_subgroup_basic` and `GL_KHR_shader_subgroup_ballot`. Subgroup sizes range from 8 to 128. Each element occupies 8 consecutive lanes. The shader checks roles, lighting agreement, finite inputs, conditioning and fit residuals without relying on `gl_VertexIndex`. Composer adds missing `enable` directives after `#version`, deduplicates them and rejects explicit `disable`. Without the extensions, Mesh carriers are clipped. Lane ordering still needs testing on each driver.

Mesh shares the Ray vertex color tag and computes material color separately. Directional light uses the stored normal and white material. Ambient light preserves the lightmap. Emissive mode uses white vertex and lightmap terms. Vanilla fragment processing handles dye, overlays, fog and `ColorModulator`.

## Shader pack experiment and references

When Iris takes over world items, a regular entity program can multiply the proxy texture by its tint and cast a box shadow. The `gbuffers_entities.glsl` programs in Complementary Reimagined r5.10 and BSL 10.1.10, BSL's `gbuffers_entities_translucent.glsl` and both `shadow.glsl` programs lack Ray intersection logic. Integration must address the main pass, depth, normals, materials, transparency and shadows. Mesh needs vertex and outline paths too.

From the repository root, use Python to generate a separate test shader pack. Pick an unused filename. Select it in Iris alongside the regular ModelCore resource pack.

```text
python -B -X utf8 tools/iris_ray.py ModelCore-Ray.zip
```

The [demo](../../tools/iris_ray.py) covers V5 Ray world entities and shadows on terrain. `frameTimeCounter` uses a local client clock. Loops and textures can drift or restart after reload. Compare paused phases. Server-timed starts, `ONCE` and Mesh are unsupported. Other shader packs need individual integration. A client extension is a separate research option. The vanilla path requires none.

- The Iris 26.3 branch at `671a5c87747d33983d7ed659461a64f46dfcb1f0` provided `IrisRenderingPipeline.shouldOverrideShaders`, `MixinShaderManager_Overrides` and `IrisPipelines` for tracing item and shadow routing. The tested Iris 1.11.7 release is recorded separately.
- BetterModel `16bd997cf066d184bd9da1dc0de215bdad2feec9` informed the decision to skip updates without viewers. Historical `javap` notes on ModelEngine R4.2.0 show `DisplayRendererImpl` creating displays per rendered bone entry, `ActiveModelImpl.tick()` skipping untracked animation and `DualTicker` separating synchronous and asynchronous work. ModelCore implements its own delivery and lifecycle management.
