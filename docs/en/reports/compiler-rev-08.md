# Compiler revision 08 (java-8) · Load from 100 models, Native interpolation and display lifetimes

[简体中文](../../zh-CN/reports/compiler-rev-08.md) · [Documentation](../README.md) · [Previous report](compiler-rev-07.md) · [Current performance guide](../performance.md)

Displaying 100 Native Mantas took 1,000 display entities. At 10 Hz with one viewer, `release10` sent 50,000 metadata packets in a 100-tick steady window. Switching to a stationary clip still cost 2,000 packets during the transition. Once the clip settled, the metadata count fell to 0. These results describe the test environment below.

The baseline was local `main` commit `7c3f0a4e7985c5a0f4aa3b9ee359a72c4fb229e3`. This report covers compiler `2.0.0-java-8` on JDK 25.0.3. The project kept its six Gradle modules, Ray V5, GLSL and the Python reference implementation. Python served only for development checks.

[Scenario summaries](../../compiler/java8/stress.csv) · [Raw ticks, traffic, frames, poses, GC and probe code](../../compiler/java8/traces.zip) · [Builds](../../compiler/java8/builds.json) · [GC](../../compiler/java8/gc.json) · [Interpolation](../../compiler/java8/quality.json) · [External models](../../compiler/java8/corpus.json) · [Ray comparison](../../compiler/java8/equivalence.json) · [API examples](../plugin-api.md)

## Live load with 100 models

The test ran Purpur 26.3 #2660, Minecraft 26.3, Windows 11 and JDK 25.0.3 on a machine with an RTX 5070 Laptop GPU. The server used a 256–1152 MiB heap and `ActiveProcessorCount=4`. Only this isolated server raised the plugin and caller quotas for physical entities to 1,024. Test players joined over loopback. An external manager confirmed the resource version for a local ZIP. The server handled ordinary chunk, entity and player traffic. The setup omitted the wider plugin mix of a busy survival server and the public internet.

Both tables cover ticks 30 through 129 of each scenario, 100 ticks in all. Times are milliseconds. P95 and P99 use the nearest rank. The server's outbound Netty pipeline counted packets after unbundling and before encoding, with a separate count for entity metadata. It counted bytes after compression, encoding and length framing. Totals include other game traffic and exclude TCP/IP overhead. Two-viewer runs sum traffic to both clients. CPU and GL are means for the main client's render-thread CPU time and OpenGL timestamp interval per frame.

### Server tick times

| Run and model | Entities | Mean MSPT | P95 | P99 |
|---|---:|---:|---:|---:|
| base10 Ray Manta (old) | 100 | 1.505 | 1.980 | 2.272 |
| release10 Ray Manta | 100 | 1.401 | 2.067 | 2.574 |
| base10 Native Manta (old) | 1,000 | 2.455 | 3.819 | 4.463 |
| sync5 Native Manta | 1,000 | 2.010 | 3.062 | 3.937 |
| sync10 Native Manta | 1,000 | 2.072 | 3.047 | 3.752 |
| release10 Native Manta | 1,000 | 2.180 | 3.105 | 3.753 |
| sync20 Native Manta | 1,000 | 2.628 | 3.595 | 3.766 |
| release10 Native Lantern | 300 | 1.414 | 2.131 | 2.418 |
| base10 Manta still (old) | 1,000 | 2.313 | 3.749 | 4.669 |
| release10 Manta still | 1,000 | 1.346 | 1.639 | 1.787 |
| pair10 Ray, two viewers | 100 | 1.167 | 1.658 | 1.810 |
| pair10 Native Manta, two viewers | 1,000 | 3.002 | 5.671 | 8.178 |
| pair10 second viewer hidden | 1,000 | 2.234 | 3.406 | 4.430 |
| pair10 second viewer restored | 1,000 | 2.607 | 4.530 | 6.641 |

### Network totals and client frame measurements

