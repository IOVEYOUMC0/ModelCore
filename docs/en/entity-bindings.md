# Bind a mob and replace its appearance per viewer

[简体中文](../zh-CN/entity-bindings.md) · [Plugin API](plugin-api.md) · [World displays](world-displays.md) · [Example caller](../../examples/integration/ManagedActor.java)

Use the Paper main thread. `bindEntity` supports ordinary non-player living entities. Humans, armor stands and multipart living entities are rejected. Publish a Native motion rig and choose packet or Bukkit transport. The experimental Folia artifact disables managed bindings. For lightweight tracking of any valid entity, use [attach](world-displays.md), which keeps the legacy pack policy and ends on a world change.

## Choose the interaction behavior

| Choice | What the viewer sees | When to use it |
| --- | --- | --- |
| `BindingOptions.follow("guide")` | A model follows the mob. Host visibility stays unchanged. | Prefer this for normal attacks and right clicks. |
| `Mode.REPLACE` | The host is hidden for that connection after visibility checks, pack confirmation and successful display setup. | The caller can independently verify who would be allowed to see this mob. |

With `REPLACE` the client may lose its crosshair, attack and interaction target. These interactions have no live-client verification. ModelCore leaves combat, AI, equipment, collision, health, gravity and global invisibility alone. It does not mount the model on the host.

## Connect a plugin

Deploy the complete [actor project](../../examples/actor/pack/gallery.json) and depend on ModelCore. Compile [ModelCoreProbe](../../examples/integration/ModelCoreProbe.java) and [ManagedActor](../../examples/integration/ManagedActor.java) into your plugin. Probe the service before loading an adapter that references new types.

```java
var api = getServer().getServicesManager().load(lab.modelcore.api.ModelCoreService.class);
if (!example.ModelCoreProbe.supports(api, 2, "ENTITY_BINDING", "RUNTIME_ANIMATION")) return;
var binding = example.ManagedActor.follow(api, this, mob);
example.ManagedActor.animate(binding);
```

Here `this` is the enabled calling plugin and `mob` is a live entity. When supporting older runtimes, put the last two lines in a separate adapter. Invoke `animate` once per attack from one authoritative game event. It sets `offset` and `stride`, then triggers `attack`. Persistence defaults to off. Call `binding.close()` to unbind.

For `ManagedActor.replace(api, this, mob, policy)`, also probe `ENTITY_REPLACEMENT` and `PERSISTENT_BINDING`. This example uses packet transport, migration, a saved declaration and a separate 20-tick death visual. Invoke it when creating the mob. Query an active binding with `api.binding(this, mob)`. Duplicate binds fail.

A `BindingOptions.ViewerPolicy` answers whether a player **would originally be eligible to see the host**. Supply a pure local decision that includes other permission and vanish rules. It may run several times per tick. Initial admission also checks tracking and `canSee`. Hiding the host may invalidate both signals. While ModelCore holds a hide, the caller's independent policy is essential. Use `FOLLOW` if you cannot resolve third-party visibility, zones, teams or permissions independently. Replacement requires a policy. An exception in that policy revokes the affected viewer's model.

## Options and controls

| Argument | Behavior |
| --- | --- |
| `key` | Caller's binding key. Use 1–128 ASCII letters, digits or `_.:/-`. Only one binding can own each host. |
| `mode` | `FOLLOW` or `REPLACE`. |
| `attachment` | Same feet-relative offset, yaw, pitch and 0–59 tick interpolation as `EntityAttachment`. |
| `scale` | Same 0.1–16 range as `placeNative`. Defaults to 1. |
| `migrate` | Packet only. Preserves the controller, logical time and event progress for the same live host. Unloaded destinations end the binding. |
| `persistent` | Off by default. Stores a declaration in the host's `modelcore:binding` PDC entry. |
| `policy` | Required for replacement and optional for following. Supply it again when reclaiming a binding that used one. |
| `deathTicks` | Zero cleans up immediately. A value of 1–100 bounds the lifetime of the independent death visual. |

