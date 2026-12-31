# Native emissive textures and module lifecycle

[简体中文](../../zh-CN/reports/native-modules-2026-12-29.md) · [Runtime and synchronization tests](runtime-extensions-2026-12-29.md) · [Module switches](../modules.md) · [Lamp project](../../../examples/native-light/README_EN.md)

This report covers the follow-up checks on December 29, 2026 UTC. The earlier report retains its original measurements and test counts. The results below use the updated plugin, exporter and public consumer examples.

## Native export and rendering

[Model options](../models.md#native-light) support integer `light_emission` values from 0 to 15 per cube, `render_mode: emissive` per texture and `lighting: emissive` for the whole model. Native export separates faces with different light floors while retaining bone assignments, UVs, animated textures and LOD. Tests cover 14 export targets, planes, animated atlases, nesting, non-empty geometry LOD, caching and dual exports. A shared Ray scene requires separate source cubes for mixed emission or a uniform value of 15. Rebuild and deliver the pack for new emissive assets.

[The lamps](../../../examples/native-light/pack/lamps.bbmodel) use three cubes, four exported elements and 18 faces on one display entity. The standalone pack is 1,792 B. Dials, base, rotor and lamps together use 13,464 B. A consumer called [RuntimeExtensions.lamps](../../../examples/integration/RuntimeExtensions.java). Two vanilla 26.3 clients sampled the front faces and the ordinary side wall. The table gives red channel ranges on a 0–255 scale across three transports.

| Lighting | Emissive face | Level 7 | Regular face | Regular side wall |
| --- | ---: | ---: | ---: | ---: |
| Override 0 | 189 | 131–133 | 18 | 12 |
| Natural night | 188 | 119–120 | 52 | 35 |
| Override 15 | 189 | 189 | 189 | 127 |

The vanilla element sets a minimum light level. Directional shading, fog and tint can affect the image. Nearby blocks receive no light.

## Module switches and isolated servers

The [default configuration](../../../plugin/src/config.yml) has 12 `modules` options, `converter.enabled` and four `craftengine` options. `/modelcore admin modules reload` applies only these switches. Disabling a feature removes its service, listeners, command routes, tracks or instance resources as applicable. Callers retain items and immutable offline data they already received. When CE is installed, changing `model-provider`, `furniture-elements` or `shader-workflow` rejects the entire reload, identifies the keys and asks for a full restart. The `packets` route can switch at runtime.

- Seven Purpur 26.3-2660 scenarios passed. They cover no CE, immediate and delayed CE 26.12-SNAPSHOT loads, disabled furniture, a plugin with the CE name but missing interfaces, a cold start with most modules disabled and live switching. Listener counts went from 5 to 21 and back to 5. With furniture enabled, counts went from 16 to 14 and back to 16 over three cycles. Refused registration changes left the service and listener counts intact.
- The CE example loaded one blueprint and two independent elements. Reload and chunk unload checks passed. During the two-client run, CE handled 595 submissions, Paper handled 105 by explicit choice, and no errors caused fallback. These counts depend on scheduling and elapsed time. They do not measure TCP packets or wire bytes.
- On Paper 1.21.11-133 with Java 21.0.9, `ActorProbe` reported six parts, one event at 0.4 seconds, zero faults and a surviving host with each of packet and Bukkit transport. The offline test blocked Paper's external version check. Both servers exited normally. This was the extent of live legacy testing.

## Two clients

Two 26.3 client processes loaded the same vanilla pack. The harness recorded UUIDs, transforms and images with OpenGL on an RTX 5070 Laptop, driver 610.62, 928 × 560 at view distance 4. Neither client retained a test display at the end of any run.

| Transport | Screenshots | Matrix comparisons | Largest component error |
| --- | ---: | ---: | ---: |
| CE with live Paper switch | 59 | 84 | 2 × 10⁻⁷ |
| Paper packets without CE | 47 | 84 | 2 × 10⁻⁷ |
| Bukkit entities | 25 | 84 | 2 × 10⁻⁷ |

Across packet routes A/B counts changed from 4/3 to 4/4 after disabling viewer layers, 3/3 after disabling attachments and 0/0 after disabling API and world displays. Enabling the modules again left retired instances closed. The CE audience checks covered 4/0, 4/4, 0/4 and 0/0. Ordinary Bukkit entities lack private audiences. Per-viewer checks were omitted there. Matrix checks cover sampled local transforms. The harness did not measure human network latency or every interpolation frame.

## Build and performance

The [build sequence](runtime-extensions-2026-12-29.md#build-and-reproduction) passed 460 JUnit tests per baseline with zero failures, errors or skips. Counts were compiler 108, Composer 5, pack 72, CLI 6, API 26 and plugin 243. The four previous examples and all six current Java examples compiled separately against the published API and public dependencies. Production and Folia test JAR checks passed. No multi-region Folia server was run. All 268 Python tests passed. ShaderC compiled 21 pipeline variants under two device macro sets. The 15 GPU frames reproduced the nonzero pixel differences in the [previous report](runtime-extensions-2026-12-29.md). The default pack took 2,036 ms cold and 836 ms warm, with 6/6 cache hits. Each archive had 222,830 B and the same SHA-256 digest.

Windows 11, i9-13900HX, JDK 25.0.3. Values are microseconds per runtime step with 100 warm-up steps and 320 samples. Simulated connections exclude network writes and client rendering.

| Metric | n | Viewers | p50 (µs) | p95 (µs) | p99 (µs) |
| --- | ---: | ---: | ---: | ---: | ---: |
| Independent | 100 | 0 | 20.1 | 52.3 | 80.8 |
| Points | 100 | 0 | 64.5 | 122.4 | 212.6 |
| Sync | 100 | 0 | 35.4 | 87.3 | 144.4 |
| Independent | 100 | 2 | 101.8 | 291.4 | 446.1 |
| Points | 100 | 2 | 79.7 | 144.1 | 201.5 |
| Sync | 100 | 2 | 86.6 | 156.0 | 202.0 |
| Extensions | 100 | 2 | 695.0 | 1299.8 | 1496.0 |
| Sync | 1000 | 0 | 290.6 | 428.9 | 597.0 |
| Independent | 1000 | 2 | 1078.0 | 3690.4 | 5462.1 |
| 100 groups | 1000 | 2 | 1582.1 | 4881.7 | 14089.5 |
| Sync 0 | 1000 | 2 | 1764.0 | 12499.1 | 20078.6 |
| Sync 1 | 1000 | 2 | 1645.8 | 3417.3 | 4421.4 |
| Sync 2 | 1000 | 2 | 1323.2 | 1888.3 | 2509.6 |
| Sync 3 | 1000 | 2 | 1589.5 | 2172.9 | 2839.0 |

The single group of 1,000 displays used 320 source evaluations, 408,000 metadata entries, 11,424,000 transform field bytes and 408 simulated submissions per run. No objects remained after cleanup. No metadata was sent without viewers. The first p99 was 20.08 ms. Three isolated samples ranged from 2.51 to 4.42 ms. A separate JFR run reached 2.65 ms. The follow-up JVMs recorded no full GC and a maximum safepoint of about 8.1 ms. The first run had no matching trace, so its cause remains unknown. These samples cannot establish whole-server tick times, capacity or a latency guarantee.
