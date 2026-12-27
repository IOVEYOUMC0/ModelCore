[简体中文](MODEL_OPTIONS.md) | [English](MODEL_OPTIONS_EN.md)

# New Model Options

These settings may be placed in a model entry in `pack/gallery.json` or in a sibling `models/<model-name>.ui.json`. Models that omit them keep the existing ray renderer and default clock.

## Lighting

```json
{
  "lighting": "ambient"
}
```

- `directional` is the default. `flat` is accepted as a compatibility alias. GUI previews use the configured preview-light direction, rim, and studio ambient term. World-space rendering uses the vanilla light directions and sampled lightmap.
- `ambient` keeps world-space lightmap colour and the ambient term while removing the per-face directional response. GUI previews retain only the studio ambient term.
- `emissive` bypasses directional light for the whole model. Fog, item overlay colour, and colour modulation still apply. Per-face emissive flags continue to work.

The ray backend has no continuous vertex normals and therefore rejects `smooth`. Smooth interpolation requires per-vertex normals from the mesh backend.

## Compile-time Molang parameters

```json
{
  "molang": {
    "query.health": 20,
    "ysm.head_pitch": 0,
    "variable.phase": 0.25
  }
}
```

`molang` accepts up to 256 named numeric values. They enter ModelCore's Molang evaluator while the resource pack
is built and are baked into that model's motion data, so they do not update at runtime. Build a separate model
ID for every parameter set that must represent a different state, then let the server select the corresponding
compiled ID. `tools/import_external.py --parameter QUERY=VALUE` writes this option automatically and converts a
bare name into `query.<name>`.

The parameter organization is close to BetterModel's named query context. ModelCore currently transports
compile-time parameter sets and precompiled animation variants because its GPU program has no per-tick
server-side function evaluation or return channel.

## External PNG animations

Reference an external `wing.png` from the model and place `wing.png.mcmeta` beside it. This example numbers the four 16×16 cells of a 32×32 PNG from left to right, then top to bottom.

```json
{"animation":{"width":16,"height":16,"frametime":4,"frames":[0,1,{"index":2,"time":8},3],"interpolate":true}}
```

- **Native** supports static models and moving rigid groups. Horizontal and grid layouts become vertical strips with the original order, tick durations and interpolation setting. Instances using the same atlas sprite share its vanilla clock. Pausing the skeleton leaves the texture running. Omit `texture_clock` for Native.
- **Ray** accepts stepped animation by default. For interpolation, set `"bake_texture_interpolation": true` in the model's `.ui.json` to bake RGBA frames at 20 ticks per second. The compiler packs frames into columns to fit the tile. V5 allows three books per model and 255 expanded frames per book. All faces on one cube must use the same clock. In a dual export the Native variant retains the vanilla schedule.
- Omitting both dimensions selects a square with the shorter image edge. Omitting one uses that full image dimension. Frames must tile the sheet exactly. The sheet and sequence each allow 4096 frames. Native frames must fit 4096×4096 and the final strip height must fit 16384 pixels. Atlas and memory limits still apply.
- Only the `animation` section is supported. Embedded Blockbench PNGs bypass external sidecars. Export interpolated textures as external PNGs first. Mesh and Wardrobe require static materials.

## Independent Ray Texture Clock

```json
{
  "texture_clock": {
    "speed": 0.5,
    "start": 0.25,
    "mode": "hold"
  }
}
```

Texture flipbooks no longer follow the world time used by geometry animation directly. Time is measured in seconds, and each flipbook uses its own frame count and V5 frame rate in increments of 0.001 FPS. `speed` is a playback multiplier from 0 through 31.875 in steps of 0.125. `start` is a phase of the complete animation from 0 through 1 and is multiplied by that texture's frame count. `mode` accepts `loop`, `once` (play once, then return to the first frame), and `hold` (play once and remain on the last frame). Speed 0 holds the phase supplied by `start`. Geometry animation remains controlled by the server colour tag, so the two clocks can run, pause and remain at different phases independently. Old v5 data without the feature flag keeps the original speed-1 loop and quarter-FPS precision.

## World Display Contexts

```json
{
  "world": {
    "display": {
      "gui": {"scale": 0.75, "translation": [0, 1, 0]},
      "firstperson_righthand": {"rotation": [0, -20, 0]}
    }
  }
}
```

The supported vanilla contexts are `gui`, `fixed`, `ground`, `head`, `thirdperson_righthand`, `thirdperson_lefthand`, `firstperson_righthand`, and `firstperson_lefthand`. Each context may override only the required fields among `rotation`, `translation`, and `scale`. Scale may be one number or an array of three axis values.

## Static Mesh Backend

```json
{
  "backend": "mesh"
}
```

`ray` is the default backend. With `mesh`, the world item carrier contains one proxy quad per model face. Carrier UVs explicitly select a corner in a 2×2 descriptor block. The descriptor locates a 2×2 vertex record containing raw ItemModel-space position, texture coordinate delta and normal data. The primary carrier face and an east basis face occupy eight vertices. The shader recovers the affine ItemModel, ItemDisplay, rotation, translation and non-uniform scale pose that Minecraft has already baked into incoming vertex positions, then transforms positions and normals before vanilla rasterization, interpolation and depth handling.

The backend remains experimental and has explicit limitations:

- It accepts only static models without periodic animation.
- It replaces only the world item carrier. GUI previews continue to use the shared ray core.
- Directional, ambient, emissive and per-face emissive lighting are supported.
- The vanilla outline path uses the same real vertices instead of tracing the old proxy box.
- `world.stretch` is not supported.
- Mesh requires subgroup ballot/broadcast and eight consecutive lanes per carrier. Extensions use optional `enable`. Composer inserts and deduplicates them but refuses to override a target's explicit `disable`. Without the extensions the pack still loads, while signed Mesh carriers are clipped instead of falling back to visible proxy boxes.
- Each model face adds one proxy quad. Frame rate, shadows, and third-party resource-pack compatibility still require client benchmarks.
- `mesh` does not provide Iris or general shader-pack compatibility. Replacement core programs still require dedicated integration.

