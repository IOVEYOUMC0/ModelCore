# Java Model Compiler

ModelCore's production compiler is a multi-module Java build. The Paper plugin, standalone CLI and future
third-party tools share one implementation. They require no Python, NumPy or Pillow installation and start
no hidden Python process.

## Modules

| Gradle project | Directory | Responsibility |
|---|---|---|
| `modelcore-composer` | `composer/` | Shader composition, conflict checks, extension analysis and module validation |
| `modelcore-compiler` | `compiler/` | Model readers, shared scene data, animation, Molang, indexes, data textures and backends |
| `modelcore-pack` | `java-pack/` | Packs, module protocol, wardrobe atlases, validation, cache and transactional output |
| `modelcore-api` | `plugin/src/lab/modelcore/api` | Stable Bukkit Service value types and interfaces |
| `modelcore-plugin` | `plugin/` | Paper runtime, conversion executor, reload and resource-pack delivery |
| `modelcore-cli` | `cli/` | Standalone build tool |

Compiler and pack code has no Bukkit, Paper, NMS or CraftEngine dependency. Paper types remain in the API and
runtime modules.

## Build and run

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-plugin:jar :modelcore-composer:jar
java -jar cli\build\libs\ModelCore-CLI.jar build `
  --project . --output dist --jobs 2 --memory-mb 512 --cache build\model-cache
```

On Linux and macOS use `./gradlew` and `/` separators. Progress and diagnostics are emitted as one JSON object
per line. Commands are:

```text
build   generate the pack, module, models.tsv, models-report.json and build.json
        add --profile native-only for a complete Native-only directory without core shaders
native  export vanilla items and rigid group parts for backend=native. Use build for server tracks
check   verify protocol, ZIP/CRC, catalog consistency and receipt
version print compiler and cache protocol version
```

`native` has no Ray/Mesh data texture, spatial index or core-shader override. `build` refuses to overwrite a
non-empty directory by default. Paper compiles into a sibling staging directory and gives successful output to
the existing install, backup and rollback path.
`build --profile native-only` rejects non-Native gallery entries while retaining server reports, tracks and
receipt metadata. The converter equivalent is `converter.profile: native-only`.

### Native target versions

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