- `pause()` and `resume()` control animation while position tracking continues. `binding.display().controller()` requires a model with `runtime_animation`. The dynamic controller cannot share an attachment with legacy `Locomotion`.
- `binding.replace("another")` reserves the full cost of the new group before swapping it in. A missing model or exhausted quota keeps the old group alive. Success starts a fresh controller. Obtain the new `display()` and register new subscriptions. The previous display has retired.
- The binding owns the position. Direct `move` calls fail. Managed displays use `PARTS`. Packet transport still supports per-viewer geometry LOD. Bukkit shares one geometry with everyone. `visible(player, false)` adds a restriction and `true` only lifts that restriction.
- Host input uses the original feet position, blocks per second and degrees. Teleport, world change or movement of at least four blocks in one sample resets velocity. Maximum health uses the effective limit. Ordinary mobs lack a player sprint flag, so sprint evaluates to zero. Legacy attachments without health use 20/20.
- A `death` trigger allows a separate visual for connections that already saw the old group. Old actions, subscriptions and attack callbacks end with the old group. The visual no longer accesses the host. Missing quota, chunks or triggers cause immediate cleanup.

## Submit changes from a worker

On the Paper main thread, capture `var display = binding.display();`. A worker can pass computed values to `api.submit`. Its task runs on the display owner.

```java
var result = api.submit(display, current ->
    current.controller().variables(java.util.Map.of("offset", 12d)));
result.whenComplete((ignored, error) -> {
    if (error != null) logger.warning(error.toString());
});
```

Capture `logger` ahead of time. Completion callbacks can run on the submitting thread, so avoid accessing entities there. Use `result.toCompletableFuture().cancel(false)` before execution. Cancellation cannot undo a running task. A pending task can complete exceptionally after model replacement, retirement, disable or a scheduling failure. Avoid waiting on game threads or retrying attacks automatically. After replacement, obtain the current display before submitting work again.

## Pack confirmation and recovery

Both managed modes require `LOADED` for the current connection and version. `UNMANAGED`, pending, declined or failed packs cannot replace the host. External pack managers should call `api.confirmPack(player, version)` only after the corresponding connection loads that exact version. Confirm again after reconnection. Packet transport checks successful dispatch. Bukkit requires all parts to be visible and tracked. Neither check proves that the client rendered the expected pixels.

ModelCore releases only the hides it acquired. Lost eligibility, send failure, leaving range, manual hiding and retirement restore the host. Failed restoration is logged and retried. Identical deployments preserve the controller. Incompatible rigs, tracks or resources retire it. A `display().onRetire(...)` callback distinguishes death, unloading, permanent removal, world changes without migration, resource replacement and shutdown.

PDC records the format version, host UUID, plugin name, binding key, physical model ID, options and variables declared `persistent`. Variables are checked every 20 ticks and saved again on an orderly unload, disable or resource change while the host is valid. A crash can lose recent changes. After the catalog is published and the mob has loaded, call `ManagedActor.reclaim(api, this, mob, policy)` to start from the safe initial state. Missing models, malformed data or ineligible variables leave the declaration in place and report an error. Tasks, event progress, callbacks, connections, network IDs and earlier attacks are never serialized. Use `binding.close()` or `api.clearBinding(this, mob)` to unbind. The latter can remove a dormant declaration owned by your plugin. `api.clear(this)` removes your active displays.

## Verification

Run `./gradlew :modelcore-api:actorProbeJar` from the repository root. The default build produces `api/build/examples/ActorProbe.jar`. Install it alongside the matching ModelCore plugin in an isolated test server, deploy the actor artifacts and restart. With `actorprobe.use` permission, run `/actorprobe <loaded mob UUID>`. This [sample plugin](../../examples/integration/ActorProbe.java) uses `FOLLOW` and logs events without applying damage. Expect `ACTOR_START`, one `ACTOR_HIT count=1` and `ACTOR_PASS hits=1 faults=0 host=true` in that order. The attack marker is set at 0.40 seconds. Its log includes locator coordinates and the third column of the world matrix, which can include scale. The probe checks and unbinds after 16 ticks. Use `/actorprobe stop` to end it early. On `ACTOR_FAIL`, read the accompanying model, host or event count error. A passing probe verifies server events and cleanup only.

Run `./gradlew :modelcore-plugin:test --tests "*BoundEntitiesTest"`. This test uses the real compiler, catalog validation and display ticker with simulated entities, trackers, connections and transport. In an isolated world with matching clients, compare acceptance and refusal of the pack, pre-existing invisibility, leaving range, reconnecting and unloading. Verify attacking, right clicks and shader rendering separately.
