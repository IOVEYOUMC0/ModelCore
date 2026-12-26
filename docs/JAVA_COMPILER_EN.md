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
native  export vanilla items and rigid group parts for backend=native. Use build for server tracks
check   verify protocol, ZIP/CRC, catalog consistency and receipt
version print compiler and cache protocol version
```

`native` has no Ray/Mesh data texture, spatial index or core-shader override. `build` refuses to overwrite a
non-empty directory by default. Paper compiles into a sibling staging directory and gives successful output to
the existing install, backup and rollback path.

## Current coverage

The [coverage matrix](JAVA_COMPILER.md) and [measurements](compiler/JAVA7.md) cover compiler `2.0.0-java-7` against local `94905038`. See [pixel analysis and JFR](compiler/JAVA6.md) and the [new benchmarks](compiler/benchmark-java7.json).

| Reference | Java implementation | Remaining limits |
|---|---|---|
| Blockbench and Bedrock | Cubes, pivots, rotations, box and face UV, rigid triangles, quad triangulation, relative armature bones, locators | Bake IK and blended skinning first. Unsupported Bedrock meshes and material instances fail |
| Animation | Linear, step, pre/post, Catmull-Rom, Bezier, global rotation, quaternion interpolation, visibility and layers | Jumps must align to a representable window. Arbitrary procedural extrema are unverified |
| GeckoLib and Molang | Sidecars, destination easing, clocks, bounded assignments, compile-time parameters, arithmetic, logic, conditionals and easing functions | No dynamic entity state, random functions or null coalescing |
| Materials and composition | Cropped artwork, shared textures and face data, vertical flipbooks, independent clocks, uniform-scale attachments | Up to three books of 255 frames. Interpolated textures and nonuniform attachment scale fail |
| Wardrobe | Body bindings, packed fixed-point poses, per-frame bounds and orientation | Cube geometry only, 96 cubes and 120 frames at most. Shear and reflection fail |
| Ray | Primary v5 GPU backend. Static and moving groups, adaptive rigid and affine tracks, shared records, conservative clip trees | Retains internal faces. Layout and acceleration structure can differ from Python |
| Mesh | Experimental static raster descriptors with triangle support | Requires appropriate shader and subgroup support |
| Native | Static vanilla world geometry plus an experimental Java rigid-motion exporter and `NativeDisplay` plugin API | Cubes only. Dynamic groups reject triangles, flipbooks, emissive materials, hidden bones, shear, reflections and non-rigid scales |

The fitter checks decoded poses at dense sample times, authored knots, left limits and selected Catmull-Rom and Bézier extrema. It uses additional nonuniform probes for expressions and layered curves and refines failing windows within the evaluation budget. It checks visibility, singularities and reflection signs. The default maximum displacement is 0.05 data units at the checked points. Finite sampling cannot guarantee a continuous error bound for arbitrary expressions. Adjacent windows can share endpoints when every encoded word matches.

## Transactions and threads

Paper queues one conversion or reload at a time. Worker threads handle building, compression and file validation. The main thread handles the callback, file stamp check and publication. Cancellation is cooperative. Shutdown suppresses pending callbacks and cleans staging after workers exit. Time spent in blocking operations and GC can exceed the deadline.

The build tracks estimated memory reservations across at most 16 model workers and the build coordinator. Admission checks cover file sizes, image dimensions before decoding, model complexity and sample counts. This does not isolate the server heap. ZIP output streams into staging files. Cache keys include compiler and protocol versions, Minecraft target, options, backend, ray steps and dependency hashes including absent sidecars. Wardrobe, standalone shader composition, module and pack archives have separate content keys. Entries are checksum-checked and replaced under a file lock. Limits are 24 MiB per entry, 256 MiB total, 512 entries and 30 days of inactivity. Cache hits still read inputs and verify artifacts. Unchanged pack content and delivery settings preserve the active player request and status.

## Regression checks

Run `./gradlew check` with JDK 25 and public Maven repositories. Jupiter discovers regular tests and the standalone launcher finds compiled test mains. The workflow also exercises the packaged CLI, Composer, plugin and API, then runs Python reference and CPU differential checks. Desktop GL comparison needs local game assets and a compatible LWJGL runtime. Local checks covered one player on Purpur, Native multi-entity playback and eight Iris shader packs. Upstream Paper, Ray/Mesh under shader replacement and multiplayer performance remain unverified.
