# Animation sync, Native runtime and furniture verification

[简体中文](../../zh-CN/reports/runtime-extensions-2026-12-29.md) · [Runtime API](../runtime-extensions.md) · [Drivers](../plugin-api.md#multi-model-animation-sync) · [Performance](../performance.md) · [Emission and module tests](native-modules-2026-12-29.md)

Runtime extension verification on 2026-12-29 used Windows 11, an Intel Core i9-13900HX with 24 cores and 32 threads, JDK 25.0.3 and Gradle 9.2.1. Timings describe these samples on this machine. Use the fixtures below to check another deployment.

## Integration and acceptance

The initial review ran adjacent module tests and traced service discovery, exported tracks, displays, transport and owner cleanup. Playback, entity hosts and the CE pack workflow reuse existing code. Classes below live in the [runtime](../../../plugin/src/lab/modelcore/) or [compiler](../../../compiler/src/lab/modelcore/compiler/).

| Capability | Starting point | Result and checks |
| --- | --- | --- |
| A Points | `NativeControls`, `NativeBonePose` and bulk sampling covered part of the query path | `BonePoint` and `NativeSampler.bones` expose empty nodes, full paths, merged geometry and offline sampling. `RuntimeBonesTest` and `RuntimePipelineTest` check root composition, repeated reads, LOD and offline sampling without display IDs |
| B Attachments | Entity hosts existed. Runtime attachments were missing | `NativeMounts` copies items, borrows or owns children. Tests reject cycles, roll back failed replacements and check sleeping descendants, destruction and stale handles |
| C Mixing | Track masks and a mixer existed. Per-channel interruptions were missing | `AnimationMixer` and `AnimationRuntime` preserve lower channels. Mixer tests cover 40% of 90° at 36°, an additional 8° at 44°, interruption, weights and repeated priority changes |
| D Viewer appearance | `NativeViews` and `PacketDisplays` supported representation preferences and batches. Real entities lack private transport | `NativeLooks` merges properties per connection and shares equivalent poses. Tests cover reconnects, owners, invalidated action pages, missing points and a single logical event stream |
| E Springs | Programmatic edits existed without physical state | `NativeSprings` modifies local rotation after mixing. Tests exercise API and `runtime_springs` settings, limits, convergence, pause, reset, sleep, repeated reads and multiple viewers |
| F Furniture provider | The optional resource workflow had no blueprint binding | `CraftModels` accepts only `modelcore/`. Live CE dispatch covered another provider, repeat binding, an empty variant, removal and chunk unload |
| G Furniture elements | Private audiences existed without a CE factory | `CraftElements` and `FurnitureRuntime` create separate instances and restrict connections before tracking. `CraftFurnitureTest`, server and two-client checks covered conditions, ordering, deactivation and reactivation |

Groups exposed by `ModelCoreService.animationSync()` use the existing drivers and playback path. `ModelCoreRuntime.tick` updates hosts, advances groups through `AnimationSyncImpl` inside a packet batch and then runs `ExternalDisplays` and world rendering before flushing the batch. The runtime base requires a matching clip without an automatic state-machine conflict. Other layers, programmatic edits, springs and attachments stay active. Each group owns its driver and requires the same service, owner and world. Queries and rendering do not advance time.

## Fixed inputs and lifecycle

The [math test](../../../plugin/test/AnimationSyncMathTest.java) and [display path](../../../plugin/test/RuntimePipelineTest.java) use fixed expected values. There are 20 ticks per logical second. The previous rate applies up to each command boundary. Two-, three- and five-second clips take the fractional parts of `u`, `−0.5u` and `1.5u + 0.25`. Logical time crosses the 24000-tick carrier wrap without resetting.

| Tick | Command | u | A | B | C |
| --- | --- | --- | --- | --- | --- |
| 0 | +1 | 0 | 0 | 0 | 0.25 |
| 5 | — | 0.25 | 0.25 | 0.875 | 0.625 |
| 20 | — | 1 | 0 | 0.5 | 0.75 |
| 25 | +0.5 | 1.25 | 0.25 | 0.375 | 0.125 |
| 35 | Pause | 1.5 | 0.5 | 0.25 | 0.5 |
| 45 | Resume | 1.5 | 0.5 | 0.25 | 0.5 |
| 55 | −1 | 1.75 | 0.75 | 0.125 | 0.875 |
| 60 | — | 1.5 | 0.5 | 0.25 | 0.5 |
| 70 | — | 1 | 0 | 0.5 | 0.75 |
| 95 | — | -0.25 | 0.75 | 0.125 | 0.875 |
| 96 | Seek | 2.375 | 0.375 | 0.8125 | 0.8125 |
| 101 | — | 2.125 | 0.125 | 0.9375 | 0.4375 |

D joined at 0.375. With a preserved starting pose of 0.8, it reached 0.675. Changing the ratio from −0.5 to −0.25 held 0.375 and reached 0.25 at u=1.75. Cases include zero, ±2/3, negative positions, cumulative distance, equal source seconds on different clips, endpoint holding, silent seeking, a return from 2⁵⁴ to 0.375, faults and source replacement. Tests check rendered scale, rotation, translation and the base controller on three different rigs.

Markers use (a,b] forward and [b,a) in reverse. Tests cover wraps, ping-pong, deduplication at endpoints, reentrant callbacks, multiple segments in one step and cancellation. Limits are 256 deliveries per subscription per segment, 4096 queued per group and 16 subscriptions per member. The controller has a separate 128-event budget. Joining, silent seeks, representation changes, refreshes and reload alignment do not replay events. Conflicting playback commands fail. Detaching freezes the exact phase by default. Resuming independent playback uses the existing tick resolution. Only custom sources accept `setData`. Check `supports` before calling.

Reload tests resolve unique names on the same page and retire the affected member on clip removal. They cover stale connections, distinct owners with the same name, retired groups and expired services. Remapping PARTS slots requires compatible resources, skeleton, geometry LOD, track, duration and mode, without a controller, appearance or alternative representation. Other combinations require full generation compatibility. Applications can save and reconstruct a `checkpoint`. Callbacks and world objects are outside persistence.

## Server and vanilla clients

- Isolated loopback runs on Purpur 26.3-2660 covered separate processes without CE or stubs, with delayed and immediate CE 26.12-SNAPSHOT startup, both switches off, and an identically named plugin missing CE classes. Service discovery, examples, reload and shutdown passed. The bridge compiles against Maven 26.12. The 26.12.2 review covered source signatures only.
- CE parsed the [furniture pack](../../../examples/runtime-extension/craftengine/configuration/furniture.yml). A separate provider retained its original ID. Checks included an empty variant, reactivation and three valid handles across a live CE reload. Unloading a distant chunk released all three handles. Reloading the chunk restored one blueprint and two elements. Replacing a plugin requires a complete restart because CE has no public deregistration hook.
- Two automated vanilla 26.3 clients loaded the corresponding `ModelCore.zip` through OpenGL on an RTX 5070 Laptop, driver 610.62, 928 × 560 and render distance 4. CE, standalone Paper packets and Bukkit entities produced 43, 31 and 19 screenshots. Each transport compared 84 client local display matrices with server expectations. Maximum component error was about 2 × 10⁻⁷. CE counted 628 submissions with zero Paper fallbacks. The other runs did not measure wire packet counts or bandwidth.
- After 20 natural ticks the first two dials reached 0 and 0.5. A second player joined, then the third dial joined at u=1.25 after a half-speed interval. Phases were 0.25, 0.375 and 0.125. Checks covered reversal, a ratio change, moving away and back, and removing the first display. Two bounded actions reached 1 and returned to 0.4. The dials, base and rotor at progress 0.5 used 0.5, 0.5, 0.875 and 0.5, then all reached 0.75. Matrix comparisons disabled history-dependent springs. A separate visual run enabled them.
- CE and standalone Paper showed 4/3 displays for A/B. Changing and restoring A's action kept B at 3, then undoing B's override gave 4/4. Borrowing a child produced 5/5, removing a transferred child restored 4/4. CE permission checks started at 4/0, reached 4/4 after grant and refresh, automatically dropped to 0/4 after revoking A, then returned to 4/4. Explicit show/hide gave 4/0 and 0/4. The empty variant ended at 0/0. The Bukkit run covered public displays.

These were automated runs. Manual interaction, WAN loss, live Folia and 1.21.11 servers, other CE builds, Vulkan and third-party shader packs remain unverified. PARTS guarantees a common target pose at a logical instant. Client interpolation and delivery times can differ. FRAMES deduplicates quantized closed loops. Explicit Ray sync fails. See the [backend table](../runtime-extensions.md).

## Performance

The [math benchmark](../../../plugin/test/AnimationSyncMathTest.java) used one source and N absolute mappings, with 1000 warmup and 5000 measured steps. Repeated reads and prediction checks happened outside the timer. Times are in nanoseconds.

| Source | N | p50 | p95 | p99 | Evaluations | Callbacks |
| --- | --- | --- | --- | --- | --- | --- |
| time | 1 | 300 | 800 | 1500 | 5000 | 0 |
| time | 100 | 2600 | 2700 | 5600 | 5000 | 0 |
| time | 500 | 6800 | 7300 | 10500 | 5000 | 0 |
| time | 1000 | 13600 | 25700 | 37800 | 5000 | 0 |
| custom | 1 | 400 | 800 | 1300 | 5000 | 5000 |
| custom | 100 | 2500 | 2600 | 5500 | 5000 | 5000 |
| custom | 500 | 7100 | 13000 | 33000 | 5000 | 5000 |
| custom | 1000 | 11600 | 12100 | 17600 | 5000 | 5000 |

The [runtime test](../../../plugin/test/RuntimePipelineTest.java) placed the same two-part dial at the same location. It used 100 warmup and 320 measured steps with test quotas raised to 4096. Timing covers `ModelCoreRuntime.tick` and any selected point reads. Output goes through `PacketDisplaysTest.Wire`. The client, sockets, compression and receiver assertions are outside the measurement. Percentiles are in microseconds. Event and traffic counts cover the measured steps.

- `independent` uses local playback, `sync` uses one custom source and `groups` assigns ten members per group. A single marker subscription on the first member received eight events in every synchronized case. Evaluations equal groups times steps.
- `points` reads ten of 100 instances each step. `extensions` adds one attachment and one spring per instance, alternating ±10° every ten steps, with a separate action for A when present. `poses` counts base skeleton evaluations, excluding rigid fast paths and mirrors. `steps` counts spring advances. `mirrors` and `parts` count occupied groups and parts before cleanup.
- `metadata` counts per-connection updates. `bytes` adds only translation, scale and quaternion float fields. `sends` counts simulated batch submissions. Continuous motion costs additional traffic. There were no steady-state item refreshes. Each case asserted zero remaining parts, owner usage, virtual groups, sync groups, active springs and subsequent packets.

| Mode | Viewers | N | Groups | p50 | p95 | p99 | Evaluations | poses | Springs | steps | mirrors | parts | metadata | bytes | sends |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| independent | 0 | 1 | 0 | 23.50 | 103.00 | 250.50 | 0 | 0 | 0 | 0 | 0 | 2 | 0 | 0 | 0 |
| sync | 0 | 1 | 1 | 17.00 | 116.20 | 336.20 | 320 | 0 | 0 | 0 | 0 | 2 | 0 | 0 | 0 |
| independent | 0 | 100 | 0 | 46.20 | 71.30 | 202.10 | 0 | 0 | 0 | 0 | 0 | 200 | 0 | 0 | 0 |
| sync | 0 | 100 | 1 | 34.60 | 69.70 | 138.30 | 320 | 0 | 0 | 0 | 0 | 200 | 0 | 0 | 0 |
| groups | 0 | 100 | 10 | 38.80 | 58.40 | 140.30 | 3200 | 0 | 0 | 0 | 0 | 200 | 0 | 0 | 0 |
| points | 0 | 100 | 0 | 67.70 | 148.40 | 236.70 | 0 | 3200 | 0 | 0 | 0 | 200 | 0 | 0 | 0 |
| extensions | 0 | 100 | 0 | 124.90 | 239.70 | 405.80 | 0 | 3200 | 100 | 3200 | 0 | 300 | 0 | 0 | 0 |
| independent | 0 | 500 | 0 | 56.90 | 69.40 | 193.00 | 0 | 0 | 0 | 0 | 0 | 1000 | 0 | 0 | 0 |
| sync | 0 | 500 | 1 | 132.70 | 269.30 | 501.50 | 320 | 0 | 0 | 0 | 0 | 1000 | 0 | 0 | 0 |
| groups | 0 | 500 | 50 | 147.20 | 234.00 | 350.40 | 16000 | 0 | 0 | 0 | 0 | 1000 | 0 | 0 | 0 |
| independent | 0 | 1000 | 0 | 110.70 | 174.70 | 370.50 | 0 | 0 | 0 | 0 | 0 | 2000 | 0 | 0 | 0 |
| sync | 0 | 1000 | 1 | 285.50 | 342.50 | 572.80 | 320 | 0 | 0 | 0 | 0 | 2000 | 0 | 0 | 0 |
| groups | 0 | 1000 | 100 | 320.50 | 686.90 | 1195.80 | 32000 | 0 | 0 | 0 | 0 | 2000 | 0 | 0 | 0 |
| sync | 1 | 100 | 1 | 177.20 | 438.10 | 553.00 | 320 | 0 | 0 | 0 | 0 | 200 | 32000 | 896000 | 320 |
| independent | 2 | 1 | 0 | 13.60 | 95.30 | 174.40 | 0 | 0 | 0 | 0 | 0 | 2 | 264 | 7168 | 264 |
| sync | 2 | 1 | 1 | 8.80 | 22.90 | 46.50 | 320 | 0 | 0 | 0 | 0 | 2 | 408 | 11424 | 408 |
| independent | 2 | 100 | 0 | 115.30 | 334.80 | 522.60 | 0 | 0 | 0 | 0 | 0 | 200 | 26400 | 716800 | 264 |
| sync | 2 | 100 | 1 | 177.40 | 262.50 | 336.00 | 320 | 0 | 0 | 0 | 0 | 200 | 40800 | 1142400 | 408 |
| groups | 2 | 100 | 10 | 138.80 | 285.40 | 676.40 | 3200 | 0 | 0 | 0 | 0 | 200 | 40800 | 1142400 | 408 |
| points | 2 | 100 | 0 | 148.50 | 218.70 | 242.70 | 0 | 3200 | 0 | 0 | 0 | 200 | 26400 | 716800 | 264 |
| extensions | 2 | 100 | 0 | 935.00 | 1452.90 | 1676.10 | 0 | 17600 | 100 | 32000 | 100 | 600 | 48000 | 1344000 | 320 |
| independent | 2 | 500 | 0 | 383.40 | 1008.30 | 1115.90 | 0 | 0 | 0 | 0 | 0 | 1000 | 132000 | 3584000 | 264 |
| sync | 2 | 500 | 1 | 662.30 | 1048.70 | 1389.30 | 320 | 0 | 0 | 0 | 0 | 1000 | 204000 | 5712000 | 408 |
| groups | 2 | 500 | 50 | 703.70 | 1018.60 | 1652.80 | 16000 | 0 | 0 | 0 | 0 | 1000 | 204000 | 5712000 | 408 |
| independent | 2 | 1000 | 0 | 1388.20 | 2811.00 | 4060.50 | 0 | 0 | 0 | 0 | 0 | 2000 | 264000 | 7168000 | 264 |
| sync | 2 | 1000 | 1 | 1489.00 | 2448.10 | 3684.70 | 320 | 0 | 0 | 0 | 0 | 2000 | 408000 | 11424000 | 408 |
| groups | 2 | 1000 | 100 | 1747.40 | 2751.30 | 3892.60 | 32000 | 0 | 0 | 0 | 0 | 2000 | 408000 | 11424000 | 408 |

## Build and reproduction

At this stage each baseline passed 448 JUnit tests with zero failures, errors or skips. Counts were compiler 106, Composer 5, pack 69, CLI 6, API 26 and plugin 236. We checked 1.21.11 before building the default target. Separate `javac --release 21` and `--release 25` invocations compiled the four old examples and all six examples with only the published API JAR and public Paper dependencies. Checks covered class versions 65 and 69, exclusion of CE and internal implementations from the API, and exclusion of bundled CE, stubs and test dependencies from the plugin. The Folia test build received artifact checks only.

The default mixed build took 2045 ms cold and 751 ms warm, with 6/6 cache hits and identical `ModelCore.zip` bytes. The dial example used 4356 B, the rotor and base used 8342 B, and the combined client fixture used 12185 B. Setting the `brass_skiff` window to 0.5 and tolerance to 0.02 reduced compiler-reported error from 0.04843 to 0.01895 and increased the default pack from 221544 to 222830 B. Changing sync parameters or audience size does not duplicate resources.

The full Python suite passed 268 tests. Composer standalone checked 21 ShaderC pipelines with two device macro sets. Matching blueprints produced 15 offscreen OpenGL readbacks at 480 × 270. At 0, 0.58 and 1.73 seconds the differing pixel counts were 0/0/3 for `brass_skiff`, 1/0/11 for `post_fox` and 1/2/1 for `tide_coffer`. All six outfit frames matched. Java and Python decoded rays agreed on hit presence, colour, blend, normal and depth within tolerance. Relative to unquantized source geometry there were 2, 1 and 29 colour or emission differences and one depth outlier shared by both coffer encoders. Finite samples cannot guarantee pixel identity.

Run from the repository root with new output directories. Use `.\gradlew.bat` on Windows. Add `--offline` if dependencies are cached. See [building](../building.md) for GPU and local library requirements.

```sh
./gradlew :modelcore-compiler:test :modelcore-api:test :modelcore-plugin:test
./gradlew -PfullBenchmark=true :modelcore-plugin:test --tests '*RuntimePipelineTest.runtimeAndSyncWorkload' --tests '*AnimationSyncMathTest.driverAndAbsoluteMappingWorkload'
./gradlew --no-daemon -PpaperBaseline=1.21.11 check :modelcore-plugin:foliaTestJar :modelcore-api:actorProbeJar :modelcore-api:jar :modelcore-plugin:jar --rerun-tasks
./gradlew --no-daemon check :modelcore-plugin:foliaTestJar :modelcore-api:actorProbeJar :modelcore-api:jar :modelcore-plugin:jar --rerun-tasks
python tools/check_runtime_jars.py
java -jar cli/build/libs/ModelCore-CLI.jar build --output build/runtime-check --jobs 2 --cache build/runtime-cache
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/runtime-check
java --enable-native-access=ALL-UNNAMED -jar composer/build/libs/ModelCore-Composer.jar standalone --module build/runtime-check/ModelCore-module.zip --output build/runtime-standalone.zip --libraries "$MODELCORE_LIBRARIES"
python -m unittest discover -s tests
python tools/java_equivalence.py --java-dist build/runtime-check --gpu --build-reference --output build/runtime-check.json
git diff --check
```

Follow the [dial scenario](../../../examples/sync/README_EN.md) for late joining, reversal and progress, then the [rotor scenario](../../../examples/runtime-extension/README_EN.md) for two viewers and both furniture integrations.