## Native Backend

```json
{
  "backend": "native"
}
```

Native folds the unified IR back into real Minecraft item-model elements. It accepts static
boxes, Euler rotations, UV quarter turns and multiple materials. It rejects triangles, shears,
mirrored determinants, zero thickness, emissive faces, `world.stretch`, and non-directional lighting.

Choose a [release](docs/JAVA_COMPILER_EN.md#native-target-versions) with `--target` on Native-only builds or standalone `native` exports. The default is 26.3. On 1.21.x use `item_display: "fixed"` and reserve `world.display.fixed` for the compiler. Versions 1.21.5 through 1.21.10 group rotations outside the single-axis limits into composite layers on the same entity. Each item allows up to 256 layers. Rotated layers require uniform display scaling. These six releases share the block atlas and require animated frame dimensions divisible by 16.

GUI previews use the Ray ID of a dual export. To build a complete server artifact without ModelCore core shaders, use the explicit Native-only profile:

```powershell
java -jar cli/build/libs/ModelCore-CLI.jar build --project . --output build/native-only --profile native-only
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/native-only
```

The profile accepts only `backend=native` models and still emits the server directory, report,
tracks and receipt. Its client ZIP omits ModelCore core shaders, Ray data textures, Mesh descriptors
and GUI/Wardrobe resources. Native motion remains available through `placeNative`. The Python
`--native-only` tool remains a reference entry point, while production builds use the Java CLI.
See [Render backends](docs/RENDER_BACKENDS.md).

### Decorations with one textured face

Vanilla item rendering culls back faces. If a halo or ribbon disappears from one direction, check whether the element has exactly one textured face. Set `"native_double_sided_planes": true` on a Native model or a Ray model with a `native_variant` to show both sides.

The option defaults to false and the compiler reports the number of single-face elements. Enabling it places each such element on its original textured plane and adds a reverse face with matching corner UVs. Pivots, rigid groups, multi-face elements and Ray output stay unchanged. Leave it off for models with intentionally one-sided surfaces.

### Optional single-display poses

For 26.x targets, add `native_frames` to generate an extra vanilla item for each supported loop. A dynamic Native model can use the following options.

```json
{"backend":"native","native_motion":true,"animation":"idle","native_frames":10}
```

A mixed 26.3 pack can generate both Ray and dynamic Native from one input. For a model named `fish`, use `fish` for GUI and `fish.native` for Native world displays.

```json
{"backend":"ray","native_variant":"motion","animation":"idle","native_frames":20}
```

- Omit this option to skip the extra poses. Valid values are the numbers `10` and `20`. At 20 TPS the client changes poses every two ticks or every tick. Each pose samples the middle of its interval and holds until the next frame, so motion may appear half a frame early. Position and parent transforms retain independent interpolation. Keep the default multi-part view for close-ups, fast motion and event timing.
- The default remains `PARTS`. With packet transport, check `display.supports(NativeDisplay.Representation.FRAMES)` for the current action and call `display.representation(viewer, NativeDisplay.Representation.FRAMES)` to opt in for one viewer. Only normal-speed closed loops qualify. Pausing, changing speed or switching to an ineligible action temporarily restores the parts. Frame playback resumes when eligible. Dual exports also offer explicit `RAY` selection. The plugin does not detect shader packs.
- Clips must loop by default, have matching endpoints and give an integer of at least two frames when multiplying compiled playback duration by the frame rate. Static or ineligible clips keep their tracks and receive a report warning. Builds fail if no clip qualifies, sampling freezes an entire moving group or the model exceeds 1,024 total frames, 4,096 item layers (sum of frame counts times group count) or 4 MiB of uncompressed frame JSON. The 1.21.x `fixed` exports reject this option.
- All original groups, geometry and tracks remain available. Each `modelcore:native_frames/<model-id>/<clip-index>` references the part models and selects a zero-based frame using `minecraft:custom_model_data.floats[0]`. Each visible pose still has multiple item layers. Expect extra pack bytes and client model baking costs. Animated `.png.mcmeta` textures keep their vanilla atlas clock.

## Lightmap Data Side Channel

The lightmap side channel is a build option rather than a per-model setting:

```powershell
python -X utf8 pack/make_pack.py --lightmap-telemetry
```

When enabled, `core/lightmap.fsh` stores bytes for 18 lighting fields in lightmap alpha. ModelCore carrying shaders use RGB, and the full state can be read through `labTelemetry` and `labTelemetryVector` in `telemetry.glsl`. The field order is:

| Fields | Value |
|---|---|
| 0–5 | `SkyFactor`, `BlockFactor`, `NightVisionFactor`, `DarknessScale`, `BossOverlayWorldDarkeningFactor`, `BrightnessFactor` |
| 6–8 | `BlockLightTint` |
| 9–11 | `SkyLightColor` |
| 12–14 | `AmbientColor` |
| 15–17 | `NightVisionColor` |

The option is disabled by default because vanilla and other core shaders may treat lightmap alpha as colour transparency. After enabling it, validate output and third-party resource packs on both vanilla OpenGL and Vulkan before making it part of a default release.

The side-channel prototype cannot currently be combined with the `mesh` backend because the ordinary raster branch still runs through the vanilla item fragment shader. It cannot ignore lightmap alpha in the same way as the ray branch. Standalone and Composer/CraftEngine modules now contain the same patched lightmap and activation definition.
