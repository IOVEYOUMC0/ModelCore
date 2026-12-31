# Performance measurements and backend selection

[简体中文](../zh-CN/performance.md) · [Documentation](README.md) · [Rendering backends](rendering.md) · [Pilot geometry LOD and simulated traffic](reports/runtime-2026-12-29.md) · [Animation and runtime measurements](reports/runtime-extensions-2026-12-29.md) · [Emission and module tests](reports/native-modules-2026-12-29.md)

**With 100 wedding maid models in view, switching to a single entity per model cut downstream traffic by 93.7%, from 1,361.7 to 86.1 KiB/s. Frame rate stayed around 11 FPS, rising from 10.2 to 10.8 FPS.** Switching poses reduced the number of display entities and transform packets. The client still drew every model layer each frame.

- Keep Native `PARTS` for smooth interpolation in close-ups. For eligible loops at medium or long range, try `FRAMES`. Check the [model options](models.md) and the [API for per-viewer selection](plugin-api.md).
- With shader packs off and each model covering little of the screen, Ray was cheaper in this test. Measure again at the intended camera distance when models fill the screen or overlap.
- For server stalls, check mean milliseconds per tick (MSPT), P95, P99, viewer scans and allocations. For choppy animation, start with client frame intervals. Gains measured in separate experiments cannot be multiplied together.

## Choosing a world and menu renderer

Paper 26.3-175 and one vanilla 26.3 client on Intel RaptorLake-S Mobile Vulkan 101.7085 at 1280×720, FOV 70 and render distance 4. Each cell reports Native / Ray, using the median of the corresponding percentile from three 200-tick windows. The models moved and animated. Coverage counts pixels differing from an empty control. Traffic counts received compressed connection bytes including protocol overhead. The empty frame median was 1.76 ms.

| Scene | Parts | Approx. coverage | Frame P50 ms | Frame P95 ms | Inbound kB/s |
|---|---|---|---|---|---|
| 1 rover | 16 / 1 | 9.7% | 2.25 / 6.36 | 4.08 / 11.02 | 5.2 / 0.24 |
| 10 rovers | 160 / 10 | 41.8% | 5.45 / 29.90 | 12.53 / 34.21 | 54.9 / 2.5 |
| 50 rovers | 800 / 50 | 43% | 20.56 / 57.49 | 36.32 / 75.78 | 264.5 / 12.2 |
| 100 foxes | 1000 / 100 | 14.2% | 3.58 / 9.57 | 6.86 / 13.49 | 602.0 / 24.2 |
| 250 foxes | 2500 / 250 | 20.5% | 7.44 / 14.60 | 10.24 / 19.22 | 1458.5 / 60.2 |

- Try Native for large detailed objects near the camera. For small objects under a bandwidth limit, compare Ray on 26.3 without shaders. The two representations differ in motion sampling, detail and materials. Check image quality, traffic and visible parts per player on your own hardware.
- At 100 Native rovers the median reached 43.67 ms. The equivalent Ray stress step was withheld. A timer capacity check failed at 250 foxes. Complete windows were kept and missing windows collected separately. At 500 foxes, 5,000 parts remained after the cleanup wait and a subsequent Ray count was wrong. These are unsuitable for choosing a universal distance or player limit.
- With budgets off, observing and applying, the client saw 100, 100 and 50 models. Median server model update time was 0.269, 0.334 and 0.320 ms, with inbound traffic of 24.06, 24.07 and 13.00 kB/s. Ranking and residency have a cost. Applying also reduced the number of visible models. Measure in observe mode first.
- The rover’s three levels used 4,379, 3,895 and 3,471 faces. At one fixed camera, median GPU time was 1.238, 1.191 and 1.202 ms, each with 16 parts. Time did not scale proportionally to the face count.
- Median client GPU time for local four-direction, whole-rover four-direction and outside outlines was about 2.97, 5.49 and 6.51 ms. Limit the selection and its screen area. Panels trace separately and cannot share 3D depth. See the [bench](../../tools/client/README_EN.md) and [window aggregation](../../tools/client/field/report.py).

## Moving models on a 26.3 server

One machine ran Purpur 26.3 #2660 and one automated Fabric 26.3 client, using Java 25 and Paper packet transport. The client ran Iris 1.11.7 and Sodium 0.9.2 on an RTX 5070 Laptop GPU, driver 610.62, at 1280×720 in OpenGL. The window stayed in the foreground with VSync off.