| Run and model | All packets | Metadata | Outbound B | CPU / GL ms |
|---|---:|---:|---:|---:|
| base10 Ray Manta (old) | 560 | 0 | 8,495 | 3.08 / 11.20 |
| release10 Ray Manta | 433 | 0 | 7,300 | 3.05 / 11.21 |
| base10 Native Manta (old) | 52,331 | 50,000 | 2,097,970 | 5.47 / 11.20 |
| sync5 Native Manta | 27,240 | 25,000 | 1,054,149 | 5.78 / 11.21 |
| sync10 Native Manta | 52,232 | 50,000 | 2,079,067 | 5.24 / 11.18 |
| release10 Native Manta | 52,244 | 50,000 | 2,079,155 | 5.04 / 11.20 |
| sync20 Native Manta | 102,231 | 100,000 | 4,129,104 | 5.86 / 11.22 |
| release10 Native Lantern | 10,832 | 10,000 | 421,888 | 5.13 / 11.22 |
| base10 Manta still (old) | 52,351 | 50,000 | 498,193 | 5.92 / 11.21 |
| release10 Manta still | 2,240 | 0 | 29,135 | 4.54 / 11.18 |
| pair10 Ray, two viewers | 878 | 0 | 14,976 | 2.77 / 11.20 |
| pair10 Native Manta, two viewers | 104,480 | 100,000 | 4,158,324 | 6.40 / 11.29 |
| pair10 second viewer hidden | 52,504 | 50,000 | 2,084,936 | 5.70 / 11.25 |
| pair10 second viewer restored | 102,464 | 100,000 | 4,134,218 | 5.99 / 11.20 |

### Controls and measurement limits

- `base10` and `sync10` used one player at 10 Hz. `pair10` used two real clients on the same machine at 10 Hz. Each covered Ray Manta, Native Lantern and Native Manta at 1, 10, 25, 50 and 100 models. `sync5` and `sync20` covered both Native models at all five counts. The client drove Ray animation, so there was no corresponding server-side 5/20 Hz transform task. Lantern had 38 cubes in 3 groups, 2 moving. Manta had 34 cubes in 10 groups, all 10 moving. The test added a stationary 2-second clip called `still`.
- The first `new10` implementation sent 1,000 extra packets at the loop seam. Keeping a regular send interval on closed tracks fixed that spike. Even after that fix, `final10` showed a regression with a 2.490 ms mean, 4.441 ms P95 and 6.380 ms P99. `pair10` used the same implementation. The `sync*` runs added pose reuse within one tick. `release10` repeated the 100-model runs and exercised upgrades from an old cache, cancellation, quotas and unloading. The final fix for empty animation entries received automated regression coverage only. All five output hashes for the live fixture matched those from the final build. The two-player tests did not run again with the last pose-reuse changes.
- Each short window was sampled once. Tail latencies may differ for other models. The full switch to `still` sent 2,000 metadata packets before the steady window reached 0. Bulk operations caused spikes. In `release10`, replacing the scene with 100 Native Mantas in one tick peaked at 61.529 ms. Moving across chunks peaked at 20.544 ms, synchronously loading and unloading distant chunks at 121.097 ms, and creating and unloading a world at 167.486 ms. Spread bulk creation across ticks and avoid synchronous chunk generation in game logic. The API in this revision created each whole group synchronously.
- The main window ran at 1280×820 with a 90 FPS cap. The second ran at 640×400 with a 30 FPS cap. CPU timing through `ThreadMXBean` had coarse resolution on this machine. `GL_TIMESTAMP` surrounded `renderFrame`, including frame limiting and GPU waits. The roughly 11.2 ms mean therefore cannot isolate shading cost. The test took no separate GPU measurements for the second window. G1 logs included startup, shutdown and scene changes. `base10` recorded 66 pauses totaling 407.746 ms, `sync10` had 40 totaling 304.857 ms and `release10` had 40 totaling 315.406 ms. Workloads and durations differed, preventing attribution to a single optimization.

## Scheduling, publication and display lifetimes

The server started with Paper's tracking set for the first part at the shared position, then checked pack readiness and visibility. It reused viewer positions within each tick. Stationary clips and paused handles stopped periodic sampling. For clips mixing moving and stationary groups, it skipped stationary groups, compared target values one by one and recognized equivalent quaternions of opposite signs.

Adjacent instances shared a sample and transform only within the current tick and only if their rig, clip, phase, parent transform and scale matched. Each retained its own last sent target and visibility. Spawning still required initializing visibility for online players.

The near, far and sleeping states used hysteresis. Optional adaptive throttling was off by default. When enabled, it extended the interval based on an upper bound on track speed, bounding radius, scale, distance and the requested angular error. This bound covered only the extra reduction in update frequency. The base sampling rate, network latency and client catch-up still affected accuracy. Automated tests checked the boundaries and speed formulas. Sustained load from many viewers crossing LOD boundaries remained untested.

