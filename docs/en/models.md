# Models and animation

[简体中文](../zh-CN/models.md) · [Documentation](README.md) · [Rendering backends](rendering.md) · [Clip pages, bones and geometry LOD](runtime.md) · [Runtime extensions](runtime-extensions.md)

Use Ray in a mixed 26.3 pack for menus and 3D tooltips. For a world display with a shader pack enabled, export a Native variant from the same source. Try both with the bundled postal fox below. If your model already shows up as a box, start with [shader pack troubleshooting](rendering.md#shader-box).

## Build two model IDs from one blueprint

Start with an empty 26.3 test project. [Enable the converter](configuration.md), select `mixed` and configure pack delivery. Copy [post_fox.bbmodel](../../blueprints/wayfarers/post_fox.bbmodel) from the repository to `blueprints/pets/post_fox.bbmodel` in the project. Save the following complete file as `post_fox.ui.json` next to it.

```json
{"import_clips":["idle"],"native_variant":"motion"}
```

Restart the server. Run these commands with `modelcore.reload`, waiting for each one to finish. For local compilation, use the [Java CLI](building.md#queries).

```text
/modelcore admin scan
/modelcore admin clips post_fox
/modelcore admin nodes post_fox
/modelcore admin pose post_fox idle 0.5 bone:body
/modelcore admin check post_fox
```

Look for two IDs in the scan. `post_fox` uses Ray and `post_fox.native` uses Native rigid motion. The source lists `idle` and `bone:body`. That bone is visible at 0.5 seconds. The trial build checks both IDs.

Before publishing, make sure the project includes every model you want to keep. Run `/modelcore admin import` to publish the **entire project**. The default output directory is `plugins/ModelCore/generated/`. Check the published clip with `/modelcore admin inspect post_fox.native 1 idle`. Both IDs in this example have a three-second `idle` loop.

Wait for a matching client to load this build’s `ModelCore.zip`. As a player with `modelcore.preview` and `modelcore.world`, run the commands below. Check the animation in the dialog, close it and watch the tail on the world display. The last command clears all your own placed and following previews.

```text
/modelcore catalog info post_fox
/modelcore preview dialog post_fox idle
/modelcore preview stop
/modelcore world place post_fox.native idle 1 1
/modelcore world clear
```

## Adjust the preview and world size

This alternative `post_fox.ui.json` exports Ray alone. To keep both outputs, copy the fields from `yaw` through `world` into the original file. Keep `import_clips` and `native_variant` and leave out `animation`. Repeat the trial build, publish and update the client pack.

```json
{
  "animation": "idle",
  "yaw": 22, "pitch": 29, "spin": 0,
  "scale": 1, "offset": [0, 0],
  "views": {"dialog": {"scale": 0.85, "offset": [0, 2]}},
  "world": {"scale": 0.75, "origin": [0, 0, 0]}
}
```

- `yaw` starts at 24° by default. `pitch` defaults to 16° and accepts −70° to 70°. `spin` defaults to one turn every 12 seconds. Choose 1–25 seconds or set it to 0 to stop automatic rotation. The `idle` clip keeps playing.
- `scale` defaults to 1 and `offset` to `[0,0]`. Override each separately in `views.chest` and `views.dialog`. Here only the dialog shrinks the model to 85%. Use [templates](templates.md) to change the tooltip canvas, model position and background or foreground layers.
- `world.scale` defaults to 1 and accepts 0.01–64. `world.origin` sets the model origin, defaulting to `[0,0,0]`. World bounds subtract that origin, multiply by the scale and divide by 16 to convert to blocks. The display caller controls placement orientation.

The JSON examples below cover separate sets of options. Merge the relevant fields at the top level of one `.ui.json` and substitute your file, clip and bone names. Keep the `.mcmeta` example in a separate texture file.

<a id="import"></a>

## Import and clip selection

Place new sources under the project's `blueprints/` directory. On Paper, enable `converter.enabled` and run `/modelcore admin modules reload`. New installations use `plugins/ModelCore/project/`. A blank `converter.project-root` selects `plugins/ModelCore/`. Confirm the paths with `/mcore admin paths`. See the [Java compiler guide](building.md#queries) for discovery, trial builds and publication.

| Source | Settings and defaults |
|---|---|
| `blueprints/` | Recursively discovers `.bbmodel` and `.geo.json` files with sibling `<name>.ui.json` settings. Exports all clips by default. Defaults to Ray in mixed builds and Native in Native-only builds |
| `models/` | Scans the top level only. Uses sibling `.ui.json` settings and defaults to Ray and the primary clip |
| `pack/gallery.json` | Each array entry specifies options and the project-relative `file`. Defaults to Ray and the primary clip |

The three sources can supply up to 512 logical models in total. After expanding clip pages and `.native` variants, the project can contain up to 4096 physical model entries. Subdirectories do not namespace IDs. Blueprint IDs normally use the lowercase file stem. Names containing characters such as Chinese ideographs produce a `bb_` prefix and a short hash. Set a stable, unique `id` using 1–64 lowercase ASCII letters, digits, dots, underscores or hyphens. Consecutive and trailing dots are invalid. The display `name` allows up to 24 characters. Discovery determines the blueprint's `file` field. Export `.ajmodel` files to `.bbmodel` first and avoid symbolic links. Use lowercase blueprint extensions. The scan allows a depth of 16, up to 16,384 directory and file entries and 512 source models. Each blueprint settings file can use up to 2 MiB, with an 8 MiB combined limit.

Blockbench blueprints prefer embedded PNGs. For external PNGs the lookup order is `relative_path`, `name`, `path`, then `source`. Files must be siblings or descendants of the model. Pre-4.10 projects may have one legacy `../` prefix removed for a local lookup. The importer never reads the parent directory. Existing `models/` and gallery entries still prefer `path` over `name`. The cache tracks missing candidates too.

For `blueprints/water/fish.geo.json`, the default siblings are `fish.png`, optional settings in `fish.ui.json` and optional animation data in `fish.animation.json`. Blueprints also recognize `fish.animations.json`. If both animation files exist, select one with `animation_file` or list the files to merge in `animation_files`. Blockbench uses the external animation document when present and falls back to embedded clips only when no sidecar is specified or found.

```json
{
  "id": "fish",
  "animation_file": "fish.animations.json",
  "import_clips": ["swim", "idle"],
  "backend": "native",
  "native_motion": true
}
```

- For shared animation libraries, `import_clips` selects clips before the compiler resolves bone tracks and expressions. With paging off, supply 1–16 unique, case-sensitive, full source names in export order. The first valid entry becomes the primary clip. Diagnostics report exclusions. All selected tracks undergo validation. Omit both `animation` and `animations` when using this option.
- Set `animation` to the primary clip. Use `animations` for additional clips or `"all"`. The default `animation_import` mode, `strict`, usually parses other source clips even when exporting only the primary clip. Set `"animation_import":"selected"` to parse the selected clips and their `layers`, `blend` and `visibility` dependencies. The reader still checks file structure and clip names. Keep `missing_bones`, `invalid_tracks` and `invalid_clips` at `error`.
- Automatic primary selection tries `idle`, a name ending in `.idle`, the first clip, then the bind pose. Rename any source clip called `static` because that name selects the bind pose. Blockbench skips embedded animation parsing for `static` alone with no extra clips, layers or visibility settings.
- Dynamic Native requires at least one timed clip. A Native blueprint with `import_clips` defaults to `native_motion: true`. Enable motion explicitly for other dynamic Native configurations. For a static pose use `{"backend":"native","animation":"static"}`.

### Layer clips and set playback timing

For a Ray model with `swim` and `wave` clips, this example adds `wave` to `swim` at half speed with a weight of 0.25. Once the layer finishes, it holds the last frame for the rest of the current cycle.

```json
{
  "animation": "swim",
  "loop_mode": "loop",
  "blend": [
    {"animation": "wave", "mode": "add", "weight": 0.25, "speed": 0.5, "offset": 0, "loop_mode": "hold"}
  ]
}
```

The main clip accepts `loop`, `once` and `hold` for `loop_mode`. Set `duration` to 0.1–60 seconds to change the period of a timed clip. List up to 32 additional clip names in `layers` for simple additive motion. To control timing and weight, use up to 32 `blend` entries. Each accepts `add` or `override` for `mode`, `loop` or `hold` for `loop_mode`, `speed` from 0.01 to 16, a nonnegative `offset` in seconds and `weight` from −10 to 10. Filtering includes referenced source clips automatically. Clips used only as dependencies consume no export slots. Set the playback speed at display time through [world commands](commands.md) or the [plugin API](world-displays.md).

Gecko `particle_effects`, `sound_effects` and `timeline` become time-ordered events. The caller can query and trigger them. Non-bone Blockbench effects produce warnings only.

### Geometry, binding and clip libraries

`geometry_mode` defaults to `strict`. Tiny negative extents within rounding tolerance become zero. Explicit `compatible` mode reflects reversed axes and remaps face direction, winding and UVs together. The source retains planes. Ray and Wardrobe encode thin slabs with a minimum half-thickness of 0.003 author pixels before quantization. For double-sided Native decorations set `native_double_sided_planes` to true. Review `geometry_roundoff_axes`, `geometry_reflected_axes` and `geometry_thin_cubes` in the report.

```json
{
  "animation_files": ["common.json", "extra.json"],
  "clip_conflict": "last",
  "bone_aliases": {"hand": "/body/left/hand"},
  "retain_hidden": true,
  "initially_hidden": ["/body/left/hand"],
  "clip_page_size": 12,
  "animations": "all"
}
```

- Supply 1–32 relative files in `animation_files` in place of `animation_file`. Duplicate names fail by default. `clip_conflict` accepts `first` or `last` to choose an entire clip with a warning. Alias targets accept a unique name, UUID or absolute bone path.
- `retain_hidden` retains hidden groups for Ray visibility tracks and CPU sampling. An explicit `initially_hidden` list replaces the source defaults. Parent visibility still applies. `export=false` remains excluded. Unsupported backends reject this visibility state.
- Gecko options `missing_bones`, `invalid_tracks` and `invalid_clips` independently default to `error`. Each accepts `skip` with diagnostics. Inspect `import.actions` for missing bones and failures. `binding_rate` covers selected source channels and is null without channels. Empty pages or unrepresentable poses still fail.
- Use `clip_page_size` (1–16) with `animations: "all"` or an ordered `import_clips` list. Omit `animation` when paging and keep names unique ignoring case. Each physical carrier has up to 16 slots. Selection allows up to 256 source clips including dependencies. IDs progress from `fish` to `fish.p2` and so on. Dual output adds `fish.native`, `fish.p2.native` and so on. Pages encode separately. Dynamic Native track and sampling budgets apply across the entire library.
- Ray `sample_budget` (3–300000) limits initial validation probes per clip. Adaptive refinement remains subject to total evaluation, active bone, memory and time limits.

### Attachments

For a fish with a locator or bone named `socket`, add this top-level field to `fish.ui.json`.

```json
{
  "attach": [
    {"name":"lamp","file":"light.bbmodel","to":"socket","animation":"static","position":[0,1,0],"scale":0.5}
  ]
}
```

When `light.bbmodel` is only an attachment, put just `{"standalone":false}` in its blueprint sidecar `light.ui.json`. Configure the child in the parent's `attach` entry. To filter a child library, replace `"animation":"static"` with `"import_clips":["gesture"]`. An attachment accepts exactly one imported clip. A child loop that does not align with the parent restarts with it.

Resolve attachments, external textures and sidecars relative to each model's directory. Keep them in that directory or its descendants. Mounts support `position`, `rotation` and positive uniform `scale`. A mount cannot target a `neverRender` hierarchy. Limits are 16 direct attachments per parent, four levels deep and 64 files including the root. Check `nodes` for mounted selectors such as `bone:lamp/bracket`.

## Ray and Mesh lighting

```json
{
  "lighting": "ambient"
}
```

- `directional` is the default. `flat` is accepted as a compatibility alias. GUI previews use the configured preview-light direction, rim, and studio ambient term. World-space rendering uses the vanilla light directions and sampled lightmap.
- `ambient` keeps world-space lightmap colour and the ambient term while removing the per-face directional response. GUI previews retain only the studio ambient term.
- `emissive` bypasses directional light for the whole model. Fog, item overlay colour, and colour modulation still apply. Per-face emissive flags continue to work.

`smooth` needs continuous per-vertex normals that Ray does not provide. Native accepts `directional` and `emissive`. The `flat` alias is specific to Ray.

<a id="molang"></a>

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

`molang` accepts up to 256 named numeric values. Bind an entity query to a known value with a setting such as `"molang":{"query.yaw_speed":0}`. Pack animations use these fixed values. For a few distinct states, build one model ID per state and select it on the server. Continuous inputs can drive CPU bone sampling without rebuilding a pack. They do not automatically change client poses on Ray, Mesh or Native.

Standalone tools can inspect dependencies and diagnostics with `Molang.inspect(expression)`. Plugins can query `BoneSampler.inputs(clip)` and supply `Queries` through `BoneSampler.Mix`. Read a caller-provided snapshot. Queries can run repeatedly and off-thread, so avoid accessing live entities. Return `OptionalDouble.empty()` to use the baked baseline.

| Source | Behavior |
|---|---|
| `CONSTANT` | A literal or computation without external inputs |
| `TIME` | `query.anim_time` always uses clip-local seconds. By default, `life_time` follows the layer clock, `delta_time` is 0.05 seconds and `time_stamp` counts 20 Hz ticks. A provider can override the latter three |
| `SERVER` | Numeric inputs such as `query.health`, `query.ground_speed` or `ysm.head_pitch` need explicit baselines and caller-supplied live values. Aliases `q.` and `v.` expand to `query.` and `variable.` |
| `CLIENT` | First-person state and camera distance require client information. The vanilla data channel does not provide it to the server. Supply the values explicitly or bind constants |
| `COMPLEX` | Custom functions or unsupported syntax. Check `diagnostic`. Random functions fail explicitly |

Bind the full name of each custom function. For `mod.read('LeftHand', q.health).x`, set `"mod.read().x": 0` and `"query.health": 20`. A provider receives `mod.read().x` and up to 16 arguments of type `Double` or case-preserving `String`. Baking uses the fixed function result. Direct variable fallback such as `v.size ?? 1` preserves an explicit zero. A binary conditional such as `v.enabled ? 5` returns zero when false. Unbound inputs still fail.

<a id="png"></a>

## External PNG animations

Reference an external `wing.png` from the model and place `wing.png.mcmeta` beside it. This example numbers the four 16×16 cells of a 32×32 PNG from left to right, then top to bottom.

```json
{"animation":{"width":16,"height":16,"frametime":4,"frames":[0,1,{"index":2,"time":8},3],"interpolate":true}}
```

- **Native** supports static models and moving rigid groups. Horizontal and grid layouts become vertical strips with the original order, tick durations and interpolation setting. Instances using the same atlas sprite share its vanilla clock. Pausing the skeleton leaves the texture running. Omit `texture_clock` for Native.
- **Ray** accepts stepped animation by default. For interpolation, set `"bake_texture_interpolation": true` in the model's `.ui.json` to bake RGBA frames at 20 ticks per second. The compiler packs frames into columns to fit the tile. V5 allows three books per model and 255 expanded frames per book. All faces on one cube must use the same clock. In a dual export the Native variant retains the vanilla schedule.
- Omitting both `width` and `height` selects a square with the shorter image edge. Omitting one uses that full image dimension. Frames must tile the sheet exactly. The sheet and sequence each allow 4096 frames. Native frames must fit 4096×4096 and the final strip height must fit 16384 pixels. Atlas and memory limits still apply.
- Only the `animation` section is supported. Embedded Blockbench PNGs bypass external sidecars. Export interpolated textures as external PNGs first. Mesh and Wardrobe require static materials.

## Independent Ray texture clock

```json
{
  "texture_clock": {
    "speed": 0.5,
    "start": 0.25,
    "mode": "hold"
  }
}
```

Texture flipbooks and skeletal animation use independent clocks. Time is measured in seconds, and each flipbook uses its own frame count and V5 frame rate in increments of 0.001 FPS. `speed` is a playback multiplier from 0 through 31.875 in steps of 0.125. `start` is a phase of the complete animation from 0 through 1 and is multiplied by that texture's frame count. `mode` accepts `loop`, `once` (play once, then return to the first frame), and `hold` (play once and remain on the last frame). Speed 0 holds the phase supplied by `start`. Geometry animation remains controlled by the server colour tag, so the two clocks can run, pause and remain at different phases independently. Old v5 data without the feature flag keeps the original speed-1 loop and quarter-FPS precision.

## World display contexts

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

The supported vanilla contexts are `gui`, `fixed`, `ground`, `head`, `thirdperson_righthand`, `thirdperson_lefthand`, `firstperson_righthand`, and `firstperson_lefthand`. Each context may override only the required fields among `rotation`, `translation`, and `scale`. Scale may be one number or an array of three axis values. On 1.21.x the compiler reserves `fixed` for world displays. Leave it unset. The `gui` context controls the vanilla inventory item transform. Use the earlier `views` settings for ModelCore previews.

## Static Mesh backend

```json
{
  "backend": "mesh",
  "animation": "static"
}
```

Mixed builds default to `ray`. With `mesh`, the world item carrier contains one proxy quad per model face. Carrier UVs explicitly select a corner in a 2×2 descriptor block. The descriptor locates a 2×2 vertex record containing raw ItemModel-space position, texture coordinate delta and normal data. The primary carrier face and an east basis face occupy eight vertices. The shader recovers the affine ItemModel, ItemDisplay, rotation, translation and non-uniform scale pose that Minecraft has already baked into incoming vertex positions, then transforms positions and normals before vanilla rasterization, interpolation and depth handling.

Check these limits before testing the experimental Mesh backend on a client.

- Use static textures and the bind pose.
- Mesh is for world items. A full build leaves `gui` off for Mesh. Use a separate Ray model for menus or 3D tooltips.
- Directional, ambient, emissive and per-face emissive lighting are supported.
- The vanilla outline path uses the same real vertices.
- `world.stretch` is not supported.
- Mesh requires subgroup ballot/broadcast and eight consecutive lanes per carrier. Extensions use optional `enable`. Composer inserts and deduplicates them but refuses to override a target's explicit `disable`. Without the extensions the pack still loads, while signed Mesh carriers are clipped instead of falling back to visible proxy boxes.
- Each model face adds one proxy quad. Frame rate, shadows, and third-party resource-pack compatibility still require client benchmarks.
- `mesh` does not provide Iris or general shader-pack compatibility. Replacement core programs still require dedicated integration.

<a id="native"></a>

## Native backend

```json
{
  "backend": "native",
  "animation": "static"
}
```

Native converts models into vanilla item elements. It supports cuboids, planes, Euler rotations, multiple materials and UV rotations in 90° increments. One axis can have zero thickness. A line or point cannot form a visible element. The exporter rejects triangles, shear, reflected transforms with a negative determinant, initially hidden bones, `world.stretch`, `texture_clock` and lighting other than `directional` or `emissive`. Motion also requires decomposable rigid tracks without steps or visibility changes.

<a id="native-light"></a>
### Native emissive textures

Use `"render_mode":"emissive"` on a Blockbench texture. Faces using it get vanilla `"light_emission":15`. Ordinary faces inherit the cube's integer `light_emission` from 0 to 15, with zero as the default. The model option `"lighting":"emissive"` sets all faces to 15. Keep `directional` for local emission. No filename suffix, outline layer or client mod is needed.

A Native source cube can mix ordinary and emissive faces. Vanilla allows one light floor per element, so the exporter partitions faces into two elements when necessary. They retain their bone, pivot, UVs, sprite timing and LOD membership. Each original face with area is emitted once. This adds no displays or pose updates. Both elements count toward the 5,000-box scene limit. The report sets `capabilities.emissive_faces`. For split geometry, `source_cubes` counts effective boxes before splitting, `material_splits` counts added elements and `input_cubes` counts boxes entering geometry processing.

A paired `native_variant` shares its source scene with Ray. Author faces with different light floors on separate source cubes or set the whole cube to 15. Ray keeps its existing whole-box emission semantics. Native emission sets a minimum for block light and sky light. Stronger environmental light can override it. Vanilla directional shading, fog and tint still apply. Emission does not light nearby blocks or set the entity outline. See the [three-lamp example and API](../../examples/native-light/README_EN.md).

### Target versions and deployment

Choose a [release](building.md#targets) with `--target` on Native-only builds or standalone `native` exports. The default is 26.3. On 1.21.x use `item_display: "fixed"` and reserve `world.display.fixed` for the compiler. Versions 1.21.5 through 1.21.10 group rotations outside the single-axis limits into composite layers on the same entity. Each item allows up to 256 layers. Rotated layers require uniform display scaling. These six releases share the block atlas and require animated frame dimensions divisible by 16.

Use the Ray ID of a dual export for GUI previews. To build a full deployment with Native alone, run these commands at the repository root.

```powershell
java -jar cli/build/libs/ModelCore-CLI.jar build --project native-project --output build/native-only --profile native-only
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/native-only
```

Use the [static coffer example](building.md#targets) to prepare a separate `native-project/` containing only Native models. The default project includes Ray entries and fails this profile’s validation. The output keeps `ModelCore.zip`, `ModelCore-module.zip`, `models.tsv`, `models-report.json` and `build.json`. The client ZIP omits core shaders, Ray data textures, Mesh descriptors, regular previews and wardrobe assets. Projects with [templates](templates.md) still include template images. The server can load motion tracks and manage displays through [`placeNative`](world-displays.md).

Native can remove fully occluded faces with `cull` and generate lower-detail resources with `geometry_lod`. Dynamic Native can also export writable bones with `runtime_bones` and read-only locators with `runtime_locators`. These options default to off. See the [runtime guide](runtime.md) for a complete example.

### Decorations with one textured face

Vanilla item rendering culls back faces. If a halo or ribbon disappears from one direction, check whether the element has exactly one textured face. Set `"native_double_sided_planes": true` on a Native model or a Ray model with a `native_variant` to show both sides.

By default the option is off and the compiler reports the count of single-face elements. Turning it on flattens a cuboid with one textured face onto that face, then adds the reverse face at the same position with matching corner UVs. For a zero-thickness sheet only the front and back count. Textured edges do not count as a back. Pivots, rigid groups, multi-face solids and Ray output stay unchanged. Leave it off for intentionally one-sided surfaces.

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

## Troubleshoot an export

| Symptom | Check and fix |
|---|---|
| `scan` lists the model but the menu does not | `scan` shows sources. After publication, run `/modelcore catalog info post_fox`. Check the ID, `gui` capability and loaded pack. Manual TSV catalogs have no capability report |
| A box appears in the world | Disable the shader pack temporarily. In a mixed pack, check for the published `.native` ID and place it explicitly. See [shader pack troubleshooting](rendering.md#shader-box) |
| `invalid or duplicate id` | Check duplicate file stems, existing gallery entries and page suffixes. Assign each source a unique `id` and stay within 64 characters including `.p2`, `.native` and other suffixes |
| `import_clips` fails | Remove `animation` and `animations` at the same level. Copy full case-sensitive names from `clips`. For more than 16, add `clip_page_size` |
| `Native requires a static pose or native_motion=true` | A blueprint with just `backend` selects all clips by default. For Native alone choose `animation: "static"` or enable `native_motion`. A dual export inherits the primary clip selection. If the Ray model keeps `idle`, use `native_variant: "motion"` |
| A texture is missing or frozen | Check the paths and case in the diagnostic. Embedded PNGs take priority. To read `.png.mcmeta`, reference an external PNG and check [frame sizes and interpolation](#png) |
| A ribbon vanishes from behind or transparent layers hide each other | Try an opaque test texture to isolate back-face culling. For culling, check the single-face option. For blending, hide overlapping faces one at a time and check coplanar faces, PNG alpha and shader pack settings. The Ray GUI transparency path checks at most five layers per ray |
| Orientation or size looks wrong | Set `spin: 0` for a fixed preview and check `yaw`, `pitch` and `views`. For world models check `world.origin`, `world.scale`, the item context and the scale used at placement |

## Experimental lightmap data channel

This prototype is limited to the Python reference compiler. The Java CLI and plugin have no corresponding production build option. Set up the [Python reference environment](building.md#tests) and point `MODELCORE_CLIENT_JAR` to the 26.3 client JAR. Run from the repository root and use a new dedicated output directory to protect existing artifacts.

```powershell
python -B -X utf8 pack/make_pack.py --lightmap-telemetry --output build/lightmap-experiment
```

When enabled, `core/lightmap.fsh` stores bytes for 18 lighting fields in lightmap alpha. ModelCore shaders read RGB. Read the full state with `labTelemetry` and `labTelemetryVector` in `telemetry.glsl`. The table lists the fields in order.

| Fields | Value |
|---|---|
| 0–5 | `SkyFactor`, `BlockFactor`, `NightVisionFactor`, `DarknessScale`, `BossOverlayWorldDarkeningFactor`, `BrightnessFactor` |
| 6–8 | `BlockLightTint` |
| 9–11 | `SkyLightColor` |
| 12–14 | `AmbientColor` |
| 15–17 | `NightVisionColor` |

The option is disabled by default because vanilla and other core shaders may treat lightmap alpha as colour transparency. After enabling it, validate output and third-party resource packs on both vanilla OpenGL and Vulkan before making it part of a default release.

The side-channel prototype cannot currently be combined with the `mesh` backend because the ordinary raster branch still runs through the vanilla item fragment shader. It cannot ignore lightmap alpha in the same way as the ray branch. The standalone pack and the module for Composer or CraftEngine include the same lightmap patch and activation definition.
