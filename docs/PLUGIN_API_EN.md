[简体中文](PLUGIN_API.md) | [English](PLUGIN_API_EN.md)

# External Plugin API

ModelCore publishes a versioned Bukkit service for server plugins. It lets another plugin browse the compiled
model catalog, open a ModelCore preview, create an animated carrier item, and place non-persistent model displays
without depending on ModelCore's internal command or protocol classes.

API version 2 targets Paper/Purpur 26.3 and is included in `ModelCore.jar`. It is versioned so a future
incompatible change can introduce a new service API rather than changing method meanings silently.

## Dependency and lookup

An external plugin can declare an optional dependency:

```yaml
softdepend: [ModelCore]
```

Compile against `ModelCore.jar` and look up the service after ModelCore enables:

```java
import lab.modelcore.api.ModelCoreService;
import org.bukkit.Bukkit;

ModelCoreService modelcore = Bukkit.getServicesManager().load(ModelCoreService.class);
if (modelcore == null || modelcore.apiVersion() != ModelCoreService.API_VERSION) {
    // ModelCore is absent or does not provide this API version.
    return;
}
```

`softdepend` is appropriate when ModelCore support is optional. Use `depend` when the external plugin cannot run
without it. ModelCore does not depend on the external plugin.

## Service operations

```java
public interface ModelCoreService {
    int apiVersion();
    List<ModelInfo> models();
    Optional<ModelInfo> model(String id);
    boolean openPreview(Player player, String modelId, int animation);
    ItemStack createItem(String modelId, DisplayAnimation animation, World world);
    AnimationPlayback playback(String modelId, DisplayAnimation animation, World world);
    WorldDisplay place(Plugin owner, Location location, String modelId,
                       DisplayAnimation animation, float scale);
    int clear(Plugin owner);
}
```

| Operation | Result | Thread |
| --- | --- | --- |
| `models()` / `model(id)` | Immutable snapshot of the compiled catalog | Any thread |
| `openPreview(...)` | Opens the single-model dialog at one animation | Main thread |
| `createItem(...)` | Returns a new vanilla carrier `ItemStack` | Any thread when the supplied `World` is safe to query |
| `playback(...)` | Combines a carrier with its logical start time and progress queries | Main thread |
| `place(...)` | Spawns and returns a tracked fixed `ItemDisplay` | Main thread |
| `clear(owner)` | Removes live displays created for that plugin | Main thread |

Wrong-thread operations throw `IllegalStateException`. Unknown models, out-of-range animation indexes, invalid
scales, and malformed API values throw `IllegalArgumentException` instead of being clamped or silently ignored.

`ModelInfo` exposes the catalog ID, display name, namespaced item-model ID, animation names in wire order,
compiled height, and per-animation timing. `animationInfo(index)` returns compiled seconds and the default
playback mode. Catalogs generated before API 2 have zero seconds and `DEFAULT` until rebuilt.

## Preview

```java
boolean shown = modelcore.openPreview(player, "foxmaid", 3);
```

This uses the same catalog page and permission as `/modelcore dialog`. It returns `false` when the player is offline,
the server cannot accept the dialog, or the player lacks `modelcore.preview`. The calling plugin decides when an
external feature should offer the preview.

## Animated items

`createItem` builds a paper carrier with the compiled model's namespaced `item_model` and custom-model-data tag.
The returned stack can be supplied to an `ItemDisplay`, item frame, hand, inventory, or another vanilla item
rendering context. It is not restricted to ModelCore's own demo entity.

```java
ItemStack stack = modelcore.createItem(
    "foxmaid",
    DisplayAnimation.looping(3),
    player.getWorld()
);
```

Moving playback uses the supplied world's current game time as its start. Recreating a stack later restarts the
clip. Paused playback has no time dependency:

```java
ItemStack pose = modelcore.createItem(
    "foxmaid",
    DisplayAnimation.paused(3, 0.25),
    world
);
```

`DisplayAnimation` contains:

- an animation index from 0 through 15;
- speed `QUARTER`, `HALF`, `THREE_QUARTERS`, `NORMAL`, `ONE_AND_HALF`, `DOUBLE`, `TRIPLE`, or `PAUSED`;
- playback `DEFAULT`, `LOOP`, `ONCE`, or `HOLD`;
- a phase only for paused playback.

`DEFAULT` uses the mode compiled into the selected animation. The speed table and its limits match the current
model protocol. `standard`, `looping`, `once`, `holding`, and `paused` are convenience factories.

The external plugin owns a stack returned by `createItem`, including the entity or inventory that contains it.
ModelCore does not track or remove that entity.

## Playback progress and packet-driven displays

Create a playback session when an item is sent to an entity or a virtual display:

