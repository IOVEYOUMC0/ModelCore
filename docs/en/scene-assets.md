# Resource variants, standalone compilation and distant views

[简体中文](../zh-CN/scene-assets.md) · [Build guide](building.md) · [Roles and slots](model-roles.md) · [Index](README.md)

## Standalone commands

Build the CLI with JDK 25. The JAR runs on Java 21 without a game or server. Run these commands from the repository root. Use fresh output directories. A relative cache path starts at the project root. Keep the last valid deployment until the new directory passes `check`.

```sh
./gradlew :modelcore-cli:jar
java -jar cli/build/libs/ModelCore-CLI.jar validate --project examples/roles --human
java -jar cli/build/libs/ModelCore-CLI.jar inspect --project examples/roles --model pot --json
java -jar cli/build/libs/ModelCore-CLI.jar optimize --project examples/roles --model pot --output build/asset-hints
java -jar cli/build/libs/ModelCore-CLI.jar compile --project examples/roles --model pot --cache ../../build/asset-cache --output build/asset-pot
java -jar cli/build/libs/ModelCore-CLI.jar build-pack --project examples/roles --cache ../../build/asset-cache --output build/asset-demo
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/asset-demo
```

- `validate` and `inspect` read source assets, check required bones and bind animations. Follow with a build to validate backend constraints. They emit one JSON value by default. Use `--human` for terminal output. Both commands and `optimize` accept `--model` with a resource key or physical ID.
- `dependencies` maps outputs to inputs and `dependents` maps inputs to consumers. Each entry in `models[].inputs` records a relative path and digest. A dash denotes a missing optional file. The template graph describes declared dependencies. The cache uses resolved options and actual file dependencies.
- `compile` takes a physical ID to build a disposable preview and its paired variant. Omit `--model` to build everything. `build-pack` supports the existing build flags. `optimize` previews the Native conservative face culling pass, shows retained and removable counts and explains limitations for Ray-only assets. An output directory receives `optimization.json`. The source files stay intact.
- Failed checks return a nonzero exit code. Review `diagnostics` for the resource key, location, reason and suggested action. Provide local assets for platform extensions. The CLI has no access to a plugin registry.
- Run `inspect` with the same target, profile and Ray step settings as the build. Pass `models[].products[].cacheKey` to `cache-inspect --cache ../../build/asset-cache --key <64-digit-hash>`. Use an absolute cache path when reading without a source project. Missing, truncated, incompatible and stale entries fail without starting a rebuild.

## Namespaces and inheritance

The optional project file `model-resources.json` appends variants to the existing catalog. Keep existing `.ui.json` settings. This example expects `worker.geo.json`, `shared.animation.json`, `base.png` and `blue.png` under `parts/`, using a skeleton like [maid_a](../../examples/roles/blueprints/workers/maid_a.geo.json). Only entries in `models` are exported.

```json
{
  "templates": {
    "demo:base": {
      "file": "parts/worker.geo.json",
      "texture": "base.png",
      "backend": "native",
      "native_motion": true,
      "animation": "idle",
      "animation_file": "shared.animation.json",
      "required_bones": ["/body/right_arm/grip"]
    }
  },
  "models": {
    "demo:one": {"extends": "demo:base", "texture": "blue.png"},
    "demo:two": {"extends": "demo:base", "references": {"animation_file": "demo:one"}},
    "other:one": {"extends": "demo:two"}
  }
}
```

Resolve `file` from the project root. Textures and animations are relative to the geometry directory. The default catalog ID is `demo__one`. Set `id` to override it. Resolution starts with one parent. Then `references` copies same-name options from other resources, followed by the model's overrides. The parent's `id` and `name` are omitted. Maps merge recursively, arrays replace and `null` removes an inherited value, restoring normal compiler defaults. Missing references, cycles and catalog ID collisions are errors. Use full paths in `required_bones` to check skeleton compatibility.

In the [three-variant regression](../../java-pack/test/lab/modelcore/pack/ResourceVariantsTest.java), changing the first skin leaves two product cache hits. Editing the shared animation causes all three variants to rebind and regenerate their products while reusing the cached bind geometry three times. The compiler still verifies the original JSON and textures. Separate geometry caching applies to primary Bedrock models with external curves. Embedded Blockbench data keeps its existing model-level cache. Curves still bind by model batch.

## Cache prototype

The existing `modelcore-v5` container handles checksums, locking and staged replacement. Version checks cover the compiler, target, backend, skeleton, curves, materials and product. Older products without version fields count as misses. The optional geometry section is capped at 4 MiB. Each cache ZIP expands to at most 24 MiB. A normal source build can regenerate a damaged entry. The cache is for local use only.

Measured with the mixed 26.3 package for `examples/roles`, JDK 25, one worker, a 512 MiB heap limit and the existing `build` command. Each process starts a fresh JVM. Each cold build uses a new cache followed by a warm build in a separate output directory. Three rounds followed one warm-up pair. Times use wall clock and the CLI's internal timer. Peak working sets use Windows GetProcessMemoryInfo.

