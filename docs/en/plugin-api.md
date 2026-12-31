# Plugin API

[简体中文](../zh-CN/plugin-api.md) · [Documentation home](README.md) · [World displays](world-displays.md) · [Runtime guide](runtime.md) · [Animation controller](animation-runtime.md) · [Module switches](modules.md)

Look up [ModelCoreService](../../plugin/src/lab/modelcore/api/ModelCoreService.java) through Bukkit to read the published catalog. This example opens `idle` on the Ray entry `post_fox` from the 26.3 `mixed` pack. Animated GUI previews and model tooltips require Ray. Use `post_fox.native` for world displays and enable `menu_thumbnail` to show a static image in a chest menu. For entity integration, see [binding and removal](world-displays.md#bind-pets-and-cosmetics).

API 2 revision 6 adds [resource registration and guarded menus](plugin-resources.md). Start with the standalone Workshop project.

The same revision includes [MenuClock, panels and ParameterBindings](preview-controls.md), [SceneProgram](scene-editor.md) and [BlockStructure.nativeGeometry](block-structures.md). Local Maven versions are `2.6.0` and `2.6.0-java21`. When referencing JARs directly, include the matching Composer to read scene documents.

On the player’s owning thread, call `renderPlan(viewer, id, SceneCapabilities.Target.WORLD, Components.Style.NONE)`. Inspect `actual()`, `reasons()` and `recovery()`. Use `previewPrivately(owner, viewer, id, action)` for a connection-private world preview and close the returned handle when done. Recheck the plan after pack changes. For packet displays, `display.renderProfile("vehicle")` selects a [distance profile](configuration.md), `display.delivery()` reports the source and resolved limits, and an empty profile name restores inheritance.

API 2 revision 5 adds [components and viewer budgets](scene-components.md), [structures and timelines](scene-tutorial.md), and [retargeting and constraints](scene-motion.md). Check the revision, enabled modules and effective capabilities of the physical resource.

API 2 revision 4 adds [model roles and named parameters](model-roles.md) (`MODEL_ROLES`), [part interactions](part-interaction.md) (`PART_INTERACTIONS`) and [chest menu previews](menu-preview.md) (`MENU_PREVIEW`). Check `features()` for the required capability, then check support on the target model.

[Pack confirmation](#confirm-resource-pack-loading) · [Isolated preview](#isolated-preview-and-chest-slots) · [Items](#animated-items) · [Tooltips](#inline-model-tooltips-for-items-chat-and-buttons) · [Templates](#yaml-templates) · [Bone sampling](#bones-locators-and-local-hit-boxes)

## Dependency and lookup

Add this fragment to your plugin's `plugin.yml`.

```yaml
depend: [ModelCore]
```

1. Add `api/build/libs/ModelCore-API.jar` or `plugin/build/libs/ModelCore.jar` as a `compileOnly` dependency. If you use the module type from `shaderModule()` with the standalone API, include `composer/build/libs/ModelCore-Composer.jar` at compile time. The server's `ModelCore.jar` supplies the runtime classes. Keep them out of your plugin JAR.
2. The [default build](building.md) uses Java 25 and Paper 26.3. For 1.21.5 through 1.21.11, `-PpaperBaseline=1.21.11` produces Java 21 artifacts under `build/paper-1.21.11/libs/` in each module. Check [version coverage](compatibility.md) and match the API and plugin builds. Earlier API 2 builds may lack `ModelDisplay`, `inspect`, `Locomotion` or `prepareBones`.
3. For an optional dependency use `softdepend: [ModelCore]`. Keep API references in a separate integration class. Check `Bukkit.getPluginManager().isPluginEnabled("ModelCore")` before loading it.

**Early API 2 runtimes**. Include [ModelCoreProbe.java](../../examples/integration/ModelCoreProbe.java) in the consuming plugin. The major version remains 2. The current revision is 6. [Managed bindings and runtime controllers](entity-bindings.md) require revision 2. The lightweight attachment example below only needs revision 1. Early runtimes can lack `apiRevision()` and `features()`, so the probe uses the original API and looks up these methods by name. Older providers on the current interface inherit revision 0. Keep fields and methods referencing newer types in a separate adapter and load it only after this check succeeds.

```java
var service = org.bukkit.Bukkit.getServicesManager().load(lab.modelcore.api.ModelCoreService.class);
if (!example.ModelCoreProbe.supports(service, 1, "MODEL_DISPLAY", "ENTITY_ATTACHMENT"))
    throw new IllegalStateException("Requires ModelCore API 2 revision 1 with entity attachments");
```

`NATIVE_BONE_CONTROL` and `GEOMETRY_LOD` describe service features. Resolve the physical Native ID, then check `supportsBoneControl()` and `capabilities().contains("geometry_lod")` on its `ModelDetails`. The sampler returned by `nativeSampler(id)` lists exported nodes and write access in `boneNodes()`. See [RuntimePilot.java](../../examples/integration/RuntimePilot.java) for a Paper main-thread example.

Add this method to your enabled plugin. Call `preview(viewer)` from a command or event on Paper's main thread after the player loads the resource pack.

```java
private boolean preview(org.bukkit.entity.Player viewer) {
    var modelcore = org.bukkit.Bukkit.getServicesManager()
        .load(lab.modelcore.api.ModelCoreService.class);
    if (modelcore == null ||
            modelcore.apiVersion() != lab.modelcore.api.ModelCoreService.API_VERSION)
        return false;
    var entry = modelcore.model("post_fox");
    if (entry.isEmpty()) return false;
    int idle = entry.get().animationIndex("idle");
    return idle >= 0 && modelcore.openPreview(viewer, entry.get().id(), idle);
}
```

This opens the same dialog as `/modelcore preview dialog post_fox idle`. `openPreview` returns `false` for an offline viewer, missing `modelcore.preview` permission, a pending managed pack, missing Dialog support or a world-only model. An unknown ID or invalid clip index can raise `IllegalArgumentException`, so the example looks up both first. Startup validation can still be pending when the service registers. Query again after publication and release service references on disable.

Use the following Java snippets in separate methods. `modelcore` is the service above, `owner` is your enabled plugin, `viewer` is an online player, `world` is that player's world and `item` is a stack you own. Imports for `lab.modelcore.api.*`, `java.util.*`, `net.kyori.adventure.text.Component`, `org.bukkit.Material` and `org.bukkit.inventory.ItemStack` are omitted.

## Service operations

| When to call | Methods |
| --- | --- |
| Catalog snapshots on any thread | `models()`, `model(id)`, `modelsWith(capability)`, `details(id)`, `inspect(id)`, `actions(id)`, `image(id)` |
| Backend and asset queries on any thread | `worldModel`, `modelForBackend`, `nativeMotion`, `nativeSampler`, `resourceVersion`, `shaderModule` |
| Pure component work on any thread | `templateIds`, `template`, `tooltip` and `renderTemplate` without a player |
| Submit on the main thread, prepare on a worker | `prepareBones(id, nodes)` |
| Player checks and UI on Paper's main thread | `packState`, `confirmPack`, `openPreview`, `supportsStandalonePreview`, `guiComponent`, `setGuiSlot`, viewer overloads |
| Items and displays on Paper's main thread | `createItem`, `renderItem`, `playback`, `display`, `attach`, `place`, `placeNative`, `clear` and handle operations |

Thread checks throw `IllegalStateException` on the wrong thread. `apiVersion()` identifies major version 2. When supporting early releases, use the probe above to confirm revision 1 before calling `features()` directly. This build returns `false` for `supportsFolia()`.

`ModelInfo` exposes the catalog ID, display name, namespaced item-model ID, animation names in wire order,
compiled height, and per-animation timing. `animationInfo(index)` returns compiled seconds and the default
playback mode. Catalogs generated before API 2 have zero seconds and `DEFAULT` until rebuilt.

## Multi-model animation sync

Check for API 2 revision 3, `ANIMATION_SYNC` and `animationSync()` before using [AnimationSync](../../plugin/src/lab/modelcore/api/AnimationSync.java). Access groups and live displays on the Paper main thread. [AnimationSyncExamples.java](../../examples/integration/AnimationSyncExamples.java) drives the [three dials](../../examples/sync/README_EN.md). See also [runtime extensions](runtime-extensions.md).

### Bind and release

Choose an ID per plugin and scene. The same ID can appear under different owners. Each group owns a separate mutable source. Here `first` and `second` are two `dial` displays that your plugin has already placed in the same world with `placeNative`.

```java
var sync = modelcore.animationSync().orElseThrow();
var mapping = Binding.loop("spin3").ratio(-.5);
var plan = sync.inspect(second, mapping, NativeDisplay.Representation.PARTS);
if (!plan.supported()) throw new IllegalArgumentException(plan.reason());
var group = sync.create(owner, "demo", Drivers.timeCyclesPerSecond(1));
try {
    var members = group.bindAll(List.of(
        new BindingRequest(first, Binding.loop("spin2")),
        new BindingRequest(second, mapping)));
    var b = members.get(1);
    // Keep group and b for later ticks. Each command below can run independently.
    group.setRate(.5);
    b.setRatio(-.25, Rebind.KEEP_POSE);
    group.pause();
    group.seekCycles(2.375);
    group.setRate(-1);
    group.resume();
    var frame = group.snapshot();
} catch (RuntimeException | Error failure) {
    group.close();
    throw failure;
}
```

`bindAll` validates the service, owner, world, existing claims, physical page, clip and positive duration. A failed batch rolls back its new bindings. Each display accepts one synchronization writer. Select the desired page first. `binding.moveTo(otherGroup, mapping)` transfers a member within the same service and owner. The old handle and subscriptions expire on success. Use `binding.close()` for one member or `group.close()` for all members. Each display parks at its exact phase. Use `display.play(...)` for independent playback. The ordinary `resume()` clock has whole-tick resolution. The caller closes the displays it created. Empty groups keep ticking until closed, owner disable or service shutdown.

### Sources and time

Twenty logical ticks make one animation second. Lower TPS stretches wall-clock time. Game time is relative to group entry and continues through tick 24000. Each group publishes one immutable source snapshot per step. Host movement precedes synchronization, then controllers, springs, points and packet output consume the pose. Controls use the latest published position. `snapshot()` never advances time. Direct writes to `group.driver()` propagate to members on the next snapshot or step and can coalesce. Use the group methods to preserve individual event intervals. Group commands submitted inside callbacks run in order at the next logical step, up to 256 queued commands.

| Source and input | Behavior |
| --- | --- |
| `Drivers.timeCyclesPerSecond(initial, rate)` | Cycles and cycles per second. Use `setRate` for continuous speed changes, zero speed and reverse. `predict(tick)` extrapolates a constant rate while controls stay unchanged |
| `Drivers.manual()` | `setPosition` takes a signed continuous position. `advanceBy` takes a continuous delta. `seekCycles` jumps silently |
| `Drivers.progress()` | `setProgress` scrubs silently between 0 and 1. Non-finite and out-of-range values fail. Use `Binding.progress` to hold the last frame |
| `Drivers.distance(4)` | `setDistance(-1)` gives -0.25 cycles. Supply signed cumulative distance and use `seekCycles` to rebase after teleporting |
| `Drivers.custom(in -> in.data().getOrDefault("angle", 0d) / 360)` | Call `group.setData(Map.of("angle", 90d))`. The read-only input includes tick, elapsed seconds and previous snapshot. At most one call per step. Avoid I/O, blocking and recursive advancement |

Query optional controls with `driver.supports(AnimationDriver.Control.RATE)` and its peers. Among the built-ins, only custom drivers support `setData` and `replace`. The others throw `UnsupportedOperationException` for these operations. Pausing ignores deltas and updates the anchor for incoming absolute values. A custom source reanchors on the first sample after resume. Explicit seeks still work while paused. Exceptions and non-finite results freeze the last valid position. Inspect `snapshot().driver().failure()`, `faults()` and `diagnostic()`. Use `recover()` to retry, `replace(source, Rebind.ALIGN)` to adopt the new input or `KEEP_POSE` to preserve the position. The first custom sample after recovery or replacement aligns silently. Prediction never calls a custom function.

### Mapping, events and rendering

Cycle mapping uses `x = u × ratio + offsetCycles`. Time mapping uses `x = u × ratio × secondsPerCycle / clipSeconds + offsetCycles`. The source `u` stays signed and unwrapped. `Binding.time("spin3", 2)` samples the three-second clip at 1/3 when `u=0.5`. Fold only the result. `LOOP` uses `x - floor(x)`, `CLAMP` holds the endpoints and `PING_PONG` completes a round trip every two cycles. `finished()` is true at the clamped end. Scrubbing back clears it and the group keeps running.

Joining normally aligns immediately. `keepPose()` and `setRatio(r)` anchor at the current local position, then use `x0 + (u - u0) × slope` even after a later seek. `setOffsetCycles(b, Rebind.ALIGN)` restores absolute mapping with an offset in target cycles. `Binding.phaseAt` evaluates an absolute mapping offline. Read `phase()` for an anchored member. `checkpoint()` returns detached records with effective offsets. To restore, recreate the displays, source, pause state and bindings against compatible assets. Supply your own functions, input data, listeners and world references again.

- `onMarkers(markers, callback)` uses seconds within the clip. Forward motion covers `(a,b]` and reverse motion covers `[b,a)` in travel order. Reflections count endpoints once. Joining, seeking, resending and changing viewers skip history. Limits are 16 subscriptions per member, 256 hits per subscription per interval, and 4096 queued per group. `truncated()` counts shortened intervals. Controllers retain their own 128-event step limit.
- Native PARTS works with virtual and Bukkit displays. Direct `play`, `playAnimation`, `pause` and `resume` on a synchronized member fail. With `runtime_animation`, select the matching base clip at placement. Automatic state layers preclude binding. Other tracks, procedural edits and springs continue.
- `inspect(display, mapping, representation)` is a read-only preflight. Eligible baked FRAMES loops quantize to `1 / frameCount` and reuse the same item while the index holds. The group snapshot describes logical PARTS. Ray, Mesh, item and GUI shader clocks cannot directly express arbitrary group samples. Handle a rejected explicit request. Existing per-viewer preferences can temporarily fall back to PARTS during live control and recover when eligible.
- Compatible catalog publication keeps phase. A synchronized plain PARTS display can follow a uniquely named clip to another slot on the same physical page. This requires an unchanged pack, geometry LOD, skeleton, selected track, duration and playback mode. Entity IDs, points and subscriptions survive without replay. Displays with controllers, appearance layers or reserved alternative views still require compatible full definitions. An incompatible model, rig or clip resource retires the affected display with `RESOURCE_CHANGED` and unbinds it. Failed catalog preparation leaves the published generation in use. Reacquire handles after retirement or service replacement.

## Confirm resource pack loading

Check `packState(viewer)` on the main thread before sending custom items or virtual display packets. See [delivery settings](configuration.md).

On Paper, administrators can use the [visibility diagnosis command](commands.md#diagnose-model-visibility) to inspect pack receipts alongside a selected display. By default it shows the first blocker and next step. Add `details` to distinguish server observations, inferences and unknowns. Select an instance to see live display state. The command reads existing evidence without changing displays, pack delivery or audience routing, or invoking third-party viewer policies. It omits signed URLs, absolute paths, raw UUIDs and private player data.

Use `worldModel(id, Renderer.NATIVE)` to look up a published Native world resource. For a grouped instance, `NativeDisplay.supports(kind)` checks representation support and `representation(viewer)` reports the viewer's effective representation on the server. A `runtimeSupport` result applies to the requested feature. For example, check basic Ray, Mesh and static Native displays against their own resources and capabilities when `RUNTIME_ANIMATION` is unavailable. Pack receipts and packet delivery records cannot verify client rendering or detect Iris. The [private compatibility trial](commands.md#run-a-private-native-trial) requires a confirmed pack and isolation for the target connection. It leaves third-party display handles unchanged.

- When `converter.resource-pack.url` serves this build's `ModelCore.zip`, ModelCore manages delivery using the request UUID and the ZIP's SHA-1. Only `SUCCESSFULLY_LOADED` for the current request gives `LOADED`. Wait through `DOWNLOADED` and provide a fallback for `DECLINED` or `FAILED`.
- With a blank URL and a published version, viewers start in `WAITING`. Before an external manager sends its request, save the value of `modelcore.resourceVersion()` along with the connection and request UUID. On successful loading, check the request and connection, then call the method below on the main thread. Invalidate previous requests before a retry so a late success cannot confirm a superseded request.
- A manually installed startup catalog can return `UNMANAGED` with no version. Verify installation yourself. If reloading a changed manual TSV produces a new `catalog-` token, follow the external confirmation flow again.

```java
private boolean confirmLoaded(ModelCoreService modelcore, org.bukkit.entity.Player viewer,
                              String requestedVersion) {
    return viewer.isOnline() && requestedVersion != null
        && modelcore.confirmPack(viewer, requestedVersion)
        && modelcore.packState(viewer) == PackState.LOADED;
}
```

`confirmPack` returns `false` for a stale version, a disconnected player, a ModelCore-managed request or no active version. Reading the current version inside the callback cannot establish what the player loaded. `shaderModule()` returns the validated mixed-pack module and its version together. Native-only packs and manual catalogs without a module return empty.

## Isolated preview and chest slots

Use `supportsStandalonePreview()` to check server and catalog availability before opening an isolated session. Each player can have one such session with no catalog navigation. Here the calling plugin uses its own `pets.post_fox` permission.

```java
ModelAccessProvider allowed = (player, id) ->
    id.equals("post_fox") && player.hasPermission("pets.post_fox");
var options = new PreviewOptions("post_fox", 0)
    .camera(45, 10, 1, false)
    .buttons("Select", "Cancel", "Back");

if (modelcore.features().contains(ModelCoreService.Feature.ISOLATED_PREVIEW)
        && modelcore.supportsStandalonePreview()) {
    var opened = modelcore.openPreview(owner, viewer, options, allowed, result -> {
        if (result.reason() == PreviewResult.Reason.CONFIRMED) {
            owner.getLogger().info("Selected " + result.options().modelId());
        }
    });
    opened.ifPresent(session -> {
        // Update this session from a subsequent action in the host plugin.
        session.update(session.options().camera(90, 20, 1.25, false));
    });
}
```

- An empty result means no session opened. Check the connection, `modelcore.preview`, managed pack readiness, GUI support for this model and any existing session. The caller must verify manually installed `UNMANAGED` packs.
- The policy receives the canonical physical model ID on open, update and confirmation. Call `session.update(options.select(id, clip))` to select another authorized model and clip. A rejected update keeps the current page. A successful update invalidates the previous buttons. Clip indices refer to that physical model. A GUI sprite loops on its own clock and cannot follow the progress of a one-shot world display.
- `camera(yaw, pitch, scale, spin)` quantizes yaw to 5.625° steps, pitch to 10° steps between −70° and 70°, and scale to quarter octaves from 0.25 to about 3.36.
- Only `CONFIRMED` grants consent. Back yields `BACK`, the cancel button and Escape use `CANCELLED`, and `session.close()` yields `CLOSED`. Buttons request a return to the previous screen. Restore any custom UI in the callback as needed. Replacement, access loss, pack unavailability, disconnect and catalog retirement have distinct end reasons. Callbacks run at most once. Owner disable or scheduler rejection can prevent delivery. Treat `REPLACED`, `ACCESS_DENIED`, `PACK_UNAVAILABLE`, `DISCONNECTED` and `RELOADED` as unconfirmed outcomes. Clear pending application state when your plugin disables.

Reserve a slot in a private chest that is already open for the viewer. This example assumes `chest` has slot 10.

```java
if (modelcore.features().contains(ModelCoreService.Feature.GUI_SLOT)) {
    var status = modelcore.setGuiSlot(viewer, chest, 10, "post_fox",
        DisplayAnimation.looping(0), allowed, ItemStack.of(Material.BARRIER));
    // MODEL selects the carrier, FALLBACK selects the substitute, STALE skips the write.
}
```

Only the target slot is updated. A shared, closed or replaced chest returns `STALE`. An unconfirmed managed pack, unsupported model or denied selection uses the fallback. Pass `null` to clear the slot. Both the visual and its hit area occupy one slot. The host must reserve that slot and handle clicks and drags. No global inventory interceptor or `oversized_in_gui` is required. For a larger image, use `modelcore.guiComponent(viewer, options, allowed, fallback)` in a sprite-capable screen. Reserve 90 × 90 GUI pixels. The component has no click handler.

Reuse `allowed` and `options` from the example above. `setGuiSlot` rechecks the open chest and catalog. An out-of-range slot raises `IndexOutOfBoundsException`.

## Animated items

`createItem` builds a paper carrier with the compiled model's namespaced `item_model` and custom-model-data tag.
The returned stack can be supplied to an `ItemDisplay`, item frame, hand, inventory, or another vanilla item
rendering context.

Use `renderItem` when an integration also needs the encoded value or a copy button in chat. `RenderItem.component()`
only explains and copies the carrier fields. Actual rendering still requires `itemStack()` in an inventory,
`ItemDisplay`, or a packet adapter. `craftEngineDefinition()` emits the stable `item_model` definition only.
CraftEngine's public integer `custom_model_data` processor cannot replace ModelCore's animated colour carrier.

```java
var animation = DisplayAnimation.looping(0);
ItemStack stack = modelcore.createItem("post_fox", animation, world);
ItemStack pose = modelcore.createItem("post_fox", DisplayAnimation.paused(0, .25), world);
RenderItem snapshot = modelcore.renderItem("post_fox", animation, world);
```

Use each call independently. Moving playback starts at the supplied world's current game tick. Creating a new stack restarts the clip. A paused pose is independent of the world clock. Pass these values to `DisplayAnimation`.

- an animation index from 0 through 15 on the current physical page.
- speed `QUARTER`, `HALF`, `THREE_QUARTERS`, `NORMAL`, `ONE_AND_HALF`, `DOUBLE`, `TRIPLE`, or `PAUSED`.
- playback `DEFAULT`, `LOOP`, `ONCE`, or `HOLD`.
- a phase only for paused playback.

`DEFAULT` uses the mode compiled into the selected animation. The speed table and its limits match the current
model protocol. `standard`, `looping`, `once`, `holding`, and `paused` are convenience factories.

The external plugin owns a stack returned by `createItem`, including the entity or inventory that contains it.
ModelCore does not track or remove that entity.

## Playback progress and packet-driven displays

Keep a playback session to track progress for an item or a virtual display.

```java
AnimationPlayback playback = modelcore.playback(
    "post_fox",
    DisplayAnimation.looping(0),
    world
);

ItemStack initialMetadata = playback.itemStack();
double progress = playback.progress();
double seconds = playback.durationSeconds();
boolean ended = playback.finished();
```

`progress()` is the logical phase predicted from the supplied Bukkit world's game time. The shader calculates
the rendered phase on the client and has no return channel, so the rendered phase may trail it by normal
client-clock latency. `elapsedSeconds()` is elapsed time inside ModelCore's 24,000-tick time window.
`totalElapsedSeconds()` reports full elapsed time during playback. `durationSeconds()` reflects the encoded rate.
The 24-bit carrier quantizes paused poses to 32767 intervals.

Reacquire `worldDisplay.playback()` after `play`, model changes or reload. When sending your own packets, send the item
model and RGB from `carrier()` and save its `nextUpdateTick()`. At that world game tick, fetch and send the
next carrier. `Long.MAX_VALUE` means no scheduled refresh. A single packet cannot enforce persistent ONCE
or HOLD behavior across clock wraps. Texture flipbooks have an independent 24,000-tick window and can restart.

For your own packet adapter, send `itemStack()` as the display's item metadata and keep the playback session.
Create a new session and resend the item when changing animations. Calling `playback()` alone leaves viewer
tracking, updates and removal to your plugin. Use `place()` or `placeNative()` for automatic management.

CraftEngine's `item_display` furniture element follows the same carrier shape. It sends a synthetic
`minecraft:item_display` add-entity packet followed by entity data, and builds the item metadata from a CE item ID
plus item patch. A CE configuration therefore has to produce the matching ModelCore `item_model` and
`custom_model_data.colors[0]`, or a separate adapter has to send the API session's stack. The CE furniture
configuration does not accept a Bukkit `ItemStack` directly.

Progress describes geometry animation. Texture flipbooks retain their independent compiled clock.

## Managed world displays

Use `display` with a `Location at` in a loaded chunk to select a single or grouped display from the compiled metadata. To choose explicitly, call `place` for one `WorldDisplay` or `placeNative` for a grouped `NativeDisplay`. Passing a grouped track to `createItem`, `renderItem`, `playback` or `place` raises `IllegalArgumentException`.

For a Bukkit entity `Entity host`, create a binding with this method. Store the returned `ModelDisplay` in your plugin.

```java
private Optional<ModelDisplay> bind(ModelCoreService modelcore,
                                    org.bukkit.plugin.Plugin owner,
                                    org.bukkit.entity.Entity host) {
    var renderer = ModelDisplay.Renderer.CATALOG;
    var model = modelcore.worldModel("post_fox", renderer);
    if (!host.isValid() || model.isEmpty()) return Optional.empty();
    int idle = model.get().animationIndex("idle");
    if (idle < 0) return Optional.empty();
    return Optional.of(modelcore.attach(owner, host, model.get().id(), renderer,
        DisplayAnimation.looping(idle), 1f, EntityAttachment.FEET));
}
```

In subsequent events check `display.isAlive()`, then play a single sniff with `display.playAnimation("sniff")` or start walking with `display.playAnimation("walk")`. Hide the display with `display.visible(viewer, false)`. Use `display.remove()` when finished or `modelcore.clear(owner)` for all API displays owned by your plugin.

[World displays](world-displays.md) covers transport, UUIDs and quotas. [Dynamic Native](world-displays.md#dynamic-native) shows `nativeSampler(id)`, `onRetire(...)`, `entityIds(viewer)` and `representation(...)`.

### Switch between idle and walk as the host moves

`Locomotion` requires two distinct clips with unique names on one physical entry. Both `post_fox` and `post_fox.native` include `idle` and `walk`, plus `sniff` for a one-shot interruption. See [automatic switching and one-shot actions](world-displays.md#switch-between-idle-and-walk-as-the-host-moves).

## Text images

Generated catalogs return an image only for a direct sprite. Use `modelsWith("text_image")` to list them. Manual catalogs rely on an externally supplied resource path.

```java
var sprite = modelcore.image("post_fox");
if (sprite.isEmpty()) return;
ModelImage image = sprite.get();
String ceText = image.placeholder();
String ceConfig = image.craftEngineDefinition();
if (ModelImage.supported()) {
    Component nativeComponent = image.component();
}
```

`component()` is a ModelCore Adventure sprite object. After the resource pack is loaded it can be sent directly to
chat, lore, Dialog, or another Adventure text entry. `placeholder()` is CraftEngine syntax and is resolved only
after CE loads the `images` block returned by `craftEngineDefinition()`. Paper and the vanilla client do not parse
`<image:...>` on their own. This text image is a static PNG view and carries no geometry animation clock. Use
`tooltip(...)` for animated hover text.

## Inline model tooltips for items, chat and buttons

Rebuild and publish the mixed 26.3 pack with the matching Java compiler. Check
`features().contains(ModelCoreService.Feature.MODEL_TOOLTIP)` and `details(id)` for
`supportsTooltip()`, or call `modelsWith("model_tooltip")`. The examples below are independent.
Only the button uses Paper's `io.papermc.paper.registry.data.dialog.ActionButton`.
Generating a preview opens no screen, creates no entities, listens to no pointer events and sends no updates.

```java
var options = ModelPreviewOptions.builder("post_fox")
    .canvas(104, 88).modelSize(64).scale(1).offset(0, -3)
    .animation("idle").speed(1).paused(false)
    .autoRotate(true).yaw(0).pitch(10)
    .background(0x192D42).borderless(true).build();
Component fallback = Component.text("Post Fox");
ModelTooltip tip = modelcore.tooltip(viewer, options, fallback);

item.editMeta(meta -> {
    var lines = new java.util.ArrayList<Component>();
    var existing = meta.lore();
    if (existing != null) lines.addAll(existing);
    if (lines.size() + tip.lore().size() <= 256) {
        lines.addAll(tip.lore());
        meta.lore(lines);
    }
});
Component chat = Component.text("Post Fox").hoverEvent(tip.hoverEvent());
var button = ActionButton.builder(Component.text("Post Fox")).tooltip(tip.component()).build();
```

- Call the viewer overload on Paper's main thread. It checks the connection and current pack state. Check the client version and shader settings separately.
- The pure overloads are safe on workers. With a protocol proxy use
  `modelcore.tooltip(options, clientVersion, confirmedVersion, fallback)`. Supply the recipient's actual
  Minecraft release and the ModelCore `resourceVersion()` token confirmed on that connection. The currently
  published token alone does not establish readiness. If you already verified both client and pack,
  use `modelcore.tooltip(options, PackState.LOADED, fallback)`. Neither pure overload accesses worlds
  or players.
- Inspect `tip.status()` for the outcome. Pending packs, mismatched versions, missing font or sprite support,
  unavailable Ray GUI rendering, and unknown or ambiguous clips all preserve the supplied single-line fallback.
  Pick text or a static icon that is available on that client. Clip lookup is case insensitive and spans the
  library. Omit the name to select the first clip, or supply a physical page ID to narrow lookup.
- The client game clock loops the clip independently of when hovering starts. Speeds are 0, 0.25, 0.5, 0.75,
  1, 1.5, 2 and 3. Zero speed or `paused(true)` selects the first pose and freezes rotation and flipbooks.
  Otherwise flipbooks use their own clocks. GuiTag quantizes yaw to 5.625°, pitch to 10° within ±70° and
  scale to quarter octaves between 0.5 and 2.
- Canvas width is 24–160 GUI pixels and height is 24–158. `rows()` and `canvasHeight()` return the reserved lines and rounded height. Positive offsets move right and down and must leave at least 18 pixels. Java defaults to `modelSize(0)`, the largest fitting square with a one-pixel inset for a visible border. `modelSize(64)` fixes the side at 64 pixels and must fit after offsets. `scale` zooms inside the square and can crop the edges. The default is transparent and borderless. `transparent()` clears the fill and `border(rgb)` enables an outline. The client still draws the outer vanilla tooltip.
- Preserve each complete lore line, including spacers, fonts and colors. Keep other text on separate lines.
  Vanilla allows 256 lore lines. Its positioner can still clip very long content on a small screen.
  Regenerate after a pack change. For persistent or shared items all recipients need the same confirmed pack.
- The mixed 26.3 pack supports Ray GUI rendering. Native-only targets use the static fallback. The server cannot detect a shader pack replacing the text shader.

### YAML templates

Add the [sample template](templates.md) named `base_card` to `templates.yml` at the project root. `templateIds()` lists the loaded templates. This example builds hover text through the same renderer as the Java preview.

```java
var variables = Map.of("model", "post_fox", "clip", "idle");
Component fallback = Component.text("Post Fox");
ModelTooltip tip = modelcore.renderTemplate(viewer, "base_card", variables, fallback);
Component chat = Component.text("Post Fox").hoverEvent(tip.hoverEvent());
```

`template(id, variables)` resolves the layout and returns empty for a missing template or invalid arguments. Pass the resulting `ModelTemplate` to `renderTemplate(viewer, template, fallback)`. After verifying the client and pack, use `renderTemplate(template, state, fallback)` or `renderTemplate(id, variables, state, fallback)` on a worker. Pass the verified `PackState` as `state`. Unknown models and clips trigger fallback during rendering. Check `tip.rendered()` and `tip.status()`.

`/modelcore admin template reload` keeps the previous valid layout on a parse failure. Resolve cached templates again after a successful reload. Images, fonts and some layout values are built into the pack. See [templates](templates.md) for when to rebuild and confirm a new version.

## Inspect a published model

Use `details(id)` for the backend and capabilities of a physical entry. Use `inspect(id)` for geometry and motion measurements.

### Query published geometry and motion bounds

`inspect(id)` reads `model()`, `details()` and measurements from one validated deployment without disk I/O
or source parsing. It can return empty while startup validation is pending or when using a manual catalog.
Snapshots remain readable across reloads. Query again for current data. Each lookup uses the physical
catalog ID. For a dual model, `inspect("post_fox")` reads the Ray entry. Resolve its Native variant explicitly.

```java
var analysis = modelcore.modelForBackend("post_fox", "native")
    .flatMap(entry -> modelcore.inspect(entry.id()));
analysis.ifPresent(a -> {
    int clip = a.model().animationIndex("idle");
    if (clip < 0 || a.bounds().height() == 0) return;
    double scale = a.bounds().scaleForHeight(1.8);
    var box = a.bounds(clip).scaled(scale).translated(10, 64, -2);
    double width = box.width();
    int logicalDisplays = a.displayCount();
});
```

- `bounds()` covers all clips. `bounds(index)` covers one clip in catalog order. Coordinates are relative
  to the display origin, in blocks. `scaled` scales uniformly about that origin and `translated` shifts
  along the axes. Handle world rotation and collisions separately. `scaleForHeight` requires positive
  model and target heights. Check the result against the 0.1 to 16 placement range before spawning.
- `cubes()`, `triangles()` and `bones()` count input geometry and bones. `primitives()` counts compiled
  primitives. `textureWidth()` and `textureHeight()` measure the primary image. `groups()` counts motion
  groups. `displayCount()` counts full-detail logical displays, one per grouped Native part or one for
  other models. Distance, frame playback and viewers affect actual visible counts and traffic.
- `samples()` counts stored samples for Ray and Mesh, compile-time pose evaluations for dynamic Native
  and one pose for static Native. `maxError()` uses report units. `maxErrorAuthorPixels()` converts the
  value to author pixels. Both measure compiler probes only, excluding network and client interpolation.
- `sourceFile()` is a display-only relative path, empty when unavailable. `warningCount()` counts all
  reported warnings. `warnings()` keeps the first three with up to 160 Unicode code points each.
  Read `models-report.json` for the complete diagnostics.

## Bones, locators and local hit boxes

### Control exported Native bones directly

Use `placeNative` with the [sample blueprints](world-displays.md#build-both-resources-for-one-model) and keep the returned `NativeDisplay` handles. Run these methods on Paper's main thread. The skiff adds yaw to `rudder` as it starts cruising. The quaternion uses the half angle. The coffer holds its final pose after `open`.

```java
private void steer(NativeDisplay skiff, double degrees) {
    if (!skiff.isAlive() || !skiff.modelId().equals("brass_skiff.native")) return;
    skiff.playAnimation("cruise");
    double half = Math.toRadians(degrees) / 2;
    skiff.setBoneOverride("bone:rudder",
        BoneOverride.rotate(0, Math.sin(half), 0, Math.cos(half)));
    BonePose hook = skiff.bonePose("locator:cargo_hook");
}

private void openCoffer(NativeDisplay coffer) {
    if (!coffer.isAlive() || !coffer.modelId().equals("tide_coffer.native")) return;
    coffer.playAnimation("open");
}
```

Call `steer` once when cruising starts. For later steering changes, update just `setBoneOverride`. Playing `cruise` again restarts the clip. Use `skiff.clearBoneOverride("bone:rudder")` to restore the current animated pose. `hook.x()`, `hook.y()` and `hook.z()` give the locator's world coordinates at the time of the call. As the coffer opens, read `coffer.bonePose("bone:lid")` and `coffer.bonePose("locator:lid_handle")` in later events. Locators are read-only. Check write access in `boneNodes()` when changing models and release the displays when finished.

### Prepare sampling frames from source models

Use `/modelcore admin nodes <ID>` to list selectors. Get the physical ID from `display.modelId()`.
After catalog validation, `modelsWith("bone_source")` lists entries with source fingerprints.
Manual catalogs and older reports lack this capability. Enable `converter.enabled`, keep the matching
project and compiler settings available, and reimport if necessary.

Use the `ModelDisplay` handle saved when binding `post_fox` as `display`. Submit one main-thread request for the head bone and muzzle locator, in that order. Use node 0 to test a local hit box and node 1 to read the locator.

```java
String physical = display.modelId();
if (modelcore.details(physical)
        .filter(d -> d.capabilities().contains("bone_source")).isEmpty()) return;
var ready = modelcore.prepareBones(physical, java.util.List.of("bone:head", "locator:muzzle_tip"))
    .thenApply(BoneSampler::frame).toCompletableFuture();
var box = new BoneBox(-2, -2, -2, 2, 2, 2);
double[] tip = new double[3];
```

Keep `ready`, `box` and `tip` for later skill events. Use them on the main thread after checking that
the ray and the target display are in the same world.

```java
if (!display.isAlive()) return;
BoneSampler.Frame frame;
try {
    frame = ready.getNow(null);
    if (frame == null) return;  // Still preparing
    display.sampleBones(frame);
} catch (java.util.concurrent.CompletionException
         | IllegalArgumentException | IllegalStateException error) {
    owner.getLogger().warning("Bone pose unavailable " + error);
    return;  // Discard failed requests and check the model and version before preparing again.
}
if (frame.visible(1)) frame.point(1, 0, 0, 0, tip, 0);  // World coordinates
var eye = viewer.getEyeLocation();
var dir = eye.getDirection();
double distance = frame.intersect(0, box, eye.getX(), eye.getY(), eye.getZ(),
    dir.getX(), dir.getY(), dir.getZ(), 6);
boolean hitHead = Double.isFinite(distance);
```

- Request 1 through 128 distinct nodes. Indexes follow request order. Names and IDs are case-sensitive.
  Use the listed `bone#N` or `locator#N` selectors to disambiguate names. Preparation shares the converter
  worker with a limit of 8 pending preparations including the active one. A full queue, edited inputs,
  missing or ambiguous nodes and other failures complete the request exceptionally. Completion callbacks
  may run on the converter worker or the thread disabling the plugin. Use your own executor for
  heavy work. Avoid blocking callbacks or waiting for results on the main thread.
- Share the immutable `BoneSampler` across displays of the same physical model and selection.
  `activeBones()` includes required ancestors. Allocate a separate `sampler.frame()` per concurrent user.
  Reuse one frame for sequential calls. Sampling overwrites it. Only read it after a successful sample.
  `sampler.version()` fingerprints model settings, dependencies, compiler, target and related inputs.
  A retained sampler can still evaluate its own source snapshot. Displays reject frames with a different
  physical ID or source fingerprint. Even an unchanged client ZIP may require preparing a new frame.
- `frame.sample(clip, phase)` accepts a catalog animation index and can run off-thread. It evaluates in
  author pixels at phase 0 through 1, including the last key at 1. `sampler.seconds(clip)` is the source
  duration before playback-rate quantization. Call `display.sampleBones(frame)` on the main thread for
  world coordinates in blocks. It uses the current logical clock and display transform even with no
  viewers. Dynamic Native displays include the instance's active bone overrides. Check `worldSpace()`, `clip()` and `phase()` for the last sample. Client interpolation, network
  latency, renderer quantization and approximate Native grouping can affect the visible result.
- Local offsets in `point` and the bounds of a `BoneBox` always use author pixels.
  `matrix(node, dst, offset)` writes 12 doubles for a row-major 3×4 affine transform from the node to
  the sampled space. `visible` reflects inherited animation visibility. Check viewer tracking and
  resource-pack readiness separately.
- Express the ray, range and hit distance in the sampled space. Supply a nonzero direction and a finite,
  nonnegative range. An origin inside the box returns zero. A miss, hidden node or singular transform
  returns positive infinity. The caller defines the box. Queries spawn no entities. Handle block occlusion,
  permissions, damage and interaction events in your plugin. Use `nativeSampler(id)` for compiled rigid parts.

Discard failed or cancelled results. Recheck the display, physical ID and source version before submitting again. Avoid requeuing the same request every tick.

## Clip libraries and server-side blending

Check `features()` for `CLIP_PAGES`, `ANIMATION_TIMELINE`, `CPU_MOLANG`, `CPU_LAYERS`, `CPU_BONE_CONTROL` and `CPU_TRANSITION`. For `IMPORT_STATISTICS`, read `inspect(id).flatMap(ModelAnalysis::imports)`. Older builds may have no statistics. `supportsAnimation()` describes the backend and `hasAnimations()` describes the deployed clips.

Use the first page ID as `libraryId` and the prepared `BoneSampler` as `sampler`. This example assumes two clips on the same page, a timed first clip, a bone as the first selected node, a health snapshot in `double healthSnapshot` and caller-defined handlers `onEvent(String, String)` and `onComplete()`. `actions(libraryId)` returns physical IDs and page-local slots. On a live display, use `playAnimation(name)` to switch pages by name. Prepare a matching frame for the new `display.modelId()` after the switch.

```java
var pages = modelcore.actions(libraryId);
for (var action : pages) {
    String carrier = action.modelId();
    int slot = action.clip().index();
    // Use carrier and slot together when creating a display.
}

var clock = new AnimationTimeline(sampler.seconds(0), true, sampler.events(0));
var frame = sampler.frame();
var mix = new BoneSampler.Mix(
    List.of(new BoneSampler.Layer(1, .4, 10, .8, Set.of(0))),
    List.of(BoneSampler.Adjustment.visibility(0, true)),
    (name, args, time, life) -> name.equals("query.health")
        ? OptionalDouble.of(healthSnapshot) : OptionalDouble.empty());
clock.advance(.05, marker -> onEvent(marker.kind(), marker.payload()), this::onComplete);
frame.sample(0, clock.state().phase(), mix);
frame.transition(0, clock.state().phase(), 1, .4, .25, mix);
```

Keep one `AnimationTimeline` per clock and advance it by logical elapsed seconds. Use `pause()`, `resume()`, `speed(factor)` and `seek(phase)`. End markers precede the new start on wrap. A non-looping clock completes once. Treat payloads as inert data.

Each `Layer` overrides keyed channels in increasing priority. An empty mask covers all bones. Other masks contain selected bone indexes. Full transitions also blend unkeyed channels back to bind before overlays and adjustments. Supply the weight over time. Rotations take the short quaternion arc. Visibility changes at 0.5. Mixing incompatible rotation spaces fails. Use the result for hit boxes, attachments or a custom renderer. CPU mixing does not update items automatically. Use `NativeDisplay.setBoneOverrides(...)` to change exported bones on a dynamic Native display.

## Automatic conversion and reload

`ModelCoreService` reads published models. [Configure](configuration.md) the project and target, [import source files](models.md), then use the [admin commands](commands.md). `/modelcore admin check` runs a test build. `/modelcore admin import` requires at least one included blueprint and publishes the entire project. With conversion enabled, `/modelcore admin convert` and `/modelcore admin reload` publish the full project. With conversion disabled, `reload` reads the manual catalog.

Matching build records and delivery settings preserve menus, displays and playback. Server tracks can change without changing the client ZIP. `resourceVersion()` alone cannot detect a track change. After a runtime switch reacquire the catalog snapshots, playback sessions and samplers and check that displays are still alive.

Offline tools can use `scan`, `clips`, `nodes` and `pose` from the [build and CLI guide](building.md). The compiler module's `lab.modelcore.pack.PackBuilder` provides synchronous methods that read files. Run them on a worker. `pose` returns a `ModelPose.Sample` in author pixels before quantization, including position, visibility and a row-major 3×4 affine matrix. For compiled groups use `nativeSampler(id)`, which reports translation in blocks.

### External export tools

Place supported source files directly in `blueprints/`. The optional `tools/import_external.py` helper can stage a Blockbench project, PNG files, `.mcmeta` and a GeckoLib animation library under the flat `models/` directory. From the repository root, this example stages a copy of the skiff under a separate ID. Skip this step when using the bundled blueprints directly. The script copies files and runs reference parser checks. The Java compiler handles production encoding and backend validation.

```powershell
python -X utf8 tools/import_external.py blueprints/wayfarers/brass_skiff.bbmodel `
  --id skiff_copy --name "Skiff Copy" `
  --animation idle --animations "cruise,bank" `
  --output models
```

The script defaults to the primary clip. `--animations all` chooses up to 15 additional clips and lists omitted
names. An explicit list over the limit fails. The script expands bare `--parameter` names to form `query.<name>`
and requires `--force` to overwrite different files. Java blueprint imports require an explicit selection
when all clips would exceed the limit. Use and redistribute third-party assets only under their respective licenses.