| Action on the test server | Observed result |
|---|---|
| Run `convert` with identical inputs | Old version lost all handles, 100 → 0. The fixed 5, 10 and 20 Hz runs and the two-player retest kept 100 → 100, with playback advancing from 0.50 to 0.75. |
| Change only the duration of `still` from 2 to 3 seconds | All 10 old handles in `new20` received `RESOURCE_CHANGED`. The count fell to 0. |
| Cancel spawning of part 4 | `release10` rolled back earlier parts. The entity count returned to 0. |
| Request 3 more groups with 1,000 entities already present | The first 2 succeeded. The 1,024 quota rejected the third. Removing the temporary groups left 1,000 entities. |
| Move and transform the display, then delete one part | `PART_LOST` fired. Handles fell from 100 → 99 and entities from 1,000 → 990. |
| Unload a chunk, then test world unload | Both cases produced `PART_LOST` and invalid handles. World unload returned `true`. |
| Disable the caller | 0 entities remained. |

`sync10` exposed stale culling bounds in a development cache with the same version. The ZIP matched but the catalog height and animation bounds differed. All 100 groups expired. Subsequent attempts by the probe to move, transform and remove parts through those handles failed. Only the steady samples before reload are usable from that run. The Native cache key then gained the rigid and scaled track report versions. Repeating the CLI build and `release10` with a saved copy of the old cache produced byte-for-byte matches with a fresh directory.

The first `status` interval in `fullStages` covered roughly 8.5 seconds around background `convert` and its commit. Over 170 ticks, `sync5` with an empty cache had a 1.899 ms mean, 2.716 ms P95, 10.565 ms P99 and 13.443 ms maximum. With cache reuse, `sync20` measured a 2.401 ms mean, 3.878 ms P95, 7.076 ms P99 and 13.129 ms maximum. Upgrading an old cache in `release10` gave a 2.440 ms mean, 3.851 ms P95, 9.136 ms P99 and 18.264 ms maximum. Differences in update frequency rule out a direct comparison of cache savings. External pack management left public downloads and online authentication untested.

## Pose error and shader packs

The [release10 pose measurements](../../compiler/java8/quality.json) separate three sources of error. During compilation, replaying Manta's floating-point keys against internal probes yielded a maximum coordinate-component error of 0.00891847 pixels in the author's model space. The server read entity transforms at tick end, when its logical clock had advanced one tick past scheduling. At 10 Hz the target led the reading by 1/40 of a cycle. Across 720 changed targets, the maximum translation-component difference from the decoded track was 4.56×10⁻⁸ blocks and rotation matrix components differed by less than 4.73×10⁻⁸. Ideal piecewise SLERP between the server targets produced a maximum translation-component error of 0.046008 blocks across 2,160 interior samples.

The real client recorded matrices as it extracted render state. Against the logical track at the same wall-clock time, 6,430 translation samples had a P95 component error of 0.12014 blocks and a maximum of 0.26151 blocks. This includes scheduling, network delay and phase differences between client and server clocks. The nearest candidate interpolation was a diagnostic only. In a low-TPS test the server switched its target tick rate to 10, paused and resumed playback, then restored 20. Animation continued. The test did not establish accurate playback of fast curves with infrequent packet updates.

![Triple speed, pause, resume and removal under Complementary Reimagined](../../compiler/java8/iris.jpg)

`new20` used Iris 1.11.7, Sodium 0.9.2 and Complementary Reimagined r5.10. Both checks returned `selected=true` and `fallback=false`. A fixed camera showed triple-speed animation, ground shadows and overlapping translucent test panels. The sample did not cover every layer order, shadow condition or GPU. This round did not repeat tests with other shader packs. Mesh remained experimental. Revision 08 changes were untested on Folia, a live CraftEngine server, a standalone Paper distribution, additional clients or other Minecraft versions.

## Build and grouping costs

The [three rounds of build results](../../compiler/java8/builds.json) include SHA-256 hashes of the JARs and artifacts. Each round paired a cold build using an empty cache with an unchanged warm build. The two versions alternated in separate JVMs, each with a 64–512 MiB heap, two workers and an estimated 512 MiB budget. The project contained three Ray models, animated Native Manta and Lantern, a static translucent sample and two outfits.

Internal CLI times and wall-clock times are medians. The working set column gives the highest peak from the three rounds, including the JVM, native libraries and non-heap memory. The memory reservation was an estimate and imposed no hard limit.

| Build | Internal ms | Wall ms | Peak working set MiB | Model hits |
|---|---:|---:|---:|---:|
| java-7 cold | 1,067 | 1,772 | 140.17 | 0/6 |
| java-8 cold | 1,045 | 1,730 | 154.73 | 0/6 |
| java-7 warm | 371 | 1,083 | 123.68 | 6/6 |
| java-8 warm | 368 | 1,056 | 124.09 | 6/6 |