```java
AnimationPlayback playback = modelcore.playback(
    "foxmaid",
    DisplayAnimation.looping(3),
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

Reacquire `worldDisplay.playback()` after play, model changes or reload. For virtual displays, send the item
model and RGB from `carrier()` and save its `nextUpdateTick()`. At that world game tick, fetch and send the
next carrier. `Long.MAX_VALUE` means no scheduled refresh. A single packet cannot enforce persistent ONCE
or HOLD behavior across clock wraps. Texture flipbooks have an independent 24,000-tick window and can restart.

The same session supports CraftEngine-style packet-only `ItemDisplay` implementations. The external packet
adapter sends the `ItemStack` from `itemStack()` as the virtual display's item metadata and keeps that object as
its session. Replacing the animation means creating a new session and resending item metadata. ModelCore sends no
virtual entity packets itself and does not own the adapter's viewer list or removal lifecycle. No ProtocolLib,
PacketEvents or CraftEngine dependency is added to ModelCore.

CraftEngine's `item_display` furniture element follows the same carrier shape. It sends a synthetic
`minecraft:item_display` add-entity packet followed by entity data, and builds the item metadata from a CE item ID
plus item patch. A CE configuration therefore has to produce the matching ModelCore `item_model` and
`custom_model_data.colors[0]`, or a separate adapter has to send the API session's stack. The CE furniture
configuration does not accept a Bukkit `ItemStack` directly.

Progress describes geometry animation. Texture flipbooks retain their independent compiled clock.

## Managed world displays

```java
WorldDisplay display = modelcore.place(
    this,
    location,
    "foxmaid",
    new DisplayAnimation(3, DisplayAnimation.Speed.DOUBLE,
        DisplayAnimation.Playback.LOOP, 0),
    1.5f
);

display.play(DisplayAnimation.holding(2));
display.scale(2.0f);
display.remove();
```

The display is a fixed, non-persistent `ItemDisplay`, positioned at the supplied location and using its yaw.
`play` replaces the animation using the entity world's current game time. `scale` changes uniform scale in the
supported 0.1 through 16 range. `remove` is idempotent and only removes the entity if it still has ModelCore's
active handle for the creating plugin. Entity unload, owner cleanup and plugin disable retire handles. Use
`move`, `transform`, `brightness`, `visible`, `switchModel`, `pause` and `resume` on the primary thread.
`api.max-displays-per-plugin` defaults to 256 and `api.max-displays-total` to 1024. Caller-owned items are exempt.

Reload migrates managed displays by model ID and unique animation name. Failed mappings are logged and
retired. Check `isAlive()`. Recreate external playback sessions after commit and release service references on disable.

## Automatic conversion and reload

`/modelcore reload` reloads the current catalog when `converter.enabled` is false. With the converter enabled it
runs the same build as `/modelcore convert`, then hot-reloads the new catalog. Both commands require
`modelcore.reload`.

Configure the existing ModelCore project directory:

```yaml
converter:
  enabled: true
  project-root: "/srv/modelcore-lab"
  jobs: 2
  memory-mb: 512
  ray-steps: 900
  cache-directory: ".model-cache"
  output-directory: "generated"
  timeout-seconds: 600
  resource-pack:
    url: "https://pack.example/modelcore/ModelCore.zip"
    prompt: "ModelCore model pack"
    force: false
```

The plugin runs its embedded Java compiler on a controlled background executor. It starts no Python or other
subprocess. Add or replace models below the configured project's `models/` directory, then call
`/modelcore convert`. A production server needs neither Python, NumPy or Pillow nor a Minecraft client JAR.

The converter uses `--receipt` to stage four artifacts and `build.json`. A worker checks SHA-256, ZIP entries
and CRCs, catalog, report and protocol. The previous directory stays available until the service publishes
the new snapshot. Rebuild older output without a receipt using `/modelcore convert` with the updated compiler.

Serve the exact ZIP at `converter.resource-pack.url`. Each deployment sends its SHA-1 with a fresh UUID and
removes only the previous ModelCore request. Previews and managed displays require successful client loading.

With an empty URL or a changed manual catalog, external managers must save `resourceVersion()` when issuing
a request and call `confirmPack(player, version)` on the primary thread only after that player loaded that version.
Keep the original token through the callback. Check `packState(player)` on the primary thread before sending
virtual items. Managed versions require `LOADED`. Legacy local startup catalogs use `UNMANAGED` and assume
preinstalled resources. Thread-safe queries include `details(id)`, `resourceVersion()` and `shaderModule()`.
The last returns a verified module with its version. Legacy catalogs can lack that metadata.

`jobs` bounds parallel model compilation, `memory-mb` bounds the estimated working set and `timeout-seconds`
sets the cooperative cancellation deadline. `cache-directory` stores content-addressed results keyed by model,
dependency files, options, protocol and compiler version. Unchanged models reuse validated output.

The Python compiler remains in the repository as an independent reference and experiment runner. Production
plugin conversion, the Java CLI and automatic reload no longer invoke it. See
[Java compiler](JAVA_COMPILER_EN.md) for coverage and migration limits.

## Staging external model exports

`tools/import_external.py` is an optional build-time bridge for plugins or converters that export a Blockbench
project and a GeckoLib-compatible animation sidecar. ModelCore does not load the exporting plugin at runtime.

```powershell
python -X utf8 tools/import_external.py path/to/model.bbmodel `
  --id foxmaid --name "Fox Maid" `
  --animation-file path/to/gecko.json `
  --animation idle --animations "parallel0,parallel1" `
  --parameter ysm.head_pitch=0 --parameter ysm.is_close_eyes=0 `
  --output models
```