All listed targets support `build --profile native-only` for a full deployment directory and `native` for a world item ZIP. Use the exact Mojang release ID. Releases with the same format have distinct cache keys and verification targets. Versions 1.21.5 through 1.21.8 use integer `pack_format` in `pack.mcmeta`. Later targets use exact `min_format` and `max_format` pairs. See the [compatibility table](../README_EN.md#compatibility) for plugin and client testing.

On 1.21.x the compiler reserves `display.fixed` for world transforms. It rejects custom `world.display.fixed`, `native_frames` and transforms outside vanilla limits. External renderers can read `NativeSampler.itemDisplayContext()`.

1.21.5 accepts single-axis element rotations of 0°, ±22.5° and ±45°. Versions 1.21.6 through 1.21.10 accept any single-axis angle within ±45°. The compiler groups other rotations by orientation into at most 256 composite layers per item without adding display entities. Rotated layers require uniform display scales. These six releases share the block atlas. The compiler pads static textures and remaps UVs. Animated frame dimensions must be divisible by 16 to preserve atlas mip levels.

```sh
./gradlew -PpaperBaseline=1.21.11 :modelcore-plugin:jar :modelcore-api:jar :modelcore-cli:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project native-project --profile native-only --target 1.21.11 --output build/native-12111
java -jar cli/build/libs/ModelCore-CLI.jar check --target 1.21.11 --output build/native-12111
```

The optional build writes to `plugin/build/paper-1.21.11/libs` and `api/build/paper-1.21.11/libs`. The default plugin still targets Paper 26.3 and Java 25. `paperBaseline` selects the compile-time Paper API. `--target` selects the client resource format.

`TargetTest` covers cold builds, cache hits and standalone exports for all 14 targets. For each release it compares 848 corners from the lantern, manta and moving parts with the 26.3 output. Separate automated vanilla singleplayer runs on 1.21.5 and 1.21.8 loaded CLI packs. A data pack showed the whole manta, then ten parts positioned with Java track samples at 25% and 75%. Screenshots captured distinct wing poses and an alternating red and blue sprite on both releases. The block atlas retained four mip levels. The runs did not exercise remote plugin packets or continuous interpolation.

## Current coverage

Run the CLI `version` command to identify the compiler in a given build. See the [coverage matrix](JAVA_COMPILER.md) and [previous measurements](compiler/JAVA8.md). See [pixel analysis and JFR](compiler/JAVA6.md) and the [new benchmarks](compiler/benchmark-java7.json).

| Reference | Java implementation | Remaining limits |
|---|---|---|
| Blockbench and Bedrock | Cubes, pivots, rotations, box and face UV, rigid triangles, quad triangulation, relative armature bones, locators, UUID-first animator binding with unambiguous name fallback | Bake IK and blended skinning first. Unsupported Bedrock meshes and material instances fail |
| Animation | Linear, step, pre/post, Catmull-Rom, Bezier, global rotation relative to the nearest attachment mount, quaternion interpolation, visibility and layers | Jumps must align to a representable window. Arbitrary procedural extrema are unverified |
| GeckoLib and Molang | Sidecars, destination easing, clocks, bounded assignments, compile-time parameters, arithmetic, logic, conditionals and easing functions | No dynamic entity state, random functions or null coalescing |
| Materials and composition | Cropped artwork, shared textures and face data, horizontal, vertical and grid flipbooks, independent clocks, uniform-scale attachments | Ray packs up to three books of 255 frames in multiple columns. Interpolated Ray textures require [explicit baking](../MODEL_OPTIONS_EN.md#external-png-animations). Nonuniform attachment scale fails |
| Wardrobe | Body bindings, packed fixed-point poses, per-frame bounds and orientation | Cube geometry only, 96 cubes and 120 frames at most. Shear and reflection fail |
| Ray | Primary v5 GPU backend. Static and moving groups, adaptive rigid and affine tracks, shared records, conservative clip trees | Retains internal faces. Layout and acceleration structure can differ from Python |
| Mesh | Experimental static raster descriptors with triangle support | Requires appropriate shader and subgroup support |
| Native | Static vanilla world geometry plus an experimental Java rigid-motion exporter and `NativeDisplay` plugin API | Cubes only. External PNG animations use vanilla timing. Dynamic groups reject triangles, emissive materials, hidden bones, shear, reflections and non-decomposable scaling |

The fitter checks decoded poses at dense sample times, authored knots, left limits and selected Catmull-Rom and Bézier extrema. It uses additional nonuniform probes for expressions and layered curves and refines failing windows within the evaluation budget. It checks visibility, singularities and reflection signs. The default maximum displacement is 0.05 data units at the checked points. Finite sampling cannot guarantee a continuous error bound for arbitrary expressions. Adjacent windows can share endpoints when every encoded word matches.

## Transactions and threads

Paper queues one conversion or reload at a time. Worker threads handle building, compression and file validation. The main thread handles the callback, file stamp check and publication. Cancellation is cooperative. Shutdown suppresses pending callbacks and cleans staging after workers exit. Time spent in blocking operations and GC can exceed the deadline.

The build tracks estimated memory reservations across at most 16 model workers and the build coordinator. Admission checks cover file sizes, image dimensions before decoding, model complexity and sample counts. This does not isolate the server heap. ZIP output streams into staging files. Cache keys include compiler and protocol versions, Minecraft target, options, backend, ray steps and dependency hashes including absent sidecars. Wardrobe, standalone shader composition, module and pack archives have separate content keys. Entries are checksum-checked and replaced under a file lock. Limits are 24 MiB per entry, 256 MiB total, 512 entries and 30 days of inactivity. Cache hits still read inputs and verify artifacts. Unchanged pack content and delivery settings preserve the active player request and status.

## Regression checks

Run `./gradlew check` with JDK 25 and public Maven repositories. Jupiter discovers regular tests and the standalone launcher finds compiled test mains. The workflow also exercises the packaged CLI, Composer, plugin and API, then runs Python reference and CPU differential checks. A separate job checks the plugin and API against Paper 1.21.11 with `--release 21`, including class file versions and plugin metadata. Neither job launches the game. Desktop GL comparison needs local game assets and a compatible LWJGL runtime. Local client checks covered one player on Purpur, Native multi-entity playback, eight Iris shader packs and matching vanilla clients on Paper 26.2 and 26.4.1. The [compatibility table](../README_EN.md#compatibility) describes the limits of those checks.
