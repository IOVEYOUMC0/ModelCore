# Compiler revision 06 (java-6) · Pixel tracing, JFR and external models

[简体中文](../../zh-CN/reports/compiler-rev-06.md) · [Documentation](../README.md) · [Building and testing](../building.md)

Across the same 15 offscreen frames, the number of differing pixels between the Java and Python resource packs fell from 44 in revision 05 to 0. Differences remained against the unquantized source geometry. The proportion of external models that compiled rose from 10/18 to 14/18.

The baseline was commit `9490503849949ac4e40c27d707f92324c43d350e` on the local `main` branch. Both compiler revisions, `java-5` and `java-6`, ran on JDK 25. The baseline CLI had SHA-256 `f0774bae9c8733e3bd3e5cae85c0fade280caa276d4e6e0ea0eb0a627b22bd5d`. Production builds continued to use Java, the V5 data format, the existing GLSL and the six-module Gradle project.

[Benchmark runs](../../compiler/benchmark-java6.json) · [JFR summary](../../compiler/jfr-java6.json) · [44 differing pixels](../../compiler/gpu-java5.json) · [Decoded and offscreen results](../../compiler/equivalence-java6.json)

[External models, baseline](../../compiler/corpus-java5.json) · [External models, revision 06](../../compiler/corpus-java6.json)

## Output size and poses

The test used the same 3 default Ray models and 2 outfits. PNG sizes are bytes after extracting the ZIP entries. Pose counts reflect what the encoder actually stored, counting reused tracks or endpoints only once. Maximum error is the largest coordinate displacement checked in the compiler report, in V5 data units.

| Model | java-5 PNG / poses | java-6 PNG / poses | Python PNG | java-6 max error |
|---|---:|---:|---:|---:|
| courier | 3,298 / 238 | 3,632 / 259 | 5,184 | 0.04021164 |
| manta | 6,298 / 310 | 6,037 / 260 | 8,493 | 0.04935821 |
| lantern | 3,296 / 52 | 3,155 / 42 | 4,975 | 0.01447530 |
| Ray total | 12,892 | 12,824 | 18,652 | |
| Both outfits | 23,553 | 22,171 | 38,036 | |
| Full ZIP | 79,237 | 78,233 | 100,264 | |
| Module ZIP | 88,854 | 87,850 | 109,611 | |

Some procedural motion windows for courier grew from 8 segments to 12, adding 334 bytes to the PNG. Sharing tracks and identical endpoints reduced storage for manta and lantern. The PNGs use lossless compression. The decoded data textures measured 64×34, 64×72 and 64×75 pixels, still totaling 11,584 pixels. The reduction in PNG bytes alone tells us little about GPU memory use.

## Tracing the 44 differing pixels

On desktop OpenGL, `tools/java_equivalence.py` rendered a 480×270 image using each pack's own GUI text shader. The tool sampled every model and outfit at 0, 0.58 and 1.73 seconds. For differing pixels, it instrumented temporary copies of the expanded shaders and recorded the first-layer primitive, hit face, depth, UV cell and fractional coordinates, and alpha. It reversed priority for equal-depth primitives, then read back ray origins and directions for a brute-force intersection test against the decoded geometry. Production shaders stayed unchanged.

Of the 44 differing baseline pixels, 32 changed hits when priority was reversed. These were candidates for coplanar or near-equal-depth hits. Another 6 changed surfaces, 4 hit the silhouette on only one side and 2 changed UV cells. The last two also involved adjacent primitives, so UV quantization alone could not explain them. No difference could be traced to transparency blending alone. For each pack the GPU and brute-force tests agreed on hit or miss, with hit depth differences below 0.03. The tests found no separate evidence of missed BLAS intersections.

| Cumulative changes to the same scene | Pixels differing from Python | Observation |
|---|---:|---|
| java-5 | 44 | The breakdown above accounts for each pixel. |
| Match Python's candidate sampling frequency for procedural tracks while retaining dense validation | 33 | All remaining pixels were sensitive to equal-depth priority. |
| Use a stable surface-area cost sweep for BLAS ordering and retain the median constraint deep in the tree | 1 | On courier at 0 seconds, both brute-force depths at (307,125) were about 165.963539. |
| Match the BLAS quantization margin and round root bounds outward | 0 | The maximum channel difference over 15 frames was 0. |