Cold builds used a larger working set and timings changed little. These samples show no clear improvement in overall memory use or compilation throughput. All 12 mixed packs were 121,078 B with identical SHA-256 hashes. The Ray PNGs for Courier, Manta and Lantern were 3,632, 6,037 and 3,155 B respectively.

The report shrank from 100,152 to 69,991 B. Manta's `still` track dropped from 31,104 Base64 characters to 768. Its `idle` track stayed at 43,392. The encoder compressed only interior records of consecutive identical poses, retaining the endpoints of each constant interval. After report loading, identical clips shared track memory. The vanilla item layout in the pack stayed unchanged. The repository's default three-model, two-outfit project produced a 78,233 B full pack.

The [grouping microbenchmark](../../../tools/bench/NativeGrouping.java) used interleaved linear translations in a separate JVM with 5 warm-ups and 15 measured runs. Times below are medians in ms. The `grouping/` directory in `traces.zip` holds raw nanosecond samples. The first implementation rebuilt an index on every pass and took as much as 10.55 ms for 512 bones in 64 groups. The revision used prior group representatives as track fingerprints. It built a quantized index only on a split, inspected neighboring buckets and checked each candidate exactly. Earlier clips were checked again when tolerance comparisons were nontransitive.

| Bones / groups | Baseline | On-demand index |
|---|---:|---:|
| 64 / 8 | 1.491 | 1.589 |
| 512 / 64 | 4.584 | 5.488 |
| 1,024 / 64 | 8.524 | 9.041 |
| 1,024 / 512 | 9.950 | 9.479 |
| 1,024 / 1,024 | 10.996 | 8.105 |

This measured compilation planning only, including cases above the export limit of 64 groups per model. Smaller group counts showed no consistent benefit. Strict mode compared relative matrices with a default threshold of 1e-7. The optional `native_group_error` setting accepted 0 to 0.05 model-space pixels and grouped by Euclidean displacement at the eight corners of the bind bounding box. Approximate mode narrowed candidates only by history and visibility to avoid discarding rotations around distant pivots.

Native encoding started with a 40 Hz grid and the original keys. It checked the largest coordinate-component error of the bind geometry at floating-point keys and inside each interval, adding probes at nonuniform fractions for complex curves. It bisected intervals as needed and rejected tracks that exceeded the budget or still exceeded 0.05 error. Discrete probes cannot prove a continuous bound for arbitrary procedural expressions.

Rigid tracks kept server report v2. Positive uniform and nonuniform scales used v3 and required unit initial scale, orthogonal relative axes and a positive determinant. Independent bone visibility, sudden jumps, mirroring, degenerate transforms and shear still produced errors. Per-viewer visibility applied to the entire display.

## Backend selection and external references

`native_variant` let a Ray model with one logical ID also produce `<id>.native`. Both paths shared model reading, the `Scene`, decoded textures and dependency hashes. Each cached its encoding using its own settings. Static variants required a static clip. The Native-only ZIP omitted ModelCore core shaders. Mixed packs retained them for Ray. The caller selected a variant using backend and capability queries. The server could not determine whether Iris was enabled. The [API guide](../plugin-api.md) covers pure track sampling, display transforms and resource versions over a display's lifetime.

The separate BetterModel v3 reference was MIT-licensed commit `ca61b8c3110fac7d2ac5526072e5c02e1dc8b978`. Relevant API code included animation caching in `RenderedBone`, the set of viewers in `RenderPipeline` and the separate movement and metadata paths in `TrackerBundlerSet`. In physical entity mode ModelCore kept Paper's tracking and packet delivery, sharing read-only poses within the tick. External plugins could use `NativeSampler` to create their own virtual displays. This revision introduced no production dependency on BetterModel, NMS, PacketEvents, ProtocolLib or CraftEngine. The network probe ran only on the isolated test server.

## 36 sets of external model inputs

The [per-input results, warnings and hashes](../../compiler/java8/corpus.json) cover the first build in each separate JVM, using one thread, a 64–512 MiB heap and a 60-second deadline. For the 18 inputs from [revision 07](compiler-rev-07.md), the pass count rose from 14/18 to 15/18. Further samples came from a newer BetterModel revision and several GeckoLib commits. Deduplication used the content of source files, textures, animations and any texture sidecars. The old baseline kept its original three-file samples. Versions with `mcmeta` counted separately.

