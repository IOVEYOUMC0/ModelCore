# Compiler revision 07 (java-7) · Native animation, shader packs and resource pack reloads

[简体中文](../../zh-CN/reports/compiler-rev-07.md) · [Documentation](../README.md) · [Previous report](compiler-rev-06.md) · [Next report](compiler-rev-08.md)

All 8 shader packs tested on Minecraft 26.3 displayed Lantern and Manta in motion with the Native-only resource pack. Bliss needed a setting change to show the transparency strip against the sky. Solas needed one for entity shadows. In revision 07, reloading even an identical pack retired grouped displays. [Revision 08](compiler-rev-08.md) covers the fix.

This report covers compiler `2.0.0-java-7` running on JDK 25.0.3. The java-5 baseline came from local commit `9490503849949ac4e40c27d707f92324c43d350e`. The tests kept the V5 data textures, production GLSL, six Gradle modules and Python reference tools.

[Current build guide](../building.md) · [Java/Python comparisons](../../compiler/equivalence-java6.json) · [JFR and the 44-pixel discrepancy](compiler-rev-06.md) · [Three benchmark rounds](../../compiler/benchmark-java7.json) · [External models](../../compiler/corpus-java7.json) · [Server runs](../../compiler/purpur-java7.json) · [Shader packs and frame hashes](../../compiler/iris-native.json)

## Default settings in 8 shader packs

The Native-only pack used vanilla items and textures. The client ran Minecraft 26.3, Iris 1.11.7 and Sodium 0.9.2 on OpenGL with an RTX 5070 Laptop GPU. The test used an existing copy of Complementary Reimagined and 7 packs from Modrinth with verified SHA-512 hashes. No test injected GLSL into a third-party pack. All 8 packs reported the expected filename, `selected=true` and `fallback=false` both on load and immediately before capture.

| Shader pack | Lantern and Manta in motion | Entity shadows | Transparency strip |
|---|---|---|---|
| Complementary Reimagined r5.10 | Visible | Visible | Distinct steps |
| BSL 10.1.10 | Visible | Visible | Distinct steps |
| Complementary Unbound r5.10.1 | Visible | Visible | Distinct steps |
| Photon 1.4 | Visible | Visible | Distinct steps |
| Bliss 2.1.2 | Visible | Visible | Missing against the sky, little separation against the ground |
| Sildur’s Vibrant 2.03 Extreme | Visible | Visible | Distinct steps |
| MakeUp UltraFast 9.6b | Visible | Visible | Distinct steps |
| Solas 3.10 | Visible | None observed | Distinct steps |

![Poses at 25% and 75% from the same camera in all 8 shader packs](../../compiler/iris-native.jpg)

Each follow-up changed one option in an isolated configuration, reloaded that shader pack and captured the same scene with and without the models.

- **Bliss** commented out `TRANSLUCENT_ENTITIES` at line 688 of `shaders/lib/settings.glsl`. Enabling it made the strip visible against the sky. The four input alpha values were 0, 64, 128 and 255. For four 12×12 patches against the sky, the mean absolute RGB differences between frames with and without the models changed from 2.5, 2.3, 2.3 and 2.1 to 2.9, 32.2, 34.4 and 43.1. Color linearity and ordering of overlapping translucent layers remained untested.
- **Solas** disabled `SHADOW_ENTITIES` at line 10 of `shaders/lib/common.glsl` and disabled entity shadows starting at line 120 of `shaders/shaders.properties`. Enabling shadows made both models cast shadows on the ground. Clouds, distant mobs and temporal filtering also changed pixels, so the comparison checked the outlines and a control frame with the models removed.

![Default settings on the left and the corresponding option enabled on the right](../../compiler/iris-options.jpg)

At a fixed camera position and 1280×820 resolution, each pack contributed two paused poses, one looping pose and a pair of frames with and without the models. The default runs produced 40 frames. The two follow-ups added 4. Each capture request used a new filename and checked the write time and PNG integrity, ruling out stale screenshots reused under the same name in an earlier batch. The records label the 25%, 75% and looping poses `a`, `b` and `c`. The figures only crop, resize and label the frames.

Some logs still showed biome variable and block mapping warnings. Coverage was limited to the sampled phases, lighting and GPU. These runs did not check Ray or Mesh with third-party shader replacements.

## Rebuild the Native sample and estimate updates

For the revision 07 procedure, create a separate project with [`examples/manta.bbmodel`](../../../tests/fixtures/v3/examples/manta.bbmodel) and [`examples/lantern.bbmodel`](../../../tests/fixtures/v3/examples/lantern.bbmodel) at the same relative paths. Use the following array as the complete `pack/gallery.json`. The repository project used Ray by default. Run the commands from the repository root, substitute the project path for `PROJECT` and use an empty output directory and a new ZIP filename.

```json
[
  {"file":"examples/lantern.bbmodel","id":"lantern","name":"Lantern","backend":"native","native_motion":true,"animation":"idle"},
  {"file":"examples/manta.bbmodel","id":"manta","name":"Manta","backend":"native","native_motion":true,"animation":"idle"}
]
```

