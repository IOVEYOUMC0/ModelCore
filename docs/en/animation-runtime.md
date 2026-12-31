# Runtime animation for plugins

[简体中文](../zh-CN/animation-runtime.md) · [Model configuration](animation-config.md) · [Managed bindings](entity-bindings.md) · [Scheduling](folia-scheduling.md) · [Test report](reports/actor-2026-12-29.md) · [Runtime extensions](runtime-extensions.md)

## Run the attack example

Use JDK 25 at the repository root, a fresh output directory and an isolated server. [Signal](../../examples/actor/pack/gallery.json) uses public fixtures included here.

```powershell
.\gradlew.bat --no-daemon check :modelcore-api:actorProbeJar :modelcore-plugin:foliaTestJar
.\gradlew.bat --no-daemon '-PpaperBaseline=1.21.11' :modelcore-plugin:check :modelcore-api:check :modelcore-api:actorProbeJar :modelcore-plugin:foliaTestJar --rerun-tasks
python -B tools/check_runtime_jars.py
python -B -X utf8 tools/verify_runtime_packs.py --output build/actor-demo
```

The last command uses the [Python development dependencies](building.md). It copies public fixtures into a temporary directory, compares cold and warm builds, checks the receipts, runs Composer and compares Java with Python. For just the 26.3 bundle use the [short CLI workflow](animation-config.md).

| Server | Plugin and example directories | Full deployment directory | Converter settings |
| --- | --- | --- | --- |
| 26.3, Java 25 | `plugin/build/libs` and `api/build/examples` | `build/actor-demo/actor` | `target: '26.3'`, `profile: mixed` |
| 1.21.11, Java 21 | `plugin/build/paper-1.21.11/libs` and `api/build/paper-1.21.11/examples` | `build/actor-demo/legacy` | `target: '1.21.11'`, `profile: native-only` |

1. Stop the test server. Copy the matching `ModelCore.jar` and `ActorProbe.jar` to `plugins/`. Keep the API jar on the compile classpath only. Copy all five deployment files to `plugins/ModelCore/generated/`. Use `converter.enabled: true`, `converter.output-directory: generated` and the matching target and profile. Choose `packet` or `bukkit` for `display-transport`. See [pack delivery](configuration.md) for clients.
2. Start a fresh server process. Pick a loaded ordinary living mob and run `/actorprobe <UUID>` with `actorprobe.use`. The example plugin uses the Paper main thread. The [automated probe](../../tools/runtime_probe.py) locks the [shared QA server](qa.md), resets only its test world, summons a cow and reads the UUID. It stops the server and restores the original plugin and deployment files.
3. Expect `ACTOR_START`, one `ACTOR_HIT count=1 seconds=0.4`, then `ACTOR_PASS hits=1 faults=0 host=true`. The example follows the mob and logs the locator without dealing damage. It detaches after 16 game ticks. Use `/actorprobe stop` to cancel earlier. For a missing model, check the five deployment files. For a missing service, check the server line and load order. Inspect the first exception after `ACTOR_FAIL`.

## Integrate the public service

[ActorProbe.java](../../examples/integration/ActorProbe.java) compiles against the packaged API. Use a `compileOnly` dependency on `ModelCore-API.jar` and declare `depend: [ModelCore]`. On older runtimes, use [ModelCoreProbe](../../examples/integration/ModelCoreProbe.java) to check API 2 revision 2 and feature names before loading an adapter with new types. Keep the old path when unavailable. The compiled model also needs the `runtime_animation` capability. Select `Renderer.NATIVE` for the Native variant of a mixed model.

```java
var api = getServer().getServicesManager().load(ModelCoreService.class);
if (!example.ModelCoreProbe.supports(api, 2, "RUNTIME_ANIMATION", "ENTITY_BINDING")) return;
var binding = api.bindEntity(this, mob, "actor", BindingOptions.follow("guide"));
var c = binding.display().controller();
c.variables(Map.of("offset", 5d, "stride", 1d));
var subscription = c.marker("attack_hit", e -> {
    var tip = e.locator();
    if (tip != null) getLogger().info(e.world() + " " + tip.x() + " " + tip.y() + " " + tip.z());
});
c.trigger("attack");
```

