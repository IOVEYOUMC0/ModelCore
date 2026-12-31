# Right-clicking model parts

Use `ModelCoreService.partInteractions()` on the Paper main thread with `modules.api` and `modules.world-displays` enabled. The optional is empty on Folia. Register regions against a real host entity and an existing display. Picking adds no collider entities or periodic ray tests.

```java
PartInteractions parts = api.partInteractions().orElseThrow();
PartInteractions.Binding clicks = parts.bind(owner, host, display, List.of(
    PartRegion.box("lid", "lid_joint", new BoneBox(-5, -1, -5, 5, 1, 5)),
    PartRegion.sphere("contents", "food_anchor", 0, 0, 0, 4)
), 4.0, (player, part) -> player.hasPermission("example.use." + part), hit -> {
    // Check ownership and container state in the gameplay plugin.
    owner.getLogger().info(hit.host() + " " + hit.partId() + " " + hit.distance());
});
// Call clicks.close() when replacing the mapping or tearing down the view.
```

Replace the example node names with exported bone paths or locators. Each display allows one registration with 1–128 regions and a reach in (0, 8] blocks. Registration preserves placement. For moving hosts use [managed bindings](entity-bindings.md) or `attach`. For an independent display choose a nearby real host.

With a role mapping, resolve `ModelRole` via `api.role(modelId)`. Check `role.ready()` and `!role.regions().isEmpty()`, then use `role.regions()` in place of `List.of(...)` above. The mapping supplies each model's nodes and regions. Use `display.runtimeSupport(ModelCoreService.Feature.PART_INTERACTIONS)` on a Native display to preflight skeleton support.

- Named regions use author pixels relative to the pivot. They require `modules.bone-points` and an exported Native skeleton. As a lid opens its region moves away, exposing the contents behind it. Picking uses the viewer's server-side pose and visibility. Client interpolation, discrete FRAMES and Ray visuals may differ from the logical pose.
- The empty node selector `""` explicitly selects a fixed region in display-root blocks before scaling. Standalone Ray, Mesh and static items only support fixed regions. Missing, ambiguous or unsupported named nodes reject registration. A viewer-specific skin without the node skips that region.
- `PartHit` carries `player()`, the host UUID in `host()`, `display()`, `partId()`, `hand()`, `worldHit()`, `localHit()` and `distance()` from the eye. Positions and local vectors are defensive copies. Keep access predicates free of side effects. Perform actions in the hit callback.
- Entity clicks and forwarded input use the host index. Block and air clicks query the server's spatial index for real hosts within ten blocks of the eye on each axis. The server reconstructs the eye ray, checks display delivery, viewer access, reach and block obstruction, and dispatches the nearest eligible hit. Each connection gets at most one delivery per game tick across both hands. The original event remains untouched. No hit is possible without a client input event.
- For CraftEngine, use the furniture metadata entity as host and retrieve the display with `api.hostedModels(host.getUniqueId())`. The adapter prioritizes synchronous, uncancelled `FurnitureInteractEvent` input for CE furniture. Keep the furniture's CE collider and interaction configuration. Other adapters can forward an authorized right click with `parts.rightClick(player, host, hand)` using the same validation and duplicate suppression.
- Host removal, entity chunk unload, display retirement, plugin disable and disabling a required module invalidate old registrations. Check `clicks.active()`. Requery and bind after display replacement or CE variant changes. Closing a stale handle leaves later registrations intact.

[PartInteractionsTest](../../plugin/test/PartInteractionsTest.java) uses a compiled sample rig and two simulated connections to check a moving lid, access, occlusion, reach, hand deduplication, fixed regions and cleanup. The CE check links the listener to the real event class. It does not simulate a full furniture placement.