```sh
java -jar cli/build/libs/ModelCore-CLI.jar build --project PROJECT --output build/native-server --jobs 2
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/native-server
java -jar cli/build/libs/ModelCore-CLI.jar native --project PROJECT --output build/native-client.zip
```

`build` produced the report, catalog, module, full pack and receipt needed by the plugin. The built-in converter could also read this project. The full pack contained ModelCore core shaders. For client resources without core shaders, the `native` command built a standalone ZIP from the same inputs. An external resource pack manager could distribute it and confirm the matching version after a successful load. The standalone ZIP lacked server tracks. Replacing the ZIP in the full output directory or reusing the full pack's HTTP digest would break the match. The measured project also included a 16×16 test model with four alpha levels, counted in the sizes and entity totals below.

Use `/modelcore catalog info manta` to check capabilities and estimated update counts, then `/modelcore world place manta idle` to preview it. A plugin could use `modelsWith("vanilla_world")` and `nativeMotion(id)` in the [service API](../plugin-api.md) to select a model. Call `placeNative` for grouped models and retain the returned `NativeDisplay` to pause, resume, switch clips, scale, hide per viewer or remove the display.

| Model | Cubes | Entities / moving | `idle` samples | Updates/s at ≤24 blocks | Updates/s at 24–48 blocks |
|---|---:|---:|---:|---:|---:|
| lantern | 38 | 3 / 2 | 113 | 20 | 10 |
| manta | 34 | 10 / 10 | 113 | 100 | 50 |
| alpha | 1 | 1 / 0 | Static | 0 | 0 |

The nearest viewer who could see the display and had loaded the pack set the rate for the whole group. The default intervals were 2 or 4 ticks. With no eligible viewer within 48 blocks, writes stopped while the logical clock kept advancing. The next update aligned the pose directly on resume or when crossing a loop boundary.

At 20 TPS, assuming one metadata update per moving entity per interval, the two models together required an estimated 120 updates/s nearby or 60 in the farther band. Estimate deliveries from the actual number of tracking viewers. The table excludes spawning, equipment, removal, bundling and bytes on the wire. Export allowed up to 64 groups per model. The plugin default was 256 Native entities in total, also subject to per-owner and global entity quotas.

`NativeMotion` compared transforms across clips relative to the first visible pose. It split groups by visibility and matrix differences, using a checkpoint tolerance of 1e-7. `NativeRig` added key times to a 40 Hz base grid. Each model had a 1 MiB binary data cap. This revision rejected meshes, flipbook animations, emissive materials, hidden bones, step changes, mirrored or degenerate transforms, shear and other nonrigid transforms. Group detection, export sampling and low-rate client interpolation were separate steps. Fast motion remained sensitive to the update rate and client interpolation. Ray's error bounds did not cover intermediate Native frames.

### Why Manta’s fins separated

In the 26.3 client, `net/minecraft/client/renderer/entity/DisplayRenderer.java` at lines 82 and 190–191 applied the entity transform, then rotated the item by π around Y. `renderer/item/ItemStackRenderState.java` at lines 221 and 243–245 applied the item transform. Line 22 of `resources/model/cuboid/ItemTransform.java` translated by −0.5 in the `NONE` context. `Product.create` had already accounted for the Y half-turn on the item side. The bind geometry used `world.origin` as its local reference. A second translation correction around each group's center pulled the fins away from the body during rotation.

The fix used `relative = pose × inverse(bind)` with translation `(relative(origin) − origin) × world.scale / 16`. It removed the experimental per-group center field and bumped the independent server track report to version 2. The cache key included that version, and earlier experimental reports required a rebuild. Ray kept the V5 protocol.

`NativeRigTest` replayed all eight corners of each cube for both models at five phases, with a nonzero origin, 1.25× scale and 2e-6 blocks of tolerance. `CacheTest` checked grouped item JSON against bind geometry, materials and transforms, compared the vanilla-only ZIP and full ZIP entry by entry, and compared all cold and warm build files.

## Compilation and reloads on a one-player Purpur server

The server listened only on loopback. It ran Purpur 26.3-2660 and JDK 25 with `-Xms512m -Xmx1600m -XX:ActiveProcessorCount=4`, two compiler threads and an estimated 512 MiB budget. A separate plugin placed both grouped models and the transparency strip. The Native-only client pack was 42,529 B. Two separate HTTP runs used fresh server cache directories and downloaded the 82,776 B full pack directly, with no Native-only ZIP preinstalled.

| Measurement | First session | Texture-change session |
|---|---:|---:|
| Cold `convert` to commit | 1.065 s | 0.907 s |
| Unchanged `reload` to commit | 0.306 s | 0.304 s |
| Mean / max MSPT over 5 s before conversion | 3.4 / 15.0 | 2.1 / 7.8 |
| Mean / max MSPT over 5 s after conversion | 3.7 / 33.3 | 2.1 / 16.1 |
| Mean / max MSPT over 5 s after unchanged reload | 3.7 / 33.3 | 1.9 / 16.1 |
| Total / max GC pause for the entire process | 632.396 / 85.444 ms | 315.636 / 37.306 ms |