For rotated boxes, the compiler first enforced the minimum encodable thickness. It then added a margin of 0.006 plus 0.0002 times the length of the half-extents vector. Changes to ordering and bounds can alter traversal and the choice between near-equal hits. Each row builds on the preceding one, so subtracting rows cannot isolate the exact contribution of a single cause. The TLAS still used median splits. The regression limit remained 0.02% differing pixels per Ray frame and zero for outfits.

An independent CPU comparison checked protocol headers, poses, visibility, bounding boxes, primitive corners, ray hits, color, glow, blending and normals. The default pose tolerance was 0.05. The source corner comparison allowed another 0.02 for geometry quantization. The two encodings shared 3,409 hits, with no one-sided hits or color differences. The largest depth difference was about 5.52×10⁻¹². Across 88 outfit frames, the decoded atlases matched pixel for pixel.

Against unquantized geometry, courier, manta and lantern still had 46, 5 and 3 color or glow differences respectively. All 3 depth outliers on courier also occurred in Python, and all involved a change of hit primitive. The maximum corner error of 0.050895 for manta includes geometry quantization. Its independently decoded pose error stayed within 0.049359. The offscreen result applies only to the tested views, times and driver. Other game frames may differ.

## Build time, memory budgets and caching

The benchmark ran on Windows 11 with JDK 25.0.3, `-Xms64m -Xmx512m -Xlog:gc` and 2 workers. Each round used fresh processes, starting with an empty cache and reusing it for a second build in another output directory. Each metric is the median of 3 rounds. Wall time includes startup and exit. Internal build time comes from the CLI's `elapsedMs` field. The peak working set comes from psutil's Windows `peak_wset` reading for the JVM process, including off-heap costs. GC pauses were summed from each process log. Concurrent GC CPU time was not measured.

| Run | Build ms | Wall ms | Peak working set MiB | GC pauses | Total pause ms |
|---|---:|---:|---:|---:|---:|
| java-5, cold | 1,006 | 1,239 | 136.29 | 3 | 13.658 |
| java-6, cold | 1,030 | 1,174 | 131.56 | 3 | 14.461 |
| java-5, warm | 748 | 911 | 134.39 | 3 | 9.110 |
| java-6, warm | 287 | 458 | 103.85 | 0 | 0 |
| Python reference | — | 1,537 | 47.36 | — | — |

Internal cold build time rose by 24 ms and total GC pauses by 0.803 ms. Wall time fell by 65 ms, but variation across the three rounds was too large to establish a general cold build speedup. On cache hits, internal time fell by 61.6% from java-5. The highest working sets across the three rounds for java-6 were 131.98 MiB cold and 105.63 MiB warm. Python read local client assets with different dependencies and concurrency settings.

Separate Java Flight Recorder (JFR) runs used the `profile` settings for 3 cold and 3 warm builds with the same heap and worker count. In java-5, execution samples clustered in `MotionTable.frame`, where the compiler repeatedly computed corners. Revision 06 reused scratch space for corners, matrices and quaternions and made fewer passes over static groups. Cold samples still included `MotionTable.frame` and `MotionTable.measure`. The table shows the three-round medians.

| JFR allocation sample weight (bytes) | java-5, cold | java-6, cold | java-5, warm | java-6, warm |
|---|---:|---:|---:|---:|
| All samples | 133,018,600 | 125,131,384 | 119,787,120 | 39,231,336 |
| Stack includes `Animation.sample` or `apply` | 8,499,512 | 3,524,816 | 0 | 0 |
| Stack includes `Token.read` | 22,476,872 | 22,435,840 | 18,999,368 | 0 |

JFR totals use `jdk.ObjectAllocationSample.weight`. Stack matching counts an event at most once per row. A weight of 0 means no event was sampled. The summary assigns each sample to the first ModelCore method encountered from the top of its stack. Heap snapshots at GC, allocation sample weights and process peaks measure different things. The shared worker budget limits the estimated memory of active work. The JVM can still use more.

