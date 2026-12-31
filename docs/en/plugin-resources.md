# Build your first machine plugin

[简体中文](../zh-CN/plugin-resources.md) · [API](plugin-api.md) · [Standalone project](../../examples/machine-plugin)

Use JDK 25 in the repository root. The default local Maven repository is `build/local-maven`. To change it pass `-PmodelCoreRepository=<absolute-path>` to both commands.

```powershell
.\gradlew.bat :modelcore-plugin:jar :modelcore-composer:publishLibraryPublicationToQaRepository :modelcore-api:publishLibraryPublicationToQaRepository
.\gradlew.bat -p examples/machine-plugin jar
```

Install `plugin/build/libs/ModelCore.jar` and `examples/machine-plugin/build/libs/Workshop.jar` on Paper 26.3. The example uses `compileOnly` with `lab.modelcore:modelcore-api:2.6.0` and Paper API. Maven resolves the public Composer dependency. Only the engine supplies the API at runtime. The default descriptor uses `depend: [ModelCore]`. Add `-Poptional` to the second command for a soft dependency. Without ModelCore the command explains the missing dependency until restart. Use the [version probe](plugin-api.md) for early 2.x servers.

Enable `converter.enabled`, `modules.api`, `modules.preview` and `modules.world-displays` in ModelCore's `config.yml`. Choose 26.3 and `mixed` in `settings/pack.yml`. Set `converter.resource-pack.url` to the HTTP(S) location serving the generated pack. A server supporting query parameters can use `?sha1={sha1}` for versioning. With a blank URL the merged pack provider must call `confirmPack` using the version actually loaded. Grant the test player `modelcore.preview` and `workshop.use`.

## Register and publish

Register on enable. The example [integration](../../examples/machine-plugin/src/main/java/example/workshop/Integration.java) also accepts `plugins/Workshop/extra/models/` as the optional `local` namespace.

```java
var api = getServer().getServicesManager().load(ModelCoreService.class);
if (api == null || api.apiVersion() != 2 || api.apiRevision() < 6
        || !api.features().contains(ModelCoreService.Feature.PLUGIN_RESOURCES)) return;
var source = api.registerResources(this, ModelResources.Source.jar("workshop", "modelcore", "1"));
source.requestBuild();
```

Put a `.bbmodel` or matching `.geo.json`, `.png`, `.animation.json` and `.ui.json` files in `src/main/resources/modelcore/models/`. Directory roots are relative to the owner's data folder. JAR roots are relative to the archive. Each key combines the namespace with the file stem. Existing plain IDs still work. Use `requires("other")` for dependencies and reference [variants](scene-assets.md) in a root `model-resources.json`. An explicit models table replaces automatic discovery for its source. Read published UTF-8 text with `document("scenes/press.json")`. Documents never run scripts.

Identical registrations by one owner return the same handle. A collision requires an explicit `replacing()` takeover. Registration starts pending. One `requestBuild()` collects all sources. Operators can use `/mcore pack build` instead. On failure check `state().diagnostic()`. The last good pack remains available. Request a new build after editing files. Closing a handle withdraws dependent resources immediately. Rebuild to update the ZIP. Original sources stay in place.

## Open a menu and place a machine

Use `/machine status`. The server may reach `PUBLISHED` while a player is still loading the pack. `menuAvailability` distinguishes disabled modules, offline viewers, denied access, missing models, pending packs and unsupported backends. Opening checks access again for every card.

- `/machine menu` creates a private six-row chest. The bottom row selects the gear or case, controls playback, rotates, zooms, toggles the light and closes. Select a part again to clear its highlight.
- `/machine world` places a display in front of you. `/machine attach` follows you. Use `pause`, `resume`, `pose` and `light` to control the world display. `/machine stop` releases it and leaves its host alive.
- Mutate resources, menus and displays on the Paper main thread. The factory must create a fresh private 54-slot chest with `render.title()`. The adapter drains up to 32 ordered button presses on the next tick. Close takes priority. Backpacks default to locked. `LOCAL_ONLY` permits local moves. `ReadOnlyMenu` survives a successful refresh even if the inventory changes. For a self-managed menu keep the new handle returned by `MenuPreview.update`.
- Release handles on quit and disable. After publication check `isOpen()` and `isAlive()` and recreate retired sessions against the new catalog. Closing twice is safe.