Keep both handles. On teardown call `subscription.close()` then `binding.close()`. Choose one authoritative input for each attack. The caller can send `hurt` on confirmed damage if declared. Subscribe to `subscribe("sound", "", ...)` and `subscribe("particle", "", ...)` for effect data. Restrict playback to authorized recipients with a matching resource pack. No source event executes a command.

### Drive tracks without a state machine

Remove only `runtime_animation.layers` from the example, keep the variables, masks, markers and selection, then rebuild. The `base` track uses the initial action. This example overlays an attack on a `NativeDisplay d`. Use `hit.stop(.1)` to fade it out. See `ActorProbe.manualTrack` for the compilable version.

```java
var c = d.controller();
var hit = c.play(new AnimationController.Track("upper_action", "attack",
    AnimationController.Loop.ONCE, AnimationController.Blend.OVERRIDE,
    40, "arms", 1, 1, .05, true), AnimationController.Replay.RESTART);
```

Keys identify parallel tracks. Clip names resolve across the entire paged library. Each physical slot still uses four bits. Tracks from separate pages share one local skeleton. Machine layer names are reserved. For the same key and clip, `RESTART` creates a new generation. `CONTINUE` resumes the existing handle and `IGNORE` returns it unchanged. Stale handles cannot stop a replacement. Manual bone edits run after mixing. Clearing an edit restores the current pose.

## Runtime contract

- Each distinct game tick advances one twentieth of a second. Server lag does not cause wall-clock catch-up. Controller speed scales action time. Lifetime follows game ticks. Pausing keeps attachment updates, resource management and variable changes active. Use `snapshot()` for time, states, weights, generations, counters and the last diagnostic. `reset()` restarts layers and tracks. Use `resetVariables()` separately to restore defaults.
- `pause`, `resume`, `progress` and `finished` use the controller clock. The latter two refer to the first active, non-fading track in ascending priority order. `animation()` describes the original carrier. Legacy playback setters and legacy `Locomotion` reject conflicting control. Existing models keep their single-track path. Pure Ray, Mesh and models without the feature reject `controller()`.
- Scan `(previous, current]`, including zero on first play and ordering the previous end before the new start. Seek skips past events. Ordinary tracks take positive speed. Use a [synchronized base](plugin-api.md#multi-model-animation-sync) for reverse playback and directional marker crossings. `ONCE` leaves the mixer after its last events. A finished transition can wait for a hold or guard. `HOLD` keeps its final pose. Fading-out, interrupted and zero-weight tracks lose future events. Masks affect visual channels. A fully masked clip still follows its `events` flag.
- Sample the mixed pose, manual edits and parent chain at the marker. Host position interpolates between snapshots and yaw uses the shortest arc. Teleports use the destination. This is a logical server pose, subject to host sampling error and client interpolation. Normalize the scaled third column of the world matrix for a unit direction.
- Callbacks run on the instance owner. Structural changes from callbacks wait until the next step. Cancellation and destruction take effect immediately. Use the Paper main thread or submit work via `api.submit(display, task)`. Never block a region thread. See [Folia restrictions](folia-scheduling.md). Subscriptions expire with the display. A separate consumer plugin should unsubscribe before its own shutdown.
- Each instance allows 16 tracks including fades, 64 subscriptions, 64 deferred mutations and 32 pending triggers. A step permits 32 time segments, 128 event crossings and 131072 estimated expression units. A scan spans at most 256 loop boundaries. Each segment prepares its complete batch first. A locator or budget failure pauses playback with a diagnostic. Prior settled segments stay settled. Ordinary pose errors retain the last valid pose. Listener failures increment the fault counter. Event guarantees apply to a valid generation within the current process.
- A plain numeric, unmasked loop can defer pose work while unobserved. Each instance caches at most 512 independent, time-free expressions and invalidates them by input. Audience size, distance and resends never own the logical clock.
- Mixing, live channels and manual edits use PARTS. Compatible RAY or FRAMES preferences resume at the current phase. Geometry and send rate are separate choices. Bukkit displays share entities and geometry. Menus and items use baked preview defaults. There is no automatic shader detection or proof that a client actually drew a model.
- On Paper, `/modelcore admin status animation` shows up to eight controllers with states, weights, override counts, events, representation, fallback reasons and faults. Players see their own effective representation. The console shows base PARTS. Identical deployments retain active instances. A changed skeleton, clip or server definition retires affected instances. Rebind and resubscribe after retirement. An unchanged pack hash and delivery configuration avoid resending the ZIP.
