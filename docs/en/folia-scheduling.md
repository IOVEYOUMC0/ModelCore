# Folia scheduling and verification

[简体中文](../zh-CN/folia-scheduling.md) · [Compatibility](compatibility.md) · [Plugin API](plugin-api.md) · [Build and test](building.md)

**For isolated testing only.** The release descriptor omits `folia-supported`. Both builds return `false` from `supportsFolia()`. The separate test jar lets Folia load a restricted virtual Native PARTS implementation. Scheduler simulations and live tests on Folia 26.3-31 are recorded separately.

In the separate test build two automated clients stood at X=0.5 and 8192.5. Each of two region threads confirmed ownership of its player and no ownership of the other. The nearby client saw 10 Native parts, again 10 after reconnect and zero after closing. Menu preflight returned `DISABLED`. This covers the tested world, instance and scheduling path. Legacy Folia, full CE integration, sustained region merges and other interleavings remain unverified.

## Build and rerun

Use JDK 25 from the repository root. The two tasks use separate output directories.

```powershell
.\gradlew.bat --no-daemon :modelcore-plugin:check :modelcore-plugin:foliaTestJar
.\gradlew.bat --no-daemon -PpaperBaseline=1.21.11 :modelcore-plugin:check :modelcore-plugin:foliaTestJar
```

| Paper API baseline | Class files | Descriptor API | Isolated test jar |
| --- | --- | --- | --- |
| 26.3.build.175-stable | Java 25, 69 | 26.1 | `plugin/build/folia-test/ModelCore-Folia-test.jar` |
| 1.21.11-R0.1-SNAPSHOT | Java 21, 65 | 1.21.5 | `plugin/build/paper-1.21.11/folia-test/ModelCore-Folia-test.jar` |

`foliaTestJar` reads the matching `libs/ModelCore.jar`, changes the test copy of `plugin.yml` and checks that the release descriptor omits the flag. Install one matching jar per server. Both API baselines expose `ServerBuildInfo.isBrandCompatible`, `Bukkit.isOwnedByCurrentRegion`, `isGlobalTickThread` and the entity and region scheduler signatures for `runAtFixedRate`. Runtime detection checks the `papermc:folia` brand and retains the older `RegionizedServer` class probe.

## Scope

The [server runs](reports/actor-2026-12-29.md) cover following, attack locators and detachment. No player joined to verify rendering or interaction.

| Platform | Packets | Bukkit entities | CraftEngine | GUI and outfits | Host hiding | Regions |
| --- | --- | --- | --- | --- | --- | --- |
| Paper 1.21.11 | Server without players and packet simulation | Server without players | Optional adapter tests | Existing preview tests, subject to API and pack capabilities | Simulated managed bindings | Main thread |
| Purpur 26.3 | Server without players | Server without players | Unverified | Unverified | Unverified | Main thread |
| Folia test jar | Native PARTS simulation and live 26.3 regions | Rejected at startup | Workflow and transport disabled | Disabled | Disabled | Live movement, observers on distinct owners and reconnect |

Folia allows `placeNative`, `display` and `attach` for compiled Native motion. Select `Renderer.NATIVE` to resolve a Native variant of a mixed model. A following display leaves host visibility unchanged. The test path rejects physical displays, managed or persistent replacement, FRAMES, RAY, Mesh, passenger sharing, item operations, GUI and `onRetire`. Immutable catalog, tooltip and template operations remain available. An API method taking a player also requires ownership of that player. This includes `visible` and `geometry`. A host task cannot access a distant player directly.

## Ownership audit

| Entry point | Owner and outcome |
| --- | --- |
| `ModelCoreRuntime.start/reload/stop`, `ConverterService` | A worker builds and validates files. The global scheduler publishes the verified catalog, sweeps retirements and releases quotas. Identical artifacts and delivery settings preserve instances. A new deployment invalidates old tasks. Shutdown cancels outstanding work without scheduling through a disabled plugin |
| `RegionalRuntime`, `ExternalDisplays`, `EntityBinding` | `attach` verifies ownership before reading a host. One entity task advances each instance and follows its host across regions. A world change, invalid host or scheduler retirement ends it. Retirement callbacks only invalidate tokens |
| `placeNative`, `display` | The anchor region checks the loaded chunk. Fixed anchors can move within their original chunk. Chunk or world unload releases their quota. Following instances ignore unload of a previous chunk |
| `NativeDisplays`, `NativeViews`, `PacketDisplays.begin/flush` | Each instance owns its pose, clock, deadlines, send baselines and encoding caches. A sent-chunk index and numeric position snapshots drive geometry and frequency selection. Alternate representations are rejected at the API boundary |
| `RegionalViewers`, `PackPublisher`, `PacketDisplays.forget` | One player task per connection checks the world, sent chunks, pack state and connection identity. Online lists only supply scheduling handles. World changes, respawn and pack loss invalidate old snapshots. A reconnect with the same UUID cannot inherit old requests or removals |
| `DisplayPackets`, `VanillaPackets` | The producer encodes virtual parts. The player task sends them in order. Folia avoids third-party transports, synchronous entity teleports and visibility changes. Transport initialization failure stops activation |
| Commands, world preview, Dialog and CE | Only console `/modelcore admin reload` and `/modelcore admin status` are allowed with `modelcore.reload`. World preview, interactive menu and CE listeners stay unregistered |

