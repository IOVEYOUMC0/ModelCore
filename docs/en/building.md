# Building, importing and testing

[简体中文](../zh-CN/building.md) · [Documentation](README.md) · [First run](getting-started.md) · [Shared QA server](qa.md)

To build the default mixed pack for 26.3, use JDK 25 at the repository root and run `check` on the output directory. For a first look at the postal fox with a prebuilt plugin, start with [First run](getting-started.md). To export world models for other versions, go to [Targets and the Native example](#targets).

## Build from source

Set `JAVA_HOME` to JDK 25. Check that `java -version` and Gradle use the same JDK. The [Gradle Wrapper](../../gradle/wrapper/gradle-wrapper.properties) pins Gradle 9.2.1. The first build needs access to the wrapper distribution and dependencies. Add `--offline` when all dependencies are cached locally.

Run this command in Windows PowerShell.

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-plugin:jar :modelcore-api:jar :modelcore-composer:jar
```

On Linux or macOS, run the shell script in the repository.

```sh
./gradlew :modelcore-cli:jar :modelcore-plugin:jar :modelcore-api:jar :modelcore-composer:jar
```

The [build script](../../build.gradle) sets a Java target for each module. The default build produces the following artifacts.

| Artifact | Minimum Java | Purpose |
|---|---:|---|
| `cli/build/libs/ModelCore-CLI.jar` | 21 | Standalone compiler, importer and validator with bundled runtime dependencies |
| `composer/build/libs/ModelCore-Composer.jar` | 21 | Composition and inspection of 26.3 core shaders |
| `api/build/libs/ModelCore-API.jar` | 25 | Compile dependency for [external plugins](plugin-api.md). Add Composer if you reference the module type returned by `shaderModule()` directly |
| `plugin/build/libs/ModelCore.jar` | 25 | Install in the server’s `plugins/` directory. Includes the API, compiler, pack tools and Composer |

Use the JAR from this Gradle run. A separate script copies `plugin/ModelCore.jar`, so that file can be older. Keep ZIPs, catalogs and modules from the repository root, `dist/` and other releases separate. For templates, run `jar tf plugin/build/libs/ModelCore.jar` and look for `lab/modelcore/TemplateRegistry.class`, `messages/zh_cn.yml` and `messages/en.yml`. Substitute the matching JAR path below for a compatibility build.

The plugin and API default to Paper 26.3 with dependency `26.3.build.175-stable`. The CLI and Composer can run separately on Java 21. To build the plugin and API for Java 21 as well, set `paperBaseline` as shown [below](#targets). JDK 25 can build both variants.

## Generate and verify a pack

These commands work in PowerShell and common POSIX shells. Choose an empty or new `--output` directory for each build. Reuse the same cache.

```sh
java -jar cli/build/libs/ModelCore-CLI.jar version
java -jar cli/build/libs/ModelCore-CLI.jar --help
java -jar cli/build/libs/ModelCore-CLI.jar build --project . --output build/example-dist --jobs 2 --memory-mb 512 --cache build/model-cache
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/example-dist --target 26.3
```

`version` prints a plain version string. Each build event and result appears as a JSON object on its own line. With just the bundled gallery and outfits, expect `"models":3`, `"outfits":2` and `"target":"26.3"`. Adding local assets changes those counts. A successful `check` prints `{"level":"info","ok":true}`. On failure, read standard error and check the nonzero exit status. Confirm the result visually on a [matching client](compatibility.md).

| Command | Output or checks |
|---|---|
| `build` | Writes `ModelCore.zip`, `ModelCore-module.zip`, `models.tsv`, `models-report.json` and `build.json`. Defaults to the project's `dist/` directory |
| `build --profile native-only` | Writes the same five artifacts. Requires Native for every entry. Preserves server tracks and omits core shaders from the client pack |
| `native` | Exports only the catalog's Native items and rigid parts to a new ZIP, defaulting to `ModelCore-Native.zip`. Omit `--profile`. Use `build` for server tracks |
| `check --output DIR` | Checks protocol, ZIP/CRC, catalog consistency and receipt in an existing directory without compiling |

Keep all five files from one build together. Players load `ModelCore.zip`. Pack composition tools read `ModelCore-module.zip`. The server uses both archives, `models.tsv` and `models-report.json` to recover the catalog, clips, tracks and asset information. `build.json` holds the validation receipt. Copying the TSV alone loses information from the report, module and receipt. See [Plugin configuration](configuration.md) for deployment.

| `build` option | Defaults and limits |
|---|---|
| `--project DIR` | Current working directory. An explicit `--output` is relative to the working directory. The default is `dist/` under the project |
| `--cache DIR` | Off by default. Relative paths start at the project root. Entries go in `modelcore-v5/` |
| `--jobs N` | Defaults to half the available processors rounded down, clamped to 1–4. Accepts 1–16 |
| `--memory-mb N` | Defaults to 512 MiB, minimum 32 MiB. Limits estimated work. Actual process memory can be higher |
| `--timeout SECONDS` | Defaults to 600 seconds. Must be a positive integer |
| `--ray-steps N` | Maximum Ray traversal steps. Defaults to 900. Accepts 900–8192 |
| `--profile mixed`, `--profile native-only` | Defaults to `mixed`. Use `native-only` for a full Native deployment |
| `--target VERSION` | Defaults to `26.3`. See [target versions](#targets) |

The Windows wrapper [build-resource-pack.cmd](../../build-resource-pack.cmd) runs `build` by default. It invokes Gradle only if the CLI JAR is missing. Rebuild the JAR after source changes. It also accepts `native`, `check` or `--native-only` as the first argument. The last option selects `build --profile native-only`. These three branches forward only the next eight arguments. Use the CLI directly for longer commands, queries and imports.

<a id="queries"></a>

## Source queries and publication

Query the bundled example directly, without generating a resource pack. Each command returns one JSON object and accepts `--project`, `--profile`, `--target`, `--timeout` (seconds) and `--memory-mb`.

```powershell
java -jar cli/build/libs/ModelCore-CLI.jar scan
java -jar cli/build/libs/ModelCore-CLI.jar clips --model post_fox
java -jar cli/build/libs/ModelCore-CLI.jar nodes --model post_fox
java -jar cli/build/libs/ModelCore-CLI.jar pose --model post_fox --clip idle --seconds 0.5 --node bone:body
java -jar cli/build/libs/ModelCore-CLI.jar nodes --model trail_rover
java -jar cli/build/libs/ModelCore-CLI.jar pose --model trail_rover --clip door_left --seconds 0.5 --node bone:door_l
```

For the bundled postal fox, `clips` returns `idle`, `walk` and `sniff`, and `nodes` includes `bone:body`. The `pose` example returns `"visible":true`, `"unit":"author_pixel"` and 12 matrix components.

The [rover sidecar](../../blueprints/wayfarers/trail_rover.ui.json) in the default project selects six clips from the [source model](../../blueprints/wayfarers/trail_rover.bbmodel). Check that `trail_rover` and `trail_rover.native` in `models.tsv` both list `idle`, `drive`, `wheel_left`, `wheel_right`, `door_left`, `door_right` in that order.

`scan` reads the catalog and settings to list IDs, display names, paths, backends and `nativeMotion`. It skips image decoding. For paged libraries it also reads source clip names. `clips` lists source names before filtering. For shared libraries, check the names first, then configure [`import_clips` and attachments](models.md#import). `nodes` and `pose` load the filtered scene. Copy a selector such as `bone:body` or `locator:socket` from `nodes`. Bare names must be unique. Quote arguments containing spaces or `#`.

`pose` defaults to the primary clip at zero seconds. Supply a finite, nonnegative time. Sampling the exact endpoint returns the last frame. Later times wrap for loops and clamp for other clips. The result includes the sampled time, visibility and a row-major 3×4 affine matrix from node-local to model space. Entries `matrix[3]`, `matrix[7]` and `matrix[11]` give the pivot or locator's `x,y,z` in author pixels. Sampling precedes grouping, quantization and world placement. Java tools can call `PackBuilder.scan/clips/nodes/pose` or use `ModelPose.sample` on an existing scene.

On Paper, use the [administration commands](commands.md) for queries and publication. The plugin's `/modelcore admin check [ID]` performs a trial build and validation without publishing. Supplying an ID selects that model and its paired variant, skipping wardrobe. `/modelcore admin import` requires a standalone blueprint and replaces the entire deployment on success, defaulting to `plugins/ModelCore/generated/`. For projects with only `models/` or `pack/gallery.json`, use `/modelcore admin convert`.

After publication, `/modelcore admin inspect <ID> [scale] [clip]` shows compiler measurements and dimensions in blocks relative to the display origin. Plugins can use [`ModelCoreService.inspect(id)`](plugin-api.md) for per-clip bounds or `bounds().scaleForHeight(blocks)` to fit a target height. Measure packet traffic, client interpolation and frame rate separately from compiler probe error and full-detail display counts.

<a id="import"></a>

## Import blueprints from an external manifest

The CLI `import` command creates a new standalone source project. On the server, `/modelcore admin import` compiles and publishes an existing project. This example assumes permission to use `sources/models/cat.bbmodel` and `sources/actions/cat.json`. It expects a `/body/head` bone and Gecko animation data. Substitute your own files and bone paths.

Save this policy as `policy.json` in the working directory.

```json
{
  "allow": ["pets:cat"],
  "kinds": ["mob"],
  "defaults": {"geometry_mode": "compatible"},
  "overrides": {"pets:cat": {"yaw": 90, "world": {"scale": 0.9}}}
}
```

Save this complete array as `sources/models.json`. Use `--manifest` for another relative path. This entry imports a Blockbench or BetterModel `.bbmodel` with an external Gecko clip file. Bedrock geometry uses `.geo.json` and a `model.png` asset, or another image named by `options.texture`.

```json
[{
  "model_id": "pets:cat", "key": "cat", "display_name": "Cat", "kind": "mob",
  "file": "models/cat.bbmodel",
  "assets": {"walk.json": "actions/cat.json"},
  "options": {"animation_files": ["walk.json"], "bone_aliases": {"neck": "/body/head"}}
}]
```

Create the parent directory first. Both `pets-v1` and `pets-v2` must be new paths.

```powershell
java -jar cli/build/libs/ModelCore-CLI.jar import --format manifest --project sources --policy policy.json --output pets-v1
java -jar cli/build/libs/ModelCore-CLI.jar scan --project pets-v1
java -jar cli/build/libs/ModelCore-CLI.jar import --format manifest --project sources --policy policy.json --output pets-v2 --previous pets-v1
```

- `allow` lists original `model_id` values. Use `["*"]` only when you have permission for all selected assets. Optional filters include `deny`, `disabled_namespaces` and `kinds`. Denials, `enabled: false` and `authorized: false` take precedence. Check licenses independently.
- `assets` maps output paths to source paths. List external PNGs, `.png.mcmeta` and animation JSON files explicitly. Source options are followed by `defaults` and per-original-ID `overrides`. Later values replace entire fields. Set `id` and `name` separately. `yaw` controls the GUI camera. The display caller sets world orientation.
- For an exported MaidTalesCore directory, use `--format maid-tales` and optionally limit `kinds` to `["maid"]`. The adapter reads `runtime/tlm_models.json` and the optional `runtime/disabled-model-packs.txt`. It matches `models/` and `runtime/gecko/` by key, uses `self_hidden_bones` with a fallback to `hidden_bones`, preserves aliases and maps entity and item scales to `world.scale` and GUI `scale`. Explicitly setting `retain_hidden: false` excludes hidden branches. The index warns about scripts and extra texture variants. Scripts are never executed. Alternate variants need separate imports.
- `imports.json` lists original IDs, source keys, internal IDs, display names, fingerprints, warnings and exclusions. Internal IDs allow up to 52 characters, reserving another 12 for pages and dual output. Long or invalid keys use stable SHA-256 suffixes. Duplicate IDs fail. A project accepts up to 512 logical models and 4096 physical entries after expanding pages and Native variants. See the [runtime example](runtime.md).
- `--previous` compares content fingerprints for source assets and generated settings. It reports added, changed, unchanged and removed models. The new directory contains a full copy. Import validates the catalog. Follow up with `nodes`, `build`, `check` and a matching client for runtime verification.

External Java tools can call `lab.modelcore.pack.ImportProject.write` on a worker and supply each entry through `ModelImporter` with lazy `Asset` streams. This SPI belongs to `modelcore-pack` and works without Bukkit. It never loads classes from a model directory.

<a id="targets"></a>

## Targets and the Native example

Use `--target` with `build`, `native` or `check`. Builds default to 26.3. Without an explicit target, `check` verifies the target declared by the artifacts. Set `converter.target: "26.2"` or another quoted version matching the server to build or reload its pack. Use separate output directories. The plugin publishes one pack for all viewers.

| Target | Resource format | `item_display` | Export |
|---|---|---|---|
| 26.3 | 97.1 | `none` | Mixed or Native-only |
| 26.4, 26.4.1 | 104.0 | `none` | Native-only |
| 26.2 | 88.0 | `none` | Native-only |
| 26.1, 26.1.1, 26.1.2 | 84.0 | `none` | Native-only |
| 1.21.11 | 75.0 | `fixed` | Native-only |
| 1.21.9, 1.21.10 | 69.0 | `fixed` | Native-only |
| 1.21.7, 1.21.8 | 64 | `fixed` | Native-only |
| 1.21.6 | 63 | `fixed` | Native-only |
| 1.21.5 | 55 | `fixed` | Native-only |

All listed targets support `build --profile native-only` for a full deployment directory and `native` for a world item ZIP. Use the exact Mojang release ID. Releases with the same format have distinct cache keys and verification targets. Versions 1.21.5 through 1.21.8 use integer `pack_format` in `pack.mcmeta`. Later targets use exact `min_format` and `max_format` pairs. See the [compatibility table](compatibility.md) for plugin and client testing.

On 1.21.x the compiler reserves `display.fixed` for world transforms. It rejects custom `world.display.fixed`, `native_frames` and transforms outside vanilla limits. External renderers can read `NativeSampler.itemDisplayContext()`.

1.21.5 accepts single-axis element rotations of 0°, ±22.5° and ±45°. Versions 1.21.6 through 1.21.10 accept any single-axis angle within ±45°. The compiler groups other rotations by orientation into at most 256 composite layers per item without adding display entities. Rotated layers require uniform display scales. These six releases share the block atlas. The compiler pads static textures and remaps UVs. Animated frame dimensions must be divisible by 16 to preserve atlas mip levels.

### Test a static coffer on 1.21.11

The default project includes Ray models. For this example, start with an empty `native-project/` directory. Copy [tide_coffer.bbmodel](../../blueprints/wayfarers/tide_coffer.bbmodel) to `native-project/blueprints/tide_coffer.bbmodel`. Save this complete `tide_coffer.ui.json` alongside the model.

```json
{"backend":"native","animation":"static"}
```

`native-only` supplies the Native backend for blueprints with no backend selected. Entries in `models/` or `pack/gallery.json` that default to Ray keep that backend. The first two commands build and verify a full deployment. The last command exports a separate ZIP for world items. Use a new file path for the ZIP. The directory validator only accepts a full deployment.

```sh
java -jar cli/build/libs/ModelCore-CLI.jar build --project native-project --profile native-only --target 1.21.11 --output build/native-12111
java -jar cli/build/libs/ModelCore-CLI.jar check --target 1.21.11 --output build/native-12111
java -jar cli/build/libs/ModelCore-CLI.jar native --project native-project --target 1.21.11 --output build/tide_coffer.zip
```

### Build the plugin and API for Java 21

```powershell
.\gradlew.bat '-PpaperBaseline=1.21.11' :modelcore-plugin:jar :modelcore-api:jar
```

```sh
./gradlew -PpaperBaseline=1.21.11 :modelcore-plugin:jar :modelcore-api:jar
```

`-PpaperBaseline=1.21.11` selects `1.21.11-R0.1-SNAPSHOT` and `--release 21`. The resulting files are `plugin/build/paper-1.21.11/libs/ModelCore.jar` and `api/build/paper-1.21.11/libs/ModelCore-API.jar`. The plugin descriptor sets `api-version` to `1.21.5` for this build and `26.1` for the default build. The only supported baselines are `26.3` and `1.21.11`. The baseline selects the compile-time Paper API. The CLI uses `--target` independently. See [Compatibility](compatibility.md) for runtime coverage.

`TargetTest` covers cold builds, cache hits and standalone exports for all 14 targets. A previous run compared 848 corners per release from the lantern, manta and moving parts with the 26.3 output. Separate automated vanilla singleplayer runs on 1.21.5 and 1.21.8 loaded CLI packs. A data pack showed the whole manta, then ten parts positioned with Java track samples at 25% and 75%. Screenshots captured distinct wing poses and an alternating red and blue sprite on both releases. The block atlas retained four mip levels. The runs did not exercise remote plugin packets or continuous interpolation.

## Compose core shaders

To rebuild a standalone pack from a 26.3 mixed module, use the module produced under `build/example-dist` above.

```sh
java -jar composer/build/libs/ModelCore-Composer.jar standalone --module build/example-dist/ModelCore-module.zip --output build/standalone.zip
```

Composer looks for local LWJGL and ShaderC libraries. If needed, add `--libraries DIR` with the client library directory. Check the output to see whether compilation ran. A ZIP alone cannot confirm compilation or in-game loading. Before merging with another pack, run the read-only `check --module MODULE_ZIP --pack PACK` with your own paths. Omitting `--output` from `inject` modifies the input in place. See [Rendering backends](rendering.md) for the scope of composition.

Composer parses GLSL, checks interfaces, symbol conflicts and previous injections, and allocates available varying slots. Work on a copy first. With `--partial`, unblocked changes can still be written despite conflicts. Check each rendering path separately.

| Task | Arguments |
|---|---|
| Write to a new pack | `inject --module MODULE_ZIP --pack PACK --output NEW_PACK` |
| Export the module and manual integration guide | `manual --module MODULE_ZIP --pack PACK --output NEW_DIR` |
| Check a manual merge | `verify --module MODULE_ZIP --pack PACK` |
| Remove integration in a copy | `remove --module MODULE_ZIP --pack PACK --output NEW_PACK` |
| Restore the ZIP before an in-place update | `rollback --pack PACK.zip` swaps it with its `.modelcore.bak` backup |

Use the `java -jar composer/build/libs/ModelCore-Composer.jar` prefix above. Substitute the current module for `MODULE_ZIP` and the destination pack for `PACK`. Pick fresh paths for `NEW_PACK` and `NEW_DIR`. Use the [static probe](compatibility.md) for other client versions.

## Modules and dependencies

| Gradle project | Directory | Responsibility |
|---|---|---|
| `modelcore-composer` | `composer/` | Shader composition, conflict checks, extension analysis and module validation |
| `modelcore-compiler` | `compiler/` | Model readers, shared scene data, animation, Molang, indexes, data textures and backends |
| `modelcore-pack` | `java-pack/` | Packs, module protocol, wardrobe atlases, validation, cache and transactional output |
| `modelcore-api` | `plugin/src/lab/modelcore/api` | Stable Bukkit Service value types and interfaces |
| `modelcore-plugin` | `plugin/` | Paper runtime, conversion executor, reload and resource-pack delivery |
| `modelcore-cli` | `cli/` | Standalone build tool |

The CLI and plugin in the [module list](../../settings.gradle) share one Java compiler. The compiler and pack modules have no Bukkit, Paper, NMS or CraftEngine dependency. The pack module uses SnakeYAML 2.6 to read [declarative templates](templates.md). A full build reads `templates.yml` and `templates/images/` under the project root, including with `native-only`. Native-only packs omit the 3D tooltip shader that ships in the 26.3 mixed pack.

Production builds need no Python, NumPy, Pillow or local client JAR. The plugin compiles against the real CE 26.12 core as a nontransitive `compileOnly` dependency. The [Bukkit workflow event stub](../../plugin/stubs/README_EN.md) remains compile-only. Neither dependency enters the release JAR.

<a id="coverage"></a>

## Compiler coverage

Use the CLI `version` command to identify a particular artifact. The table compares the Java compiler with the Python reference used during development. See [Models and animation](models.md) for settings and preparation steps.

| Python reference and feature | Java implementation | Limits and diagnostics |
|---|---|---|
| `bb.py`, `gecko.py` geometry and coordinates | `ModelReader` and `Geometry` read Blockbench 4/5, Bedrock geometry and the legacy courier format. They handle hierarchy, pivots, rotations, mirrored axes, box and face UV, inflation and stretching | Missing or cyclic parents fail, as do Bedrock `poly_mesh`, `texture_meshes`, `bind_pose_rotation`, `reset: true` and `material_instance`. Diagnostics identify hidden, unexported or helper objects and missing textures |
| `bb.py` meshes and skeletons | Triangles, reordered and triangulated quads, per-vertex UV, relative armature bones and rigid vertex binding. Animators bind by UUID first, then by a unique name. Excluded hidden bones and non-bone elements never bind to a namesake | Triangulate larger polygons first. Blended weights, faces spanning bones, IK and triangles that collapse after quantization fail |
| `ir.py` interpolation and animation space | `Animation` and `Affine` handle linear, step, pre/post, Catmull-Rom, Bézier, quaternion rotation, global rotation, inherited visibility, clip selection, additive and override layers, per-layer speed and offset | Global rotation in nested attachments uses the nearest mount. Ray rejects jumps that fit neither windows nor V5 subdivisions. Non-bone Blockbench effects produce warnings. Bake complex constraints first |
| `gecko.py` animation files | Explicit paths and matching `.animation.json` files, plus `.animations.json` for blueprints. Destination-key easing includes stepped, sine, power, exponential, circular, bounce and elastic curves | Gecko `particle_effects`, `sound_effects` and `timeline` remain queryable events for the caller to trigger. Custom time updates, delays and dynamic weight controllers are unsupported. Unknown interpolation fails |
| `molang.py` expressions | `Molang` and `Easing` support compile-time parameters, local assignment, variable fallbacks, conditionals, angle math, interpolation, easing, clocks and server-side sampling providers | Random functions and unbound inputs fail. Expressions allow 1,024 characters, nesting below 64 levels and expansion cost up to 512. See [Molang settings](models.md#molang) |
| `bb.py`, `encode.py` materials and flipbooks | `Flipbook` and `Artwork` handle embedded and external PNGs, horizontal and vertical strips, grids, mcmeta, reverse and ping-pong playback, custom timing, cropping, opacity, emission and independent texture clocks | Ray fits three flipbooks with up to 255 expanded frames each, arranged in columns according to tile width. Interpolation requires [explicit 20 Hz baking](models.md#png). A Ray cube cannot mix clocks or mix emissive and ordinary faces unless the whole cube emits light. Texture sharing requires identical crops and content. Arbitrary tile merging is unavailable |
| `bb.py`, `ir.py` attachments | Child models mount to bones or locators with translation, rotation, positive uniform scale, nesting and child clips. A warning identifies restarts when the child period does not divide the parent cycle evenly | Up to four levels, 16 direct attachments per model and 64 model files overall. Negative or nonuniform scale fails |
| `wardrobe.py` outfits | `Wardrobe` builds a 256² atlas with bindings for seven body parts, animation, per-frame bounds, orientation and materials | 1–96 cubes, up to 120 frames. Triangles, shear, reflection, flipbooks and excess sampling fail. The compiler preserves the requested frame count and warns about texture rescaling |
| `encode.py` Ray v5 | Primary backend. `MotionTable`, `TrackEncoder`, `RayTile` and `Index` encode five- or seven-word primitives, fixed-point poses, shared materials, BLAS, TLAS and a window directory | Keeps the full input geometry. Some Python optimizations for lossless internal-face removal, arbitrary tile layouts and per-window trees remain unavailable. An explicit cull request warns that faces are retained |
| `encode.py` Mesh | Experimental backend. `Mesh` builds 4×6 descriptors for static cubes and triangles, including south/east carriers, corners, UV offsets, normals and lighting | Static textures and bind pose only. Tests cover the byte layout. Subgroup decoding still needs a real client check |
| Vanilla Native | `NativeModel` exports static world models. `NativeRig` adds constrained rigid tracks for use through the `NativeDisplay` plugin API. The `native` ZIP omits core shaders and Ray indexes | Only vanilla-compatible cubes. External animated textures retain vanilla timing. [Emission](models.md#native-light) uses vanilla element light floors. Initially hidden bones fail. Motion also rejects steps, visibility changes, shear, reflection and relative scale that cannot be decomposed |

## Animation compression and error

The compiler groups geometry by its nearest moving ancestor. It compares sampled matrices relative to the bind pose and checks visibility to separate static, rigid and affine groups. Reference samples include a dense grid, keys, left limits and stationary points of fixed Catmull-Rom and Bézier curves. Bézier parameters map back to clip time through the time controls. Additional unevenly spaced probes reduce the risk of sampling only periodic zeros in layered and procedural curves. Jumps must align with window boundaries or V5 subdivisions.

Each group starts with a constant transform. The compiler quantizes the track, then simulates GLSL normalized quaternion interpolation, affine interpolation or a hold. At each probe it checks visibility, singularities, determinant sign and maximum coordinate displacement over the bounds. Failed groups get up to 16 times the initial grid density in that window, subject to the overall evaluation budget. A track that still fails stops the build. For some nonprocedural tracks the compiler evaluates the original clip with fewer knots and accepts the smaller representation only if the measured maximum error does not increase. Duplicate tracks can share storage. Adjacent window endpoints overlap in storage only when every encoded word matches.

The default pose tolerance is 0.05 data units at the checked samples. Finite sampling cannot guarantee a continuous error bound for arbitrary high-frequency Molang, layered motion or nonmonotonic time mappings.

For Native motion, `NativeMotion.plan` compares each part’s visibility and transforms across clips relative to its first visible pose. `NativeRig` then encodes the group tracks. The limits are 64 groups and 1 MiB of tracks per model. At least one clip must have a positive duration. On 26.x, `native_frames` can also bake suitable loops at 10 or 20 Hz for playback on one entity while keeping the original rigid tracks.

The plugin uses `NativeDisplay` to create, remove, pause, resume and scale groups of displays and to change update rates by distance. Defaults allow 64 displays per model. They update at 10 Hz within 24 blocks and 5 Hz out to 48 blocks. Updates pause without a ready viewer in range. Distance thresholds have two blocks of hysteresis by default. See the [plugin API](plugin-api.md) for dual backends, sampling and playback, and [revision 8](reports/compiler-rev-08.md) for load measurements.

## How the converter publishes results

`ConverterService` reads settings before submitting work. Source queries, trial builds, conversions and reloads share one slot until the callback finishes. A worker reads inputs, compiles models, writes PNGs and ZIPs, hashes files and validates artifacts. Bone and template preparation share this worker, with up to eight outstanding preparation requests.

On standard Paper, the callback rechecks file stamps, swaps directories and publishes runtime state on the main thread. The region-aware branch uses the original connection’s entity scheduler for player callbacks and the global scheduler for other callbacks. If scheduling fails or the connection retires, staging is released. Disabling the plugin interrupts work, suppresses stale callbacks and defers cleanup until the worker exits. The scheduling branch alone does not establish Folia support. See [Compatibility](compatibility.md).

### Work and memory budgets

- `PackBuilder` takes the smallest of the requested concurrency, model count and estimated budget. It allows one worker per 64 MiB, with a minimum of one and a maximum of 16. Model jobs divide the budget and share a deadline. File chunks, image progress, sampling, indexing and archive operations include timeout or interruption checks. Blocking I/O, JVM garbage collection and third-party calls can exceed the deadline.
- Limits include 32 MiB per model input, 2 MiB per model configuration, 4096×16384 per PNG, 5,000 bones, 32,000 triangles, 3,600 seconds and 50,000 keys per clip, 16 clips per carrier and 1,024 windows per Ray clip. Bone and geometry counts also bound total evaluations. Estimates precede large allocations and image decoding. **`--memory-mb` cannot enforce a hard heap or process limit.**
- `Budget` tracks reservations per worker and per build, and supports release from another thread. Estimates cover images, track grids, retained results, cache reads and archives. ZIPs stream into staging files. The standalone `native` export writes one model at a time, releases its inputs and checks cumulative output. A regular build retains resources awaiting archival. Cancellation waits for workers to exit before clearing staging and outstanding reservations.

### Disk cache and deployment snapshots

- Under `modelcore-v5`, `ModelCache` hashes the compiler version, V5, protocol 1.0, target version and pack format, backend, raySteps, all model options and dependency digests with SHA-256. Dependencies include attachments, external PNGs, animation and material files and the absence of optional files. Wardrobe keys include the manifest and model paths. The standalone composition cache includes vanilla shaders, GLSL, module metadata and adapters. The module and full archives use separate keys derived from their sorted final entries.
- An ordinary hit still requires model parsing, dependency checks, artifact copying and validation. The CLI counts only model hits in `cacheHits`. Callers can observe other hits through `Progress.diagnostic`. Entries undergo size and checksum checks. Models and outfits also get PNG dimension checks. Corruption triggers a rebuild. Temporary files replace entries atomically under a cross-process lock, falling back to regular replacement under the lock when needed. Limits are 24 MiB per entry, 256 MiB total and 512 entries. Cleanup removes entries unused for 30 days and temporary files older than a day.
- In the same process, the plugin can reuse a snapshot from a previous full build. It rescans the catalog and checks options, dependencies, absent sidecars, `templates.yml`, template images and all five published files. A match skips model parsing and packaging. Trial builds leave the snapshot unchanged. Disk caches survive restarts.
- On reload, unchanged pack version, hosting mode, URL, prompt and required setting preserve the request ID and player state and skip a duplicate send. New players and changed settings still follow the regular delivery path.

<a id="tests"></a>

## Regression checks

Run these commands at the repository root with JDK 25. In PowerShell, replace `./gradlew` with `.\gradlew.bat` and quote `'-PpaperBaseline=1.21.11'`.

```sh
./gradlew check
./gradlew -PpaperBaseline=1.21.11 :modelcore-plugin:check :modelcore-api:check
```

The [standalone test launcher](../../gradle/test/StandaloneTest.java) looks for compiled test `main` methods in each module. JUnit Jupiter runs regular tests. The first command covers JAR builds, the CLI, isolated API loading, Composer and plugin regressions. The second checks class file versions and the descriptor for the older plugin and API build. Use `-PpaperLibs=DIR` for a complete local Paper library directory. `-PpaperApiVersion=VERSION` changes the Maven version only. Select the build target with `paperBaseline`.

### Isolated build outputs

The [build script](../../build.gradle) selects the output directory before resolving test and JAR paths. The older baseline uses `build/paper-1.21.11/classes/java/test` in each module. The default uses `build/classes/java/test`. The [standalone launcher](../../gradle/test/StandaloneTest.java) checks the actual class source to prevent accidental reuse. The [binary compatibility test](../../gradle/paper-test/ApiNegotiationTest.java) loads both JARs independently, checking their class versions and the [service probe](plugin-api.md). CI covers both build orders. Verify deployments with the corresponding server and client.

### CI and the reference implementation

[GitHub Actions](../../.github/workflows/check.yml) also tests the packaged CLI, Composer, plugin and API and runs reference decoder tests and CPU comparisons on Python 3.12. Neither job launches the game. To repeat the Python checks, use an isolated Python environment and the default mixed 26.3 pack built earlier.

```sh
python -m pip install -r requirements.txt
python -m unittest discover -s tests -p test_ir.py
python -m unittest discover -s tests -p test_encode.py
python -m unittest discover -s tests -p test_flipbook.py
python tools/java_equivalence.py --java-dist build/example-dist --output build/equivalence.json
```

[requirements.txt](../../requirements.txt) specifies Pillow 9.1 or newer and NumPy 2.0 or newer. Install `psutil` for performance and external model scripts. Offscreen GPU checks also need a Python reference pack, desktop OpenGL, the 26.3 client JAR selected by `MODELCORE_CLIENT_JAR` and the LWJGL and Gson classpath from `1.21.11/runtime.json` under `MODELCORE_RUNTIME_ROOT`. With `MODELCORE_RUNTIME_ROOT` unset, each version checks `qa/runtime/` in the repository first, then `.modelcore/runtime/` under the home directory. In the absence of `MODELCORE_CLIENT_JAR`, the bench can read the client path from `26.3/runtime.json`. ShaderC compilation checks need the corresponding local libraries. See the [revision 6 reproduction steps](reports/compiler-rev-06.md#reproduce) and the [client test harness](../../tools/client/README_EN.md) for in-game checks.

The repository currently keeps its paired samples in `blueprints/wayfarers` with an empty `pack/gallery.json`. Use the following command to build a temporary Python reference from the same blueprints and compare the models selected by the tool and two outfits. For an existing matching pack, replace `--build-reference` with `--python-pack PATH`. The two options are mutually exclusive. Automatic reference generation requires `--gpu`.

```sh
python tools/java_equivalence.py --java-dist build/example-dist --gpu --build-reference --output build/equivalence-gpu.json
```

## Previous measurements

- [Revision 6](reports/compiler-rev-06.md) traces 44 differing pixels and records JFR allocation samples and failed external models.
- [Revision 7](reports/compiler-rev-07.md) covers Native motion, Purpur, external models and eight Iris shader packs.
- [Revision 8](reports/compiler-rev-08.md) records packet traffic, frame times and server load with multiple models and two clients. See [Compatibility](compatibility.md) for the scope of client testing across versions.