The compiler cached models, outfits, standalone shader composition, the module ZIP and the full ZIP separately. Cache hits still required scanning dependencies, assembling entries, checking integrity and copying files. The writer streamed archives to staging files while keeping uncompressed resource entries in memory. In all 3 rounds, both ZIPs, the model catalog, reports and receipt matched byte for byte between cold and warm java-6 builds. The full packs built by the CLI and by Purpur below had the same SHA-256, `7882380557d57ed511735fd1f73f7385f2a4a29ba53aa4664e47f45b96fe5490`.

## External models

The test read the resource directory from BetterModel at `16bd997cf066d184bd9da1dc0de215bdad2feec9` and the Fabric examples from GeckoLib 1.20.1 at `7d6f32db9168a24e14b327c0ad9f8f87dfc204de`. Both local checkouts contained an MIT license and were used read-only. The repository retained input digests, test tools and measurements without copying the external models or textures.

Each model ran once in its own JVM with one worker, the default animation selection and a 60-second build deadline. Other work shared the machine, so timings are approximate. The last four columns cover successful java-6 inputs only.

| Input | java-5 built | java-6 built | PNG total B | Median build ms | Peak MiB | Max reported error |
|---|---:|---:|---:|---:|---:|---:|
| Blockbench | 1/4 | 2/4 | 71,191 | 4,214.5 | 121.41 | 0.04999639 |
| GeckoLib | 9/14 | 12/14 | 179,729 | 3,408.5 | 128.53 | 0.04981774 |

The success rate rose from 10/18 to 14/18. For the 10 inputs both compilers handled, total data PNG size dropped from 134,228 to 119,257 bytes. Revision 06 added `steve`, `parasite`, `gecko_armor` and `jack_in_the_box`. The other 4 inputs failed with these diagnostics.

| Input | Reason |
|---|---|
| `blue_wizard` | Bake inverse kinematics (IK) before export. |
| `knight` | Missing compile-time parameter `degrees`. |
| `gecko_habitat` | Inverted geometry extent. |
| `bike` | Missing `query.yaw_speed`. The model file does not supply its runtime value. |

Successful inputs reached 61 bones and 319 cubes. Pose errors came from the encoder's own checks. The study did not run an independent GPU comparison or test every animation for every external model.

Separate JUnit tests covered complex meshes and long animations. V5 preserved 1,152 triangles in a 24×24 curved mesh. Two identical 120-second translation clips had 240 windows each and shared 241 poses across windows and clips. Tests verified every directory address and track type. Other regressions covered rigid bindings, attachments, visibility, flipbook timing, invalid input and budgets.

## Server and client tests

### Isolated Purpur server

The final plugin ran locally on Purpur 26.3-2660, a Paper fork. Upstream Paper was untested in this run. The JVM used `-Xms512m -Xmx1600m -XX:ActiveProcessorCount=4`. The plugin used 2 workers and an estimated 512 MiB budget. The server listened only on loopback, and no player joined the final run.

With the converter enabled and an empty cache, `modelcore convert` took about 3.006 seconds from issuing the command to committing the result. Two subsequent `modelcore reload` calls took about 0.631 and 0.634 seconds. These timings include command polling and the server's commit work.

| Sample point | Mean MSPT over previous 5 seconds | Max MSPT over previous 5 seconds |
|---|---:|---:|
| Before conversion | 1.1 | 3.0 |
| After cold build commit | 1.7 | 35.1 |
| After both reloads | 2.5 | 36.7 |
| Another 6 seconds later | 0.9 | 1.5 |

The sampling windows overlapped. At about 71.2 seconds of uptime, the server GC log also recorded a 70.062 ms pause. An earlier intermediate build running alongside a local client recorded a 317.638 ms GC pause and a peak of 327.4 MSPT. The samples cannot separate compiler, game and other system load well enough to predict production latency.

The server shut down immediately after the final reload. The plugin finished disabling and left no build staging directory behind. This phase included no prolonged multiplayer stress test or count of real HTTP downloads. Plugin tests covered skipping duplicate pushes when both resources and delivery settings stayed the same.

### Later client tests

During an early trial, the client disconnected after a refresh when its active ZIP had been overwritten in place. The cause remained unresolved. Later trials used normal resource pack delivery and client reloads.

[Revision 07](compiler-rev-07.md) covers dynamic Native export, server playback, HTTP downloads and individual shader pack tests with Iris. [Revision 08](compiler-rev-08.md) covers server and client load with multiple animated displays.