An instance queues at most 64 commands. A display stream queues at most four batches per connection. Each connection has a 4096-ID limit. Out-of-order messages, overflow and failed writes invalidate relative motion. After cleanup the producer rebuilds the latest complete pose. Failed removals retry with backoff from 1 to 40 player ticks. A disconnect or world reset discards obsolete work. Once the plugin shuts down there is no guarantee that final removal packets will arrive. A stale visual may persist until reconnect. The test path never hides a host or creates a physical replacement.

## API and diagnostics

Create a display on its host's entity scheduler. Here `service` is the current `ModelCoreService`, `owner` is the calling plugin and `host` is an ordinary entity.

```java
ModelDisplay display = service.attach(owner, host, "actor", ModelDisplay.Renderer.NATIVE,
    DisplayAnimation.looping(0), 1f, EntityAttachment.FEET);
display.controller().marker("attack_hit", event ->
    owner.getLogger().info(event.seconds() + " " + event.locator()));
```

From another region use `submit`. The command runs on the next instance update. Keep callbacks local to the instance and its owner. Never wait on another scheduler. A synchronous call from a foreign region throws `IllegalStateException`. Check the returned stage for rejection or retirement. Retirement cancels pending commands.

```java
service.submit(display, d -> {
    d.controller().trigger("attack");
    owner.getLogger().info(d.controller().snapshot().toString());
}).whenComplete((ignored, error) -> {
    if (error != null) owner.getLogger().warning(error.toString());
});
```

`snapshot()` returns the current logical time, states, tracks, weights, event counts and diagnostics. Read the next tick to inspect the result of a trigger. Console `admin status` reports instances, followers, charged parts, queued commands, connections and client IDs, plus cumulative rejections, resets, failures and retirements. Concurrent regions may report slightly different sampling times. On Paper the same command reports managed bindings, Native instances, charged parts and controllers.

## Automated evidence and isolated server procedure

[RegionalRuntimeTest](../../plugin/test/RegionalRuntimeTest.java) exercises the actual compiler, artifact reader and public service with simulated schedulers. Actor observers at 4 and 35 blocks sampled at a 4-to-1 ratio and received different near and far part resources. The host received one `attack_hit` at 0.40 seconds with a valid locator. Other cases cover two threads competing for the last reservation, chunk movement, world changes, anchor unload, pack confirmation after reconnect, owner disable and reload. [RegionDispatchTest](../../plugin/test/RegionDispatchTest.java) injects delays, out-of-order messages, revocation and delivery failures. [ImportCommandTest](../../plugin/test/ImportCommandTest.java) covers cancellation before publication and late callbacks after scheduler rejection.

1. Reserve a dedicated server directory, world and ports. Follow the [deployment instructions](configuration.md) to build [Actor](../../examples/actor/pack/gallery.json) for 26.3 with `mixed` and `display-transport: packet`. Install the complete artifacts and matching test jar while stopped, restart fully and record the actual server build, Java version, plugin and ZIP hashes. Use a separate Native-only project and pack for 1.21.11.
2. Run the example from a Folia-enabled test plugin on the host scheduler. Use two matching clients with distinct players and control ports. Verify `packState` on each player's scheduler. Record `Bukkit.isOwnedByCurrentRegion` results from both player and host tasks. Test visibility first and separately verify distinct region ownership. Distance alone cannot establish separate owners. Record separate observations if visibility and separation cannot coexist.
3. Walk across regions, swap near and far viewers, decline the pack, reconnect with the same UUID, reload during playback and retire the host. Initiate `teleportAsync` on the host's legal owner. After completion, re-enter the entity scheduler and check retirement on world change. Avoid blocking waits. Record events, selected resources, removals, quota release and invalidated tasks.
4. Disable the caller first. Wait for player tasks to flush removals before shutdown. Check original host visibility, zero active instances and zero client IDs. Record whether controls were automated or manual. The live results above cover the listed Folia build and scenarios only. Other servers, version-specific NMS behavior, additional teleport sequences, shaders and frame rates need separate checks.

See [Paper's Folia guide](https://docs.papermc.io/paper/dev/folia-support/), [regions and teleports](https://docs.papermc.io/folia/reference/overview/), [1.21.11 EntityScheduler](https://jd.papermc.io/paper/1.21.11/io/papermc/paper/threadedregions/scheduler/EntityScheduler.html) and [26.3 EntityScheduler](https://jd.papermc.io/paper/26.3/io/papermc/paper/threadedregions/scheduler/EntityScheduler.html).