The command:

1. validates the catalog ID, name, model and sidecar;
2. copies the `.bbmodel`, embedded textures, reachable local PNG references and their `.mcmeta` files;
3. copies the sidecar as `<id>.animations.json` and writes `<id>.ui.json`;
4. reads the staged files through ModelCore's normal Blockbench and animation readers, builds the selected motions,
   and prints their warnings;
5. refuses to replace a different existing file unless `--force` is supplied.

Use `--animations all` to select every clip in source order within the protocol's 16-motion slot limit. The
primary animation occupies one slot, so up to 15 additional clips are selected and the remaining names are
printed. An explicit comma-separated list over the limit is rejected. Omitting `--animations` selects only the
primary clip.

`--parameter QUERY=VALUE` supplies fixed values to ModelCore's compile-time Molang evaluator, following
BetterModel's named query context at build time. A bare name becomes `query.<name>`. The values are baked into
that model variant and do not update at runtime. To represent several BetterModel-style states, invoke the
importer with different IDs and parameter sets, then let the server choose the corresponding compiled model ID.
This can recover independent channels which would otherwise be skipped because a query is missing.

This is staging and parser preflight. `pack/make_pack.py` still performs the final encoding and backend checks,
and its generated pack must still be installed and loaded by the client.

## What the service does not do

The `ModelCoreService` rendering methods operate on compiled catalog entries. They do not compile a model passed
by an external plugin. The separate administrator conversion pipeline can launch the configured offline
compiler and replace the generated artifacts before updating the catalog.

For a third-party model source such as MaidTalesCore:

1. its build or conversion tooling produces a supported `.bbmodel` and, when needed, a GeckoLib animation
   sidecar;
2. `tools/import_external.py` stages the selected files under `models/`, and ModelCore's offline pack builder
   compiles them and records the selected animations in the catalog;
3. the server ships or loads the resulting resource pack and `models.tsv`;
4. the external plugin uses this API with the compiled catalog ID.

This keeps BetterModel, CraftEngine and ModelCore optional to one another. Third-party assets retain their own
licenses and must not be redistributed as part of ModelCore's MIT-licensed resources without compatible permission.

### Dynamic Native

Use `modelsWith("vanilla_world")` to find native item models and `modelsWith("translucent_texture")`
to identify Native sprites containing partial alpha. These describe the packed assets. The server
cannot detect a player's shader-pack settings from them. The `/modelcore info <id>` command shows
playback costs and relevant settings. Catalogs with reports restrict preview navigation to `gui`
models. `openPreview` returns false for world-only models. Manual catalogs retain legacy behavior.

Models with the `native_motion` capability expose their group count and distance update budget through
`ModelCoreService.nativeMotion(id)`. `placeNative(owner, location, id, animation, scale)` creates a
`NativeDisplay` backed by non-persistent vanilla ItemDisplays. Co-moving rigid cubes share one entity,
and the scheduler updates only active groups. Updates sleep when no ready resource-pack viewer is in
range or when the distance LOD suspends them. The handle supports animation changes, pause, resume,
scaling, per-player visibility and group removal. Removing one part, reloading the catalog or disabling
the owner retires the whole group.

Dynamic Native consumes both the owner's and global quotas by physical ItemDisplay count. The compiler
diagnoses triangles, emissive or flipbook materials, hidden bones, reflections, shear and non-rigid
scaling that vanilla ItemDisplay cannot preserve. `playback()` and `place()` reject models with grouped
tracks so callers use `placeNative()`. The API does not change the backend restrictions documented in
Render backends. Mesh remains experimental, and Dynamic Native is still an experimental vanilla-item
capability.

## Verification scope

Offline checks cover the API, carrier tags, progress and input validation. A separate caller plugin
exercised service registration, playback, visibility, cleanup, reload, owner disable and pack delivery
with one client on Purpur 26.3. See [client and server results](compiler/JAVA7.md). Upstream Paper,
Folia, live CraftEngine virtual displays and multiplayer performance remain unverified.