The 36 distinct input sets include different revisions of models with the same name. The size columns sum successful builds. Each independently generated pack includes the common overhead.

| Input | Default passes | PNG total B | Pack total B | Median compile ms | Peak MiB | Max pose component error |
|---|---:|---:|---:|---:|---:|---:|
| Blockbench | 4/6 | 145,434 | 313,388 | 864 | 130.73 | 0.04999639 |
| GeckoLib | 24/30 | 309,031 | 1,312,751 | 669.5 | 134.41 | 0.04981774 |
| All defaults | 28/36 | 454,465 | 1,626,139 | 676.5 | 134.41 | 0.04999639 |

- Both placeholder fields in `knight` declared `degrees=180`. The parser read only numeric declarations, preferred explicit settings and rejected conflicts. The newer `demon_knight` had an empty animation entry for hidden `shield_tip`. Only a known hidden bone with no keys or other behavior qualified for a warning. Unknown targets and entries containing keys still failed.
- Both versions of `blue_wizard` used IK. The older version included hair targets, the newer one `ponytail_ik`. This revision required baking IK into ordinary bone keyframes in the source editor. The Java implementation lacked an IK solver and automatic baking.
- Both versions of `gecko_habitat` applied negative inflation to a zero-thickness plane on `root`, reversing the Y extent. Taking the absolute value would have changed winding or geometry, so the compiler reported the invalid extent.
- Both versions of `bike` needed runtime queries. Binding `query.yaw_speed=0.25`, `query.distance_from_camera=5` and `query.actor_count=1` let the baseline sample compile with error below 0.048802. The bindings froze those parameters at compile time. Of the 37 entries in `corpus.json`, this extra run is excluded from the pass rate for the 36 default inputs.
- V5 at the time could not encode interpolated flipbook sidecars for `race_car` and `gecko_armor`. Both inputs counted as failures. The test kept their sidecars intact.

The frozen inputs came from BetterModel `16bd997c` and GeckoLib 1.20.1 `7d6f32db`. Additional MIT-licensed GeckoLib samples came from 1.20.4 `d0b06fe3`, 1.20.2 `71e61785`, 1.19.4 `2e5584ac`, 1.19.3 `f4dc08fc` and 1.18 `4533673f`. The project does not distribute these external models, game files or shader packs.

## Verification and reproduction

- A forced Gradle check reran 28 tasks. JUnit XML recorded 50 tests, including 10 standalone main programs, with zero failures and zero skips. Coverage included the CLI, plugin, Composer, standalone API and cache. All 257 Python reference tests passed with no skips. The client assets came from a local installation. Production builds used Java.
- With the original V5 tolerances, all three models had zero Java/Python discrepancies in decoded hits, colors, normals, blending and out-of-tolerance depth. The three models and two outfits produced 15 offscreen frames at 480×270 with 0 differing pixels. Against unquantized source geometry, 46, 5 and 3 rays still differed in color or glow. Courier had 41 coplanar cases and 3 depth outliers also present in Python. Manta's independent corner error peaked at 0.050895. Its compiler pose report stayed within 0.0493583. Those metrics measure different things. These samples cannot establish equivalence for every in-game frame.
- Use the [revision 06 JDK and client asset setup](compiler-rev-06.md#reproduce). Set each environment variable below to the corresponding checkout. Name the extra GeckoLib directories `geckolib-<version>`. For the original 18 inputs use the [revision 07 corpus](../../compiler/corpus-java7.json). The stress archive contains per-scenario traces, aggregation probes and key events. To recompute pose error, extract `traces.zip` into a separate temporary directory, install NumPy and run `python probe/quality.py release10` at the extraction root. The result is `release10/release10-quality.json`. Run the following commands from the repository root. Use unused output paths under `build/` and let Gradle finish before starting the Python checks.

```sh
./gradlew check --rerun-tasks
python -X utf8 -m unittest discover -s tests -v
python tools/compiler_corpus.py --better "$BETTER_BASE" --extra-better "$BETTER_V3" \
  --gecko "$GECKO_1201" --extra-gecko "$GECKO_1204" --extra-gecko "$GECKO_1202" \
  --extra-gecko "$GECKO_1194" --extra-gecko "$GECKO_1193" --extra-gecko "$GECKO_118" \
  --bound-bike --expect docs/compiler/java8/corpus.json --output build/corpus-check.json
python tools/bench/native_stress.py docs/compiler/java8/traces.zip build/stress.json
```
