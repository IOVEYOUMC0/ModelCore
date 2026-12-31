# Native runtime extensions and optional furniture

[简体中文](../zh-CN/runtime-extensions.md) · [Plugin API](plugin-api.md) · [Animation sync](plugin-api.md#multi-model-animation-sync) · [Sample project](../../examples/runtime-extension/README_EN.md) · [Validation and performance](reports/runtime-extensions-2026-12-29.md) · [Module switches](modules.md)

This guide targets API 2 revision 3. Build [demo_rotor and demo_base](../../examples/runtime-extension/pack/gallery.json), then deploy matching server artifacts and the generated pack. Players can use a vanilla Java client. Features A through E work on Paper without CraftEngine. The combined demo needs a packet transport.

## Start in a consuming plugin

Declare `depend: [ModelCore]` in `plugin.yml`. Use [compileOnly](plugin-api.md#dependency-and-lookup) and leave API classes out of the plugin. To support older API 2 runtimes, use `ModelCoreProbe.supports(api, 3, "BONE_POINTS", "CHANNEL_MASKS", "BONE_SPRINGS", "DYNAMIC_ATTACHMENTS", "VIEWER_APPEARANCE")` before loading the adapter. The snippets use `lab.modelcore.api.*`, `java.util.List` and Bukkit types. Here `owner` is your enabled plugin, `at` is in a loaded chunk, and `a` and `b` represent live connections.

```java
var api = owner.getServer().getServicesManager().load(ModelCoreService.class);
if (api == null) throw new IllegalStateException("ModelCore unavailable");
var check = api.runtimeSupport("demo_rotor", ModelDisplay.Renderer.NATIVE,
    ModelCoreService.Feature.DYNAMIC_ATTACHMENTS);
if (!check.supported()) throw new IllegalStateException(check.status() + " " + check.detail());
var rotor = api.placeNative(owner, at, "demo_rotor", DisplayAnimation.looping(0), 1);
try {
    var tip = rotor.point("tip");
    var slot = rotor.attachItem("badge", "tip", stack, ModelAttachment.Placement.IDENTITY);
    var onlyB = rotor.appearance(owner, b, 10, ViewerAppearance.attachment("badge", false));
    double[] out = new double[12];
    tip.matrix(BonePoint.Space.WORLD, out, 0);
    // Keep rotor, slot, onlyB and tip for subsequent logical steps.
} catch (RuntimeException | Error failure) {
    rotor.close();
    throw failure;
}
```

See the complete lifecycle in [RuntimeExtensions.java](../../examples/integration/RuntimeExtensions.java). `onlyB.close()` returns B to the current base appearance, `slot.close()` detaches the item and `rotor.close()` releases the resources it owns. Repeated closes are safe. Each plugin manages the layer handles it holds. Internal cleanup preserves the caller's `onRetire` notification.

Use the Paper main thread for live handles, service lookup, placement, visibility and item copying. Workers can produce data for `api.submit(display, command)`. Handle rejection and retirement without blocking on the scheduler. Immutable `nativeSampler` asset snapshots can cross threads. Each worker needs a separate cursor and output buffer. The experimental Folia build observes [regional ownership](folia-scheduling.md) and excludes synchronized groups, mounts, viewer layers and furniture integration.

## Capabilities and assets

`features()` reports entry points. Check the catalog with `api.runtimeSupport(id, renderer, feature)` and the active representation with `display.runtimeSupport(feature, representation)`. Only `SUPPORTED` makes `supported()` true. `APPROXIMATE` requires the caller to accept quantization or a logical estimate. `REQUIRES_NATIVE` indicates that a live representation is needed. For `MISSING_RESOURCE` inspect the export options and installed assets. Wait for catalog validation on `NOT_READY`, acquire a new handle on `RETIRED`, and check platform or transport requirements for `UNSUPPORTED`. Preflight neither reserves quota nor confirms a player's pack.

| Path | Points | Mixing and springs | Dynamic attachments and personal looks | Sync |
| --- | --- | --- | --- | --- |
| Native PARTS with Paper or CE packets | Exported nodes | Requires matching runtime data | Private audiences | Exact logical phase |
| Native PARTS with Bukkit entities | Same | Same | Private packets unavailable | Exact logical phase |
| Native FRAMES | Logical rig, quantized image | Requires PARTS | Live changes require PARTS | Frame indices on eligible loops |
| Native Ray view | Logical rig, independent client interpolation | Requires PARTS | Live changes require PARTS | Cannot express arbitrary group phase |
| Standalone Ray, Mesh, GUI and items | Look up matching Native assets or use `prepareBones` separately | No live rig | Unavailable | Cannot bind directly |

Explicit unsupported renderer requests fail. `representation(player, kind)` is a connection preference. While procedural controls are active, a display can use PARTS temporarily and recover the preferred view when eligible. Compare `preferredRepresentation` with `representation`. Shader packs and mods are outside the eligibility check.

Existing models need no extra keys. If nodes are missing, export `runtime_bones` and `runtime_locators` on `native_motion` or a motion `native_variant`. Enable `runtime_animation.enabled` for mixing. Deploy matching server assets and the resource pack after rebuilding. Spring parameters enter the server report and cache version. Changing rates, offsets, item attachments, visual layers or spring inputs at runtime requires no additional textures or animation copies. Send a new pack only when client assets or delivery settings change.

## A  Bones and locators

`boneNodes()` lists exported bones, ancestors and locators. Cache `point(name)` by canonical key, stable ID, complete path or unambiguous name. Missing or ambiguous names throw `IllegalArgumentException`. `valid()` checks retirement and sampling state. `visible()` reports logical visibility. Connection permission, readiness, tracking and drawing distance still apply. `geometry()` distinguishes `EMPTY`, `MERGED` and `INDEPENDENT`. Empty pivots are usable without allocating display IDs.

`bonePose("tip")` reads the logical pose. `bonePose(a, "tip")` reads A's visual target. Row-major 3×4 affine matrices preserve the full linear transform. Translation occupies offsets 3, 7 and 11. `LOCAL` and `MODEL` use author pixels. `WORLD` uses blocks. Quaternion order is xyzw. The world transform composes the instance anchor, negative yaw about Y, pitch about X, instance-local transform, unit and origin conversion, bone chain and local point. Use matrices to preserve shear under a nonuniform root. These targets exclude client interpolation.

```java
var cursor = api.nativeSampler("demo_rotor").orElseThrow().bones();
var tip = cursor.point("tip");
double[] root = {1,0,0,10, 0,1,0,64, 0,0,1,20};
double[] out = new double[12];
cursor.sample(0, .25, root);
tip.matrix(BonePoint.Space.WORLD, out, 0);
```

`sample` takes a physical clip index, normalized phase from 0 to 1 and a root mapping display-local blocks to world blocks. Supply an identity root for model-only sampling. The cursor uses the provided inputs without changing active sessions, inferring past spring motion or dispatching events. Existing `prepareBones` and `sampleBones` support batch queries from source files.

## B  Items and child models

`attachItem` copies the supplied `ItemStack`, including ordinary stacks produced by other plugins. A failed replacement leaves the previous slot intact. List slots with `attachments()`, change the local offset, quaternion, uniform scale and inheritance with `placement(...)`, or hide the branch with `visible(false)`. Translation is limited to 64 blocks per axis and scale to 1/64 through 16. Disabling rotation inheritance retains the anchor's coordinate system. `status(player)` returns `VISIBLE`, `HIDDEN`, `MISSING_POINT` or `RETIRED`. A missing point on a replacement hides only its attachments.

```java
var child = api.placeNative(owner, at, "demo_base", DisplayAnimation.looping(0), 1);
var part = rotor.attachModel("detail", "tip", child, ModelAttachment.Ownership.BORROW,
    new ModelAttachment.Placement(0, .25, 0, new BoneOverride.Rotation(0,0,0,1), .5, true, true));
part.close();
child.close();
```

Use an independent, unattached Native packet display from the same service, plugin and world. Children can run their own playback or synchronization. `BORROW` restores the original local transform at the last parent anchor on detach. `TRANSFER` retires the child with its slot. The tree rejects cycles and depths above eight. The part budget covers temporary replacement overlap, items and visual copies. Default limits are 64 per model and 256 total under `native-motion`, plus 256 per plugin and 1024 total under `api`. Check the actual headroom on your server.

## C  Channel mixing and interruption

```java
var mask = List.of(AnimationController.Channels.rotation("hinge", false));
var tilt = new AnimationController.Track("tilt", "lift", AnimationController.Loop.HOLD,
    AnimationController.Blend.OVERRIDE, 10, "", 1, 1, .5, false);
rotor.controller().play(tilt, AnimationController.Replay.RESTART, mask);
```

Play `lower` with the same key four ticks later to interrupt the half-second fade at 40%. `Channels` combines per-node or subtree selections of `POSITION`, `ROTATION` and `SCALE`, then intersects them with the named mask and authored channels. Explicit zero values count as writes. Visibility stays discrete in visual layers. `CONTINUE` and `IGNORE` retain the handle and mask for a matching key and clip. Use `RESTART` to replace the parameters.

Override interpolates from the lower output. Additive uses the bind pose as reference. Translation adds `w × (t - tBind)`, rotation multiplies on the right by `slerp(I, inverse(qBind) × q, w)`, and uniform scale multiplies by `(s / sBind)^w`. Consecutive weighted tracks at one priority normalize per channel, preserving the lower result for any unused weight. Rotations follow the shortest unit-quaternion arc. Interruptions capture affected layer output. Across priorities, the transition blends at the higher boundary so intervening tracks contribute once. Each track retains at most one transition state. Replaced voices stop dispatching markers. `stop(key, fadeSeconds)` fades into the advancing lower layers. Procedural edits, springs and parent transforms follow mixing.

## D  Appearance per connection

```java
var hideB = rotor.appearance(owner, b, 10, ViewerAppearance.attachment("badge", false));
var liftA = rotor.appearance(owner, a, 10, ViewerAppearance.action("lift"));
// Keep the handles between ticks and revoke them independently.
liftA.close();
hideB.close();
```

`ViewerAppearance` can combine a model, action, representation, `Visibility(node, subtree, visible)` rules and slot flags. Use `handle.update(value, priority)` for changes. Higher priority wins per property, with the latest write breaking ties. Revocation recalculates from the current base and remaining layers. Limits are 32 layers per connection per display and 32 distinct pose groups per display. Identical looks share parts and time. Alternate actions follow the base phase without emitting extra gameplay events. The host, collision, AI, real equipment and logical model stay unchanged.

`appearance(player)` returns the effective target. Export separable `runtime_bones` when merged geometry prevents independent hiding. Invalid or ambiguous targets fail before switching. Catalog replacement releases affected layers. Connection-specific layers expire on disconnect, including reconnects under the same UUID. A layer cannot widen the parent or CE audience.

## E  Local rotation springs

```json
{
  "runtime_springs": {
    "tab": {
      "frequency": 3, "damping": 0.75, "weight": 1, "threshold": 0.01,
      "influence": [1, 1, 1], "min": [-20, -20, -20], "max": [20, 20, 20],
      "drive": [0, 0, 4]
    }
  }
}
```

`rotor.springs()` includes configured handles. `rotor.spring("tab", BoneSpring.Settings.defaults())` installs or replaces a spring on a writable bone. Drive local degrees with `drive(new BoneSpring.Axes(0, 0, 10))`. Use `configure`, `enabled`, `state`, `reset` and `close` to tune, toggle, inspect, reset and remove it. Defaults are influence 1 per axis, ±30° limits, 3 Hz, damping ratio 0.75, weight 1 and sleep thresholds 0.01° and 0.01°/second. Frequency allows 0.05 to 15 Hz, damping 0.05 to 4, weight 0 to 1 and threshold 0.000001 to 1. Limits must lie within ±180° and contain zero.

Z × Y × X offsets follow the mixed and edited rotation. Each logical tick uses eight backward Euler substeps of 1/160 second, with at most five ticks of catch-up. Pause freezes motion. Rate changes and reverse playback keep integration forward. Input changes wake the spring. Long gaps, idle periods without viewers or queries, teleports and synchronization jumps reset motion. Additional queries and viewers never integrate again. Attachments and points use the same final pose. Continuing motion still sends transform updates.

## Optional CraftEngine integration

`plugin.yml` retains `softdepend`. Consumers of ModelCore API do not need CE imports. The bridge compiles against the 26.12 Maven API. The reference source reviewed was 26.12.2. See the [test report](reports/runtime-extensions-2026-12-29.md) for the actual server build. ModelCore starts independently when CE is absent. Configure the components in ModelCore's `config.yml` before startup. The defaults are below.

```yaml
display-transport: auto
craftengine:
  shader-workflow: true
  model-provider: true
  furniture-elements: true
  packets: true
  max-pending: 1024
  checks-per-tick: 32
```

`model-provider` and `furniture-elements` control separate registrations. The shader workflow and packet transport remain independent. Restart to apply changes. During `onLoad`, ModelCore registers a CE pre-enable task that installs the provider and factory before furniture configuration is parsed. Duplicate keys, missing APIs and compatibility errors are reported per component. CE lacks a symmetric public unregister method. Disable invalidates delegates. Restart the full server when replacing plugin JARs or changing registrations.

`max-pending` limits new targets from 1 to 16384. `checks-per-tick` ranges from 1 to 1024 and separately limits mounted updates, creations and liveness checks per step. Requests coalesce by target. Each mounted display has its own update slot. Pending intents wait during catalog validation. Hosts still entering the CE registry get up to 40 retries. For missing resources, exhausted quotas or unavailable private transport, use the logged path to fix the cause, reload and reactivate the affected variant.

### F  Whole-furniture blueprint

```yaml
furniture:
  demo:rotor:
    variants:
      ground:
        blueprint: modelcore/demo_rotor
```

The bridge strips `modelcore/` once and leaves other IDs to CE providers. It uses CE's existing base entity and ModelCore attachment handling. Entity IDs, interaction, collision and storage remain with CE. Repeated binding is idempotent. CE has no matching unbind callback, so host events and bounded verification detect variant exit. Large sets of hosts can add several ticks of verification latency.

### G  Independent visual elements

```yaml
furniture:
  demo:assembly:
    variants:
      ground:
        elements:
          - type: modelcore:model
            id: base
            model: demo_base
            animation: pulse
          - type: modelcore:model
            id: rotor
            model: demo_rotor
            animation: spin
            position: 0,0.5,0
            yaw: 0
            pitch: 0
            rotation: 0,0,0,1
            scale: 1.0
            speed: 0.75
            backend: native
```

Use the examples separately, or combine their entries under a single `furniture` key as in the [parsed configuration](../../examples/runtime-extension/craftengine/configuration/furniture.yml). Each element has its own clock. Specify an `id` for a stable key. The fallback derives from element order. `blueprint` is reserved. `model` is a catalog ID. Omitting `animation` selects the first clip. Position is local to CE placement, within ±64 blocks per axis. `yaw` and `pitch` are degrees followed by a normalized xyzw quaternion. `scale` accepts 0.1 through 16. Speed accepts 0, 0.25, 0.5, 0.75, 1, 1.5, 2 and 3. `backend` accepts `auto`, `native` or `parts`. All three require private Native motion.

The sample `gated` variant uses CE `conditions` with permission `modelcore.example.view`. Tracking callbacks record connection intent. The main thread applies conditions and connection identity before the first private spawn. World, parent visibility and resource readiness further restrict visibility. Leaving, hiding, deactivation and variant replacement clean up old displays. The element reports an unavailable private transport and skips placement. Public Bukkit entities cannot represent the element safely.

### Control live displays

```java
var displays = api.hostedModels(hostUuid);
var hosted = displays.get("rotor");
if (hosted != null && hosted.isAlive() && hosted.modelId().equals("demo_rotor"))
    hosted.controller().play(AnimationController.Track.loop("accent", "lift"));
```

Query the CE base host UUID. Whole-host models use `blueprint` and each element uses its configured ID. `HOSTED_MODELS` indicates the lookup API is available. An absent adapter, pending binding or retired host yields an empty map. Requery after variant changes, chunk unloads and resource replacements. Removing a display leaves the CE furniture intact.
