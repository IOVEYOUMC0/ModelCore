# World displays

[简体中文](../zh-CN/world-displays.md) · [Documentation home](README.md) · [Plugin API](plugin-api.md) · [Runtime guide](runtime.md) · [Runtime extensions](runtime-extensions.md) · [Module switches](modules.md)

Load the 26.3 `mixed` pack on a test server. As a player with `modelcore.world`, run the first command to place a coffer and the second to make the fox follow you. Walk and stop to check the clip changes before clearing your previews.

```text
/modelcore world place tide_coffer.native reveal 1 1
/modelcore world follow post_fox.native idle walk 1
/modelcore world clear
```

The follower switches between `idle` and `walk`. To loop just one clip, try `/modelcore world follow post_fox.native idle - 1`. The [command](commands.md) `world clear all` also requires `modelcore.world.clearall` and only affects command previews. Remove your plugin's API displays through their handles or with `modelcore.clear(owner)`.

[Single display](#single-display) · [Binding](#bind-pets-and-cosmetics) · [Dual output](#build-both-resources-for-one-model) · [Per-viewer playback](#per-viewer-playback) · [Sampling](#sample-a-compiled-rig)

## Create and retire a display

[Look up the service](plugin-api.md) as `modelcore` and import `lab.modelcore.api.*`. Run the Java snippets in event handlers on Paper's main thread. `owner` is your enabled plugin, `host` is a live Bukkit entity and `viewer` and `otherViewer` are online players. `at` and `destination` are `Location` values in loaded chunks of the same world. Check your own player permissions and resource pack requirements first.

Use `worldModel(id, renderer)` to resolve the physical entry. `CATALOG` keeps the configured backend. `NATIVE`, `RAY` and `MESH` require the selected resource. You can also use `modelForBackend(id, "native")`. Explicit lookups can be empty for a manual catalog without a compiler report. Prefer a compiled Native resource if you do not know the viewer’s shader settings. See [compatibility](compatibility.md).

### Single display

Use the default Ray entry to exercise creation, changes and cleanup in one call. To keep the model visible, store its handle in a plugin field and make the changes and removal in later events.

```java
if (modelcore.model("post_fox").isEmpty()) return;
WorldDisplay display = modelcore.place(owner, at, "post_fox",
    new DisplayAnimation(0, DisplayAnimation.Speed.DOUBLE,
        DisplayAnimation.Playback.LOOP, 0), 1.5f);
try {
    display.play(DisplayAnimation.holding(0));
    display.scale(2f);
    display.visible(viewer, false);
    display.visible(viewer, true);
} finally {
    display.remove();
}
```

`place` uses the position and orientation from `Location`. `play` restarts the clock at the world's current game tick. Use `move`, `transform`, `brightness`, `switchModel`, `pause` and `resume` to update the display. For a fixed position or an external virtual host you can also use `modelcore.display(owner, at, id, renderer, animation, scale)`. It returns a `ModelDisplay` backed by one item or a group according to the compiled metadata. Scale must be between 0.1 and 16.

`remove()` is idempotent and `close()` calls it. `clear(owner)` returns the number of displays removed. World unload, external removal of a Bukkit entity, owner cleanup and plugin disable can invalidate handles. Reload migrates single displays by model ID and unique animation name. It logs failed mappings and removes those displays. Check `isAlive()` before updates and retrieve `playback()` again after reload. Only `NativeDisplay` has `onRetire(...)`.

`api.max-displays-per-plugin` defaults to 256 and `api.max-displays-total` to 1024. Each physical or virtual part counts once, regardless of audience size. Caller-owned items are exempt. Invalid models, clips or scales raise `IllegalArgumentException`. A wrong thread, a retired handle or exhausted quota can raise `IllegalStateException`. Fix the cause and check that any earlier display has been removed before retrying.

## Display transport and viewers

Set `display-transport` at the top level of the plugin's `config.yml` and restart the server.
World previews and the two managed display methods share the same transport.

| Value | Behavior |
| --- | --- |
| `auto` (default) | Try an enabled CraftEngine first, then Paper's packet connection. Spawn Bukkit entities if neither packet transport initializes. |
| `packet` | Try the same packet transports. Initialization fails if neither is available. This mode never falls back to Bukkit entities. |
| `bukkit` | Spawn non-persistent Bukkit `ItemDisplay` entities tracked by the server. |

Call `WorldDisplay.virtual()` or `NativeDisplay.virtual()` on the primary thread. When it returns `true`, the UUIDs from
`entityId()` or `entityIds()` identify client displays. Bukkit world entity lookups cannot resolve these UUIDs.
Use the handle for movement, visibility, removal and `isAlive()` checks. Choose `bukkit` when an integration
needs entity events or persistent data containers.

Packet mode requires loaded destination chunks for placement and movement. ModelCore checks online viewers in
the same world by chunk, confirms that the chunk was sent, then applies pack readiness and the visibility set with `visible(viewer, ...)`.
Managed packs require `LOADED`. Unmanaged packs allow `UNMANAGED`. Calling `visible(viewer, true)` clears only the
handle's exclusion. New viewers receive a complete snapshot. Leaving the audience removes the display from that
client, and returning sends a fresh snapshot. Other viewers retain their displays.

CraftEngine's packet transport works independently of its resource-pack workflow. If CraftEngine disables or has
yet to register a viewer, ModelCore sends through Paper instead. Neither ProtocolLib nor PacketEvents is required.
The startup log identifies the selected transport.

## Bind pets and cosmetics

`attach` follows the host automatically. This example uses `CATALOG` to attach the Ray entry `post_fox`. Set `renderer` to `NATIVE` to use the [paired animated variant](#build-both-resources-for-one-model) with the same ID.

```java
String id = "post_fox";
var renderer = ModelDisplay.Renderer.CATALOG;
var entry = modelcore.worldModel(id, renderer);
if (entry.isEmpty()) return;
int idle = entry.get().animationIndex("idle");
if (idle < 0) return;
ModelDisplay display = modelcore.attach(owner, host, id, renderer,
    DisplayAnimation.looping(idle), 1f, EntityAttachment.FEET);
```

This binding follows the host's feet and yaw. Store `display` and leave movement to ModelCore. The next snippet shows controls and cleanup for later events. `playAnimation` matches full names ignoring case. Paged libraries also try the short name after the last dot and switch physical pages automatically. Unknown or ambiguous names leave playback unchanged. `play(DisplayAnimation)` accepts only a slot on the current page.

```java
if (display.isAlive()) {
    display.playAnimation("sniff");
    display.visible(viewer, false);
}
display.close();
```

- `new EntityAttachment(side, up, forward, followPitch, interpolationTicks)` takes offsets in blocks.
  At zero yaw, positive side is +X and forward is +Z. Only yaw rotates the offset. Pitch tracking is optional.
  Interpolation accepts 0 through 59 ticks. The shared ticker skips unchanged positions and angles.
- The host remains unmodified. Mirror your own visibility rules with `display.visible(viewer, false)`.
  The display retires on source loss, world change or an unloaded target chunk. Rebind after changing worlds.
  Call `close()` to remove it explicitly.
- World displays work without the optional UI classes. Check `ModelImage.supported()` before sending
  Adventure sprites. Native-only packs have no Dialog preview. CE definitions and tags remain plain text.

### Switch between idle and walk as the host moves

Remove the previous display before trying this separate `Locomotion` binding. Both `idle` and `walk` must match uniquely on the same physical entry, ignoring case. The fox also has a one-shot `sniff` clip. A Native model with `runtime_animation` enabled uses its [runtime controller](animation-runtime.md) and cannot also use this overload.

```java
var motion = new Locomotion("idle", "walk");
var pet = modelcore.attach(owner, host, "post_fox", ModelDisplay.Renderer.NATIVE,
    motion, 1f, EntityAttachment.FEET);

// On interaction, play sniff once. Movement controls resume when it finishes.
int sniff = modelcore.model(pet.modelId()).orElseThrow().animationIndex("sniff");
if (sniff >= 0) pet.play(DisplayAnimation.once(sniff));
```

- The defaults are `new Locomotion("idle", "walk", .03, .01, 3, 4)`. Thresholds use the host's horizontal
  displacement in blocks per server tick. Turns, attachment offsets and vertical movement alone do not
  trigger walking. The model starts idle, walks at 0.03 blocks or more, and returns to idle after three
  consecutive ticks at or below 0.01 blocks. A step of at least four blocks counts as a teleport and resets
  movement to idle immediately. Both clips loop at normal speed.
- `pet.animation()` returns the current playback choice. `pet.finished()` reports completion of a one-shot
  or hold, or a pause at phase 1. Pausing suspends switching. A timed `ONCE` action, including one whose
  compiled default is `once`, returns control on completion. Manual `HOLD` clips and other loops persist until
  you call `pet.playAnimation("idle")` or `pet.playAnimation("walk")` to return control.
- Reload resolves both names again. A change of physical ID, including a page switch, or an ambiguous or missing name on reload
  ends automatic switching. A surviving display keeps following its host. Remove and rebind to start over.

## Dynamic Native

Use `modelsWith("vanilla_world")` to find native item models and `modelsWith("translucent_texture")`
to identify Native sprites containing partial alpha. These describe the packed assets. The server
cannot detect a player's shader-pack settings from them. The `/modelcore catalog info <id>` command shows
playback costs and relevant settings. Catalogs with reports restrict preview navigation to `gui`
models. `openPreview` returns false for world-only models. Manual catalogs retain legacy behavior.

Models with the `native_motion` capability expose their group count and distance update budget through
`modelcore.nativeMotion(id)`. `placeNative(owner, location, id, animation, scale)` creates a
`NativeDisplay` with one or more ItemDisplay parts. Co-moving rigid cubes can share one part.
Bone overrides can update otherwise stationary parts. Pose updates sleep when no eligible viewer is in
range. The handle supports animation changes, pause, resume,
scaling, per-player visibility and group removal.

`NativeMotionInfo.updatesPerSecond(blocks)` estimates updates for the original animation. Traffic also depends on overrides, viewers, movement, changed fields and protocol framing. `interval(blocks)` returns 0 when updates are suspended. Native parts also count toward `native-motion.max-entities-per-model` (64 by default) and `native-motion.max-entities-total` (256).

With `geometry_lod`, packet transport can select different geometry resources for each connection. `display.geometry(viewer)` reports the active level, face count and reason. In packet mode, level −1 indicates an untracked viewer or another representation. Bukkit entities share level 0. Geometry selection runs independently of the pose update rate.

### Build both resources for one model

The default 26.3 `mixed` project reads four `.bbmodel` files and their matching `.ui.json` files from [blueprints/wayfarers/](../../blueprints/wayfarers/). Keep [pack/gallery.json](../../pack/gallery.json) at `[]`. Each sidecar uses `"native_variant": "motion"` to build both a primary Ray entry and a grouped Native variant. The Ray entry supports icons, GUI previews and a world item. The `.native` variant is for world displays only. It cannot supply GUI previews, template tooltips or single-item playback.

| Blueprint settings | Clips in export order | Writable bones | Read-only locators |
| --- | --- | --- | --- |
| [post_fox](../../blueprints/wayfarers/post_fox.ui.json) | `idle`, `walk`, `sniff` | `head`, `tail` | `muzzle_tip`, `mail_hook` |
| [brass_skiff](../../blueprints/wayfarers/brass_skiff.ui.json) | `idle`, `cruise`, `bank` | `rudder`, `prop_l`, `prop_r` | `cargo_hook`, `bow_light`, `mast_tip` |
| [tide_coffer](../../blueprints/wayfarers/tide_coffer.ui.json) | `idle`, `open`, `close`, `reveal` | `lid`, `relic` | `loot_anchor`, `lid_handle` |
| [trail_rover](../../blueprints/wayfarers/trail_rover.ui.json) | `idle`, `drive`, `wheel_left`, `wheel_right`, `door_left`, `door_right` | `door_l`, `door_r`, `steering_wheel`, all four wheels and others | `seat_driver`, `seat_passenger`, `seat_rear_left`, `seat_rear_right` |

After editing a blueprint, [build](building.md) for `mixed` and `26.3`, then [publish the full catalog and have players load the resource pack](configuration.md). Copying `models.tsv` alone loses the grouped tracks. Check for `native_motion` with `/modelcore catalog info post_fox.native`, then try `/modelcore world place post_fox.native idle`. For a separate static model, pair `"animation":"static"` with `"native_variant":"static"`.

```java
if (modelcore.nativeMotion("post_fox").isEmpty()) return;
NativeDisplay display = modelcore.placeNative(owner, at, "post_fox",
    DisplayAnimation.looping(0), 1f);
display.onRetire(reason -> owner.getLogger().info("post_fox " + reason));
display.interpolate(true);
if (!display.move(destination, 3)) {
    display.remove();
    return;
}
display.transform(new org.joml.Vector3f(0, .25f, 0),
    new org.joml.Quaternionf().rotateY(.5f), 1.2f, 3);
display.visible(viewer, true);
```

`placeNative`, `nativeMotion` and `nativeSampler` accept the logical ID or the grouped resource ID. For static Native use `place` with the physical ID. On a dual build `place` and `playback` with the primary ID use Ray. Move all parts together within one world and loaded chunks. Position and parent transforms accept 0–59 interpolation ticks. A partially failed teleport retires the whole group. Transforms apply uniform scale, quaternion rotation and translation in model-local space. The logical clock continues while the client interpolates each part.

Reloading unchanged resources preserves the handle, part UUIDs, pause state, viewer settings and clock. Changes to catalog metadata, tracks, clips, bound parts or textures can cause `RESOURCE_CHANGED`. A world or chunk unload or the external removal of a Bukkit part can cause `PART_LOST`. Other reasons are `REMOVED`, `OWNER_DISABLED`, `SHUTDOWN` and `FAILURE`. `onRetire` replaces the previous listener and runs once on the main thread after cleanup. Command previews follow their own session lifecycle.

### Per-viewer playback

For packet transport, add `"native_frames": 10` or `20` at the top level of [post_fox.ui.json](../../blueprints/wayfarers/post_fox.ui.json), rebuild and republish to enable single-display frames for eligible clips. `PARTS` remains the default and interpolates individual parts. Use the `NativeDisplay display` from the previous example and import `lab.modelcore.api.NativeDisplay.Representation`.

```java
if (display.supports(Representation.FRAMES))
    display.representation(viewer, Representation.FRAMES);
if (display.supports(Representation.RAY))
    display.representation(otherViewer, Representation.RAY);
var effective = display.representation(viewer);
var ids = display.entityIds(viewer);
display.representation(viewer, Representation.PARTS);
```

Players using the same representation share virtual entities, a parent transform and a clock. Each additional representation reserves one virtual part until its last subscriber disconnects or switches away. A failed reservation throws and preserves the previous choice. Preferences last for the connection. `visible`, pack readiness and chunk tracking still apply.

`FRAMES` bakes the midpoint of each interval for normal-speed, closed loops with whole frame counts. It reduces movement and pose packets. Clients still draw all geometry layers, with no skeletal interpolation between frames. Pausing, changing speed or playing an incompatible action temporarily restores `PARTS`. Compatible playback switches back. Prefer `PARTS` for close-ups. `RAY` needs dual output and the 26.3 core shaders. The vanilla glowing outline cannot use the custom Ray animation clock.

While bone overrides are active, every viewer uses `PARTS`. `preferredRepresentation(viewer)` keeps the viewer's choice and `representation(viewer)` reports the effective view. Clearing the final override restores eligible views at the current playback time.

`entityIds()` always returns the base rig's UUIDs. `entityIds(viewer)` returns the effective representation's UUIDs, even when the viewer cannot see them. The last line clears that connection's override.

### Sample a compiled rig

```java
var snapshot = modelcore.nativeSampler("post_fox");
if (snapshot.isEmpty()) return;
var sampler = snapshot.get();
String context = sampler.itemDisplayContext();
var pose = new float[10];
for (int i = 0; i < sampler.parts().size(); ++i) {
    var part = sampler.parts().get(i);
    sampler.sample(0, i, .25, pose);
    // Use part.itemModel() and pose. Copy the array to retain this pose.
}
```

`sample(clip, part, phase, destination)` uses zero-based clip and part indexes. `changes(clip, part)` indicates whether the part moves in the clip. `itemDisplayContext()` gives the required lowercase vanilla `item_display` context. This immutable snapshot works offline without entities or a packet library. Use one array per thread and a phase from 0 through 1. The first three values give local translation in blocks, followed by the xyzw quaternion and positive xyz scale. Reacquire after reload and compare `sampler.version()` for changes to tracks and parts. Check `resourceVersion()` and `packState` separately for client readiness. If you send your own packets, manage tracking, permissions and cleanup.

### Update budget and limitations

On matching 26.3 clients and servers using Paper packets, set `native-motion.shared-movement`
to `true` and restart to try shared movement. It defaults to off. One extra passenger packet at
tracking start attaches each remaining Native part to the first ItemDisplay. Interpolated translation
can then update just that display. Part counts, pose interpolation and per-viewer distance bands stay
the same. Turns, large jumps and snaps still update all parts. Position and rotation share the client
interpolation clock, so a turn lasting two ticks or more keeps independent updates until a zero- or
one-tick move or a full tracking reset. CraftEngine packets, Bukkit displays, single parts and other
server versions keep their existing behavior. Only the server version is checked. Leave the option
off with protocol translation.

The default `native-motion.hysteresis` is 2 blocks. The near and far bands switch at 26 and 22 blocks. Updates sleep beyond 50 blocks and resume within 48. Packet mode assigns bands per connection and still sends movement to sleeping viewers. Bukkit mode follows the nearest eligible viewer and checks every 10 ticks while asleep. Short clips and abrupt reversals may need extra samples. A server cannot fully sample a cycle shorter than two ticks.

Additional throttling defaults to off. Setting `adaptive-error-mrad` above 0 and at most 50 lets the scheduler extend intervals up to `max-interval` using an upper bound on motion speed, scale, geometry radius and distance. This estimates angular error from throttling. Latency and low TPS can still change the visible pixel error.

`native_group_error` defaults to 0 for strict matrix comparisons. A positive value up to 0.05 author pixels bounds the largest Euclidean displacement among the eight bind-box corners at each probe. Ordinary tracks allow positive uniform or nonuniform scales on orthogonal bones with unit bind scale. Bone chains retained for runtime controls and locators require positive uniform scale. `animated_textures` marks retained external PNG flipbooks whose vanilla clock continues through `pause()`. A skeletal animation sidecar alone does not enable it. [Emissive textures](models.md#native-light) retain their vanilla light floors. Triangle meshes, independently hidden parts, discontinuities, reflections, singular matrices and shear remain unsupported. Mesh is experimental.

## Verification scope

The [client trials](reports/compiler-rev-07.md) and [network and interpolation measurements](reports/compiler-rev-08.md) cover their respective Purpur 26.3 builds. Retest your server version, transport and CraftEngine configuration. The [Folia test build](folia-scheduling.md) covered two region threads and reconnects on 26.3-31. The release plugin still does not support Folia.