<a id="reproduce"></a>

## Reproduce the comparisons and regression tests

The local Gradle `check` reran 28 tasks. All 10 standalone `main` tests and 29 regular JUnit tests passed with no skips. They covered concurrent budget use and release, timeouts, cancellation, plugin disable, Native-only progress, competing writers to the same name, cache concurrency, capacity, expiry, damage recovery, invalidation after compiler option changes and publication rollback.

Standalone CLI validation, plugin JAR checks, isolated API loading, `javap` and Composer standalone all passed. ShaderC validated 21 pipeline variants × 2 device macro settings. Python unittest discovered and passed 257 tests. GitHub Actions did not run remotely.

These commands follow the historical procedure using current ModelCore filenames and environment variables. The baseline commit used different pack filenames, resource namespaces and environment variables. To reproduce the original measurements, use the CLIs, models and matching scripts from that period with the names they expect. Renaming the ZIP alone leaves its textures outside the namespace the current tools read. The original report identifies the baseline CLI by digest but gives no separate commit or digest for the tested `java-6` CLI. Running the current compiler produces a new comparison.

Run the commands from the repository root with empty or new output directories. Set `JAVA_HOME` to JDK 25. Finish the Gradle build before starting Python so tests cannot open the Composer JAR while Gradle rewrites it. On Windows, use `gradlew.bat` and PowerShell environment variable syntax.

- Full Python and GPU checks require OpenGL, a local 26.3 client JAR (`MODELCORE_CLIENT_JAR`) and a runtime root (`MODELCORE_RUNTIME_ROOT`). The [offscreen harness](../../../tools/bench/gl.py) reads the LWJGL and Gson classpath from `1.21.11/runtime.json` under that root. Point `MODELCORE_LIBRARIES` at the library directory containing LWJGL 3.4.3 and ShaderC.
- Set `BASELINE_CLI` to the baseline CLI. Set `BETTER_ROOT` and `GECKO_ROOT` to the BetterModel and GeckoLib checkouts described above.

```sh
./gradlew check --rerun-tasks --continue
java -jar cli/build/libs/ModelCore-CLI.jar build --output build/new --jobs 2 --cache build/new-cache
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/new
java --enable-native-access=ALL-UNNAMED -jar composer/build/libs/ModelCore-Composer.jar standalone --module build/new/ModelCore-module.zip --output build/standalone.zip --libraries "$MODELCORE_LIBRARIES"
python -m pip install -r requirements.txt psutil
PYTHONPATH=tests python -m unittest discover -s tests -v
python pack/make_pack.py --jar "$MODELCORE_CLIENT_JAR" --output build/reference
java -jar "$BASELINE_CLI" build --output build/old --jobs 2
python tools/java_equivalence.py --java-dist build/new --baseline-dist build/old --gpu --python-pack build/reference/ModelCore.zip --output build/equivalence.json
python tools/compiler_benchmark.py --baseline "$BASELINE_CLI" --client "$MODELCORE_CLIENT_JAR" --rounds 3 --output build/benchmark.json
python tools/compiler_corpus.py --better "$BETTER_ROOT" --gecko "$GECKO_ROOT" --output build/corpus.json --expect docs/compiler/corpus-java6.json
```

The `--expect` option checks the corpus inventory, file digests, previously successful inputs, geometry counts and reported pose tolerance. It avoids machine-dependent assertions on time or memory. For CPU-only comparisons, omit `--gpu` and `--python-pack`. To reproduce the baseline's pixel differences, use `--java-dist build/old`, drop `--baseline-dist` and inspect `gpu.pixels` in the output.

The example below records one JFR run. Give each revision a separate empty cache. Reuse it for the warm run and change both the output directory and recording filename. Start with a fresh cache directory for each round. Keep wall times recorded under JFR separate from the uninstrumented benchmark above.

```sh
java -Xms64m -Xmx512m -XX:StartFlightRecording=filename=build/cold.jfr,settings=profile,dumponexit=true -jar cli/build/libs/ModelCore-CLI.jar build --jobs 2 --output build/profile-cold --cache build/profile-cache
jfr print --json --stack-depth 32 --events jdk.ObjectAllocationSample,jdk.ExecutionSample,jdk.GCHeapSummary build/cold.jfr > build/cold.json
```