Command times included polling by the loopback test script. The MSPT windows overlapped. Before conversion, the preceding minute had already reached peaks of 635.2 and 468.1 ms. GC totals included startup and login, so they cannot be attributed to one plugin. These runs establish no multiplayer latency ceiling.

The first session made a single HTTP GET. The client stayed `LOADED` after conversion and reload with unchanged inputs. The second session changed the color of an external PNG and restored it. The file size stayed constant as the digest went from A to B to A. There were 3 GETs and 3 `SUCCESSFULLY_LOADED` events. All 5 final files matched a cold CLI build byte for byte. Each MSPT row in the [server records](../../compiler/purpur-java7.json) gives mean/minimum/maximum over 5 s, 10 s and 1 minute, in that order.

The single-client run exercised pause, resume, scaling, per-player hiding, distance changes, removing a single part and disabling the calling plugin. Sampled transforms stayed unchanged while hidden or out of range. Removing one Manta part removed the other 9. A reload retired both groups but left the single alpha entity in place. Disabling the caller cleaned up all 14 entities. Revision 07 skipped redelivery of an identical pack but still cleared grouped handles on reload, so callers had to place those displays again. Upstream Paper, sustained multiplayer use, public internet bandwidth and Folia were untested in this round.

## Build comparison on one machine

The default project had 3 Ray models and 2 outfits. Each of three rounds ran a cold build and one cache hit in separate processes. See [revision 06](compiler-rev-06.md) for the baseline and parameters and [the raw results](../../compiler/benchmark-java7.json) for these measurements. Values are medians. Peak working set came from Windows process samples. The allocation budget estimated active memory and imposed no hard JVM isolation.

| Path | Internal ms | Wall ms | Peak MiB | GC pauses / total ms | Ray PNG / outfit PNG / full pack B |
|---|---:|---:|---:|---:|---:|
| java-5 cold | 1254 | 1559 | 139.34 | 3 / 23.922 | 12892 / 23553 / 79237 |
| java-7 cold | 1275 | 1612 | 134.98 | 3 / 22.005 | 12824 / 22171 / 78233 |
| java-5 hit | 1094 | 1562 | 134.18 | 3 / 18.108 | Same as java-5 cold |
| java-7 hit | 467 | 713 | 105.14 | 0 / 0 | Same as java-7 cold |
| Python | — | 2596 | 90.80 | — | 18652 / 38036 / 100264 |

Internal cache-hit time fell 57.3%. Cold compilation took 21 ms longer. Across the three java-7 rounds, the highest working sets were 137.40 MiB cold and 105.99 MiB warm. Cold and warm files matched in every round. Smaller compressed PNGs alone imply no particular VRAM savings. The allocation stack comparison used the java-6 JFR recording. This round made no new recording.

## Regression checks and reproduction

- Local `gradlew check --rerun-tasks --continue --no-daemon` reran 28 tasks. All 10 standalone main programs and 32 JUnit cases passed with no skips. Coverage included 4 artifacts, cache recovery, cancellation, Native track replay, grouped ZIPs, cache invalidation for translucent materials and the API. CI added checks for the standalone API and new plugin classes. Remote GitHub Actions had not run at the time.
- All 257 Python tests passed with no skips. CLI build/check and Composer standalone passed. ShaderC checked 21 pipeline variants × 2 device macros. The separate CPU/GPU comparison JSON matched the [java-6 record](../../compiler/equivalence-java6.json) byte for byte. Across 15 offscreen frames the differing pixel count fell from 44 to 0 with the default pose tolerance still at 0.05. The [revision 06 analysis](compiler-rev-06.md) breaks down the effects of procedural motion sampling frequencies, BLAS ordering and quantization boundary fixes. Against unquantized source geometry, 46, 5 and 3 rays still differed in color or glow. Courier also had 3 depth outliers. Finite samples cannot establish equivalence at every instant.
- The [18 external model reruns](../../compiler/corpus-java7.json) checked input hashes, prior successes, geometry counts and poses. Blockbench passed 2/4 with 71,191 B of PNGs, a median compile time of 1,377 ms for successful builds, peak working set of 129.10 MiB and maximum pose error below 0.049997. GeckoLib passed 12/14 with 179,729 B of PNGs, a 1,060 ms median, 136.39 MiB peak working set and maximum error below 0.049818. Each model ran once alongside Python regression tests. `blue_wizard` needed baked IK, `knight` lacked `degrees`, `gecko_habitat` had an inverted extent and `bike` lacked `query.yaw_speed`. Independent frame-by-frame in-game comparisons did not cover all external models.
- Follow the [revision 06 reproduction steps](compiler-rev-06.md#reproduce) and change the corpus check to `--expect docs/compiler/corpus-java7.json`. The project does not distribute third-party models, the game client or shader pack ZIPs.