The client loaded a local resource pack that matched the server receipt and confirmed its version through the API. The SHA-256 prefixes were `e7eedcabcb80` for the plugin JAR and `f84c7c2c991c` for the pack. Only the isolated load test raised the display quotas to 3,200.

The private wedding maid model had 1,696 bones and 1,547 cuboids. Of 28 tracks in the original `walk` clip, 17 had matching targets. The test kept those 17 and the complete `beg` clip. The compiler still rejected the unbound tracks in the original file. The project does not distribute this model.

Every model moved each tick while looping `walk`. To fit 100 models in view, the grid used scale 0.28 at about 11.5 blocks. Separate front and back checks used scale 0.65 at 4 blocks. `FRAMES` explicitly switched poses at 10 Hz. `PARTS` kept the default scheduler and interpolation. Both drew 7,280 faces per model, including 14 reverse faces added by the [double-sided plane option](models.md#decorations-with-one-textured-face).

### Client frame rate

Values are FPS. The first three data columns have shader packs off. The last two use Complementary Reimagined r5.10. Dashes mark unmeasured combinations for this build.

| Models | Ray | PARTS | FRAMES | Complementary PARTS | Complementary FRAMES |
|---:|---:|---:|---:|---:|---:|
| 1 | 852.8 | 457.8 | 431.6 | — | — |
| 10 | 851.3 | 90.6 | 93.2 | 29.9 | 30.6 |
| 25 | 826.2 | 38.8 | 39.1 | 12.5 | 13.0 |
| 50 | 794.9 | 20.0 | 20.9 | — | — |
| 100 | 615.8 | 10.2 | 10.8 | 2.8 | 3.5 |

FPS came from consecutive render-frame entry timestamps. The measurement windows were 4 seconds for 1–25 models and 6 seconds for 50–100. Screenshots were taken outside those windows. With 100 models and Complementary enabled, the samples included just 13 frame intervals for `PARTS` and 19 for `FRAMES`. Another run with 25 models and BSL 10.1.10 measured 12.4 and 12.9 FPS respectively.

Both shader packs displayed Native geometry. Ray in the world showed only a proxy box with both packs, so the table excludes those frame rates. See [shader pack compatibility](rendering.md) for the reason and [compiler revision 7](reports/compiler-rev-07.md) for other shader pack comparisons.

### 100 moving models with shader packs off

| Backend | Displays | Frame P95 / P99 ms | Mean MSPT | Tick P95 / P99 ms | Packets/s | KiB/s |
|---|---:|---:|---:|---:|---:|---:|
| Ray | 100 | 2.42 / 3.48 | 1.180 | 1.76 / 2.75 | 2,050 | 23.6 |
| Native PARTS | 2,000 | 107.69 / 121.48 | 1.209 | 1.67 / 1.96 | 62,075 | 1,361.7 |
| Native FRAMES | 100 | 97.74 / 99.40 | 1.178 | 1.72 / 1.99 | 3,048 | 86.1 |

Display counts came from the increase in client entities. Netty counted outbound packet objects and bytes written to buffers across the entire connection, including background traffic and excluding TCP/IP overhead. Server timing covered each full tick. Ray, `PARTS` and `FRAMES` had only 3,693, 61 and 63 frame intervals respectively. Treat the tail percentiles as diagnostic.

G1 logs included startup, shader switches and the full test. The server recorded 66 pauses totaling 444 ms, with a 30.9 ms maximum. The client recorded 567 pauses totaling 1,967 ms, with a 32.0 ms maximum. The highest sampled heap occupancy before GC was 520 MiB on the server and 612 MiB on the client. These samples cannot establish peak process memory or memory attributable to the plugin.

This was a short automated run on one machine with one viewer. It did not cover multiplayer, long sessions, human interaction, other GPUs or all material ordering cases. A [separate 100-model stress test](reports/compiler-rev-08.md) used Manta and Lantern and recorded two-viewer behavior, cancellation, unloading and spikes during bulk operations. The models and sample windows differed between runs.

### Animation and pack size

The original `beg` exceeded the sampling budget. Collapsing rigid subtrees whose relative poses stayed constant left 27 sampled bones and 8 moving groups, with a maximum track error of 0.04837 pixels in model space. The `walk + beg` fixture used 36 sampled bones, 20 groups and 772 samples, with an error of 0.04037. All 1,547 elements remained. The test did not exercise all 120 clips. The original `idle` still contained a degenerate scale that Native could not represent.

With other settings held constant, compact JSON reduced the mixed pack from 673,383 to 644,886 B and its unpacked size from 3,689,441 to 2,664,981 B. Of 120 entries, 36 JSON files changed. Parsing them individually confirmed identical structures and values. Two cold builds took 2,137 and 2,155 ms, showing no speedup. Enabling double-sided decorations afterward produced a 644,853 B pack with changes to only 3 Native model files.

### First menu open and reload

JFR sampled JAR verification, Dialog encoding and decoding, and `ItemStack` initialization on first open. The comparison used a separate startup with warm-up before any players joined. Each startup provided a single observation per operation. Times are milliseconds.

| Operation | No warm-up | After warm-up | Reopened after warm-up |
|---|---:|---:|---:|
| Wedding menu command | 122.1 | 31.1 | 5.0 |
| Catalog command | 48.3 | 14.3 | 3.0 |
| First client frame entering the wedding menu | 150 | 56 | — |
| First client frame entering the catalog | 80 | 38 | — |
| Sample placement command | 7.1 | 8.2 | — |

The client recorded the start of the first frame entering each screen class, excluding monitor presentation latency. Warm-up moved some work to startup. Dashes indicate missing observations.

The menu stayed open after conversion and reload with identical content. A cleanup command then removed 1 existing display. The run also checked clip switching, pause and resume. It used a local pack. Repeated internet downloads and live updates with changed content remained untested.

## Encoding and resource sizes for a static scene

The December 25, 2026 run used Python 3.14 and a synthetic scene with no animation. Its 24 non-overlapping axis-aligned cubes had 144 faces sharing one opaque 32×32 random texture. PNG compression used `make_pack.png`. Measurements are medians after 1 warm-up build.

| Backend | Median encode time | PNG | Decoded RGBA | Geometry JSON |
|---|---:|---:|---:|---:|
| Compact vanilla model | — | 3,721 B | 4,096 B | 7,226 B |
| Ray | 60.942 ms | 4,496 B | 9,984 B | 0 B |
| Earlier Mesh format | 159.784 ms | 6,916 B | 47,104 B | not stored |
| Mesh with CPU pose recovery | 183.394 ms | 8,256 B | 23,808 B | 39,014 B |
| Native | 84.274 ms | 4,508 B | 10,496 B | 16,228 B |

The earlier Mesh format used a rectangular table. The revised layout fit 6 faces across each 64-pixel row, roughly halving decoded texture memory. Each face needed an explicit descriptor and compact records. Unused cells in the 4×6 blocks compressed poorly. A second carrier face allowed the renderer to recover rotation and nonuniform scaling already applied by the CPU. PNG and geometry JSON sizes increased, and encoding took about 15% longer in this scene.

Native used less texture area than Mesh and its encoding time was closer to Ray's. The full pack shared its sprite with the GUI preview, retaining Ray headers and data rows. This made it larger than a dedicated vanilla model. The Python reference tool's `--native-only` option cropped sprites to the padded artwork, rebased UVs and removed Ray headers, geometry and animation tables, and Mesh descriptors. For regular Java builds use [`--profile native-only`](building.md).

### Repeat the static test

Run from the repository root in a Python environment that meets [requirements.txt](../../requirements.txt). The [benchmark script](../../tools/benchmark_backends.py) measures CPU encoding and resource sizes only. In `--json` output the field `seconds_median` actually contains milliseconds. The code multiplies elapsed `perf_counter` time by 1,000. Omit `--json` to get a text table headed `median ms`.

```sh
python -B -X utf8 tools/benchmark_backends.py --cubes 24 --repeats 5 --json
```

Two runs on the working tree with Python 3.14.3, NumPy 2.5.5 and Pillow 12.3.0 both produced 39,024 B of Mesh geometry JSON, a 4,587 B Native PNG and 15,900 B of Native geometry JSON. Other comparable resource sizes matched the table. The script generates only the current protocol and cannot reproduce the old Mesh timings. The table retains the measurements from December 25, 2026. These runs do not isolate which code or dependency caused the size changes.

## Offscreen GPU timing

On the same development machine, an LWJGL harness repeated one item draw with 144 Mesh carrier faces 400 times at 128×96 using an NVIDIA RTX 5070 Laptop GPU and OpenGL 4.5. Times are microseconds per draw, excluding world rendering, the GUI, entity updates and resource loading.

| Mesh vertex path | Median draw | P95 | Mean |
|---|---:|---:|---:|
| Earlier vertex scan | 1.28 µs | 1.51 µs | 1.43 µs |
| Explicit descriptors and affine fit for CPU poses | 1.09 µs | 1.66 µs | 1.30 µs |

The revised vertex stage used a fixed number of subgroup broadcasts and a 3×3 affine fit. Median and mean draw times were close to the earlier implementation, with a noisier P95. These small, isolated draw times cannot be converted to Minecraft frame times or FPS.

### Ordinary items and text

The [pack builder](../../java-pack/src/lab/modelcore/pack/PackBuilder.java) enables the Mesh branch only when a catalog model specifies `backend: "mesh"`. The default gallery and packs containing only Ray or Native leave `LAB_ENABLE_RASTER` undefined. Ordinary items then incur no Mesh descriptor fetches in `core/item` or the outline program. Native-only packs omit ModelCore core shaders.

With Mesh enabled, ordinary text still compiles without the Mesh branch. The [world item vertex program](../../pack/shaders/world_vertex.glsl) checks a descriptor signature with 1 texel fetch for an ordinary item. A mismatch skips the next 4 record reads. This replaces the earlier scan of up to 1024 texels.

An ordinary item quad drawn offscreen 500 times on the same GPU measured a median of 0.992 µs and a mean of 1.257 µs with the Ray-only program. With Mesh enabled the median was 0.960 µs and the mean 1.264 µs. The cost of rejecting unrelated descriptors was within the noise of this tiny draw. The result establishes no whole-frame speedup.

### Coverage on December 25, 2026

The offscreen environment had a 26.3 shader archive and LWJGL but lacked a complete playable client. That run left several questions open. It did not measure whole-frame CPU and GPU time, multi-frame baselines for ordinary text and items, varying model and instance counts in the world, ZIP installation or resource reload time. It also omitted `ItemDisplay` resizing, uploads and server tick cost for dynamic Native, Sodium and Vulkan client frame times, and Iris shader pack behavior. A mixed pack containing Mesh still needs separate tests on real OpenGL, Vulkan, Sodium and Iris configurations.

## Other experiments and measurement tools

- The [vanilla client test bench](../../tools/client/README_EN.md) reports `frame_ms` separately from `gpu_ms`. In a light scene compare `gpu_ms.p50` within the same run and check the actual sample count.
- The [December 27, 2026 Manta experiment](research.md) used the 2-second `idle` clip. The [same-chunk viewer scan](../compiler/archive/scans.csv) with 1,024 groups and 80 stationary simulated viewers measured 1.546 ms per tick at P50 for the baseline and 0.169 ms for a cache prototype. Only scanning and simulated delivery were timed. Sparse scenes gained little, and frequent reconnects slightly increased P50.
- At entity ID 1,000 and 10 Hz, [encoded payloads](../compiler/archive/codec-summary.json) for ten transforms and one pose switch were 380 and 35 B per update. This reduced traffic per viewer from 3,800 to 350 B/s, a 90.8% reduction. The calculation excludes initial delivery, compression, protocol framing and downloads. It is independent of the 93.7% decrease for the whole connection above.
- [Item resolution](../compiler/archive/cpu-summary.json) on 26.3 fell from about 705 to 477 ns, with 10 item model layers remaining. A [separate GPU comparison](../compiler/archive/gpu-backends.json) used 640×360, a distance of 3 blocks, an RTX 5070 Laptop GPU, pretransformed batched geometry and no Iris. Median draw times were 69.84 µs for Ray, 3.55 µs for Native with the vanilla item program and 4.29 µs for Native with the mixed pack. These values cannot predict whole-client frame rate.
- For historical compiler baselines, discrepancies and reproduction steps, see [revision 6](reports/compiler-rev-06.md), [revision 7](reports/compiler-rev-07.md) and [revision 8](reports/compiler-rev-08.md).