| Metric | Cold | Warm |
| --- | --- | --- |
| Process median (range), ms | 1962 (1916–1991) | 1422 (1377–1446) |
| Build median (range), ms | 1188 (1146–1225) | 663 (639–680) |
| Peak working set range, MiB | 184.7–191.9 | 142.7–148.7 |
| Product cache hits | 0/8 | 8/8 |

At measurement time the cache occupied 278725–278730 B and the pack was 106138 B. Every cold/warm ZIP pair matched byte for byte. The previous cache also achieved 8/8 cross-process hits, with internal medians of 1191/639 ms over three rounds. Embedded shader inputs changed between measurements. These runs establish reuse but cannot establish a speedup from the format change.

## Blockbench prototype

1. Load [modelcore_scene.js](../../tools/blockbench/modelcore_scene.js) from a local file in the plugin manager. Open a model and choose **Tools → ModelCore Scenes**.
2. Check cubes, animated bones, estimated RGBA bytes and possible hidden faces. Matching unrotated contact planes within a group are hints. Inspect transparency, outfit changes and animation before acting. The tool never removes geometry. Choose a bone and confirm **Select bone** to locate it.
3. Enter a catalog ID and a slot or tag. Use **Set slot or add tag**. Each project has its own in-memory companion, 20-step undo and redo. Use **Export companion** before closing. **Import JSON companion** accepts the JSON subset of YAML emitted by this tool and retains unknown fields. Leave your regular YAML file intact.
4. Merge the exported `roles` section into `templates.yml` and run `roles` and `build-pack`. Read `component-tags.<model ID>` in the consuming plugin as `Map<String,List<String>>` and pass it to `Components.Query.tag(name, tags)`. The caller supplies these tags explicitly.
5. Eight [offline checks](../../tools/blockbench/modelcore_scene.test.js) cover model inspection and timelines. A separate run in Blockbench 5.2.4 used the [scene editor](scene-editor.md) to export a two-machine lesson. Reopening and exporting produced the same file. The CLI validated it and the game paused at tick 40. Hidden elements, import options and emissive splits can change compiler counts relative to raw editor cubes.

## Eight-direction distant views

The [standalone experiment](../../tools/bench/impostor.py) generates assets only on request. Set `JAVA_HOME` to JDK 25. Prepare Python, NumPy, Pillow, OpenGL 4.5 and the [off-screen runtime](ray-patch.md). Set `MODELCORE_RUNTIME_ROOT` to the folder containing `1.21.11/runtime.json`. Run `python tools/bench/impostor.py build/impostor-trial` with a new directory to generate eight transparent PNGs, `cards.png` and `results.json`.

This trial compiles the public Tide Coffer at rest in a private build directory. Native automatic LOD removes details up to 3.75 author pixels under the root, reducing faces from 306 to 174. All views share the same orthographic framing, 12° elevation, 45° yaw increments, directional light and nearest sampling. Eight 96×96 files total 11245 B, or 294912 B as RGBA before atlas padding and mip levels. The source PNG uses 1364 B.

NVIDIA GeForce RTX 5070 Laptop, OpenGL 4.5, driver 610.62. GlBench off-screen timer queries covered 20 warm-up draws and three interleaved rounds of 100 samples each. Values are GPU batch times in µs, P50 / P95 / P99 / peak. Simplified lighting used real exported geometry and textures. Other client stages were excluded.

| Scene | Full | Reduced | Card |
| --- | --- | --- | --- |
| 1 × 192² | 2.688 / 3.008 / 3.139 / 5.536 | 2.400 / 2.560 / 2.592 / 3.968 | 1.536 / 1.600 / 1.760 / 6.656 |
| 100 × 48² | 16.832 / 17.218 / 17.408 / 21.664 | 12.672 / 12.928 / 13.060 / 19.488 | 3.616 / 3.840 / 3.969 / 5.664 |
| 4 × 192² (overlap) | 4.832 / 4.898 / 5.088 / 5.952 | 4.224 / 4.258 / 4.353 / 6.592 | 2.368 / 2.432 / 2.563 / 5.312 |

The front card exactly matches its 96×96 source rendering. No card touches the viewport edges. At 22° the front view differs from the full mesh at 553 alpha-mask pixels. The first 45° step changes 723 pixels. Relighting the mesh produces a mean absolute RGB error of 20.751/255 in the overlap. The reduced front mesh changes 28 alpha-mask pixels with an error of 1.767/255.

Two simulated adjacent observers at 21° and 24° start on distinct directions and apply 2.5° angular hysteresis. Distance thresholds at 16 and 32 blocks use two-block margins. Selection, interaction or exact bones restore full geometry. A complete turn causes eight additional card changes and zero mesh changes. This is a state-change count only. Live traffic, client frame times and shader compatibility remain unverified. Angle transitions, fixed lighting and extra synchronization keep this experiment separate and disabled by default.

## Targeted checks

```sh
./gradlew :modelcore-pack:test --tests '*ResourceVariantsTest' --tests '*CachedProductTest' --tests '*CacheTest' :modelcore-cli:test --tests '*AssetCommandsTest'
node --test tools/blockbench/modelcore_scene.test.js
```
