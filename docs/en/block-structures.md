# Display structures with block textures

[中文](../zh-CN/block-structures.md) · [Scenes](scene-tutorial.md) · [Build targets](building.md#targets)

Static Native models can reference sprites such as `minecraft:block/stone_bricks` in the player's loaded pack stack. A texture replacement in that stack changes the wall as well. Export needs no client files and copies no vanilla PNGs. Use the resulting item model for world displays and regular inventory slots. The large Ray preview uses a separate data texture.

## Run the wall example

Run from the repository root with JDK 25. Start with a new directory. The example uses `CREATE_NEW` to protect existing files. On Linux or macOS use `./gradlew` and a colon as the Java classpath separator.

```powershell
.\gradlew.bat :modelcore-api:jar :modelcore-cli:jar
$api = 'api/build/libs/ModelCore-API.jar'
$cli = 'cli/build/libs/ModelCore-CLI.jar'
javac -proc:none -encoding UTF-8 -cp $api -d build/block-demo/classes examples/tutorial/BlockGallery.java
java -cp "build/block-demo/classes;$api" BlockGallery build/block-demo/project
java -jar $cli build --project build/block-demo/project --profile native-only --target 26.3 --output build/block-demo/pack
java -jar $cli check --target 26.3 --output build/block-demo/pack
```

[BlockGallery.java](../../examples/tutorial/BlockGallery.java) creates `blueprints/blocks/garden_wall.geo.json` and `garden_wall.ui.json`. Place the `blocks` folder under your project's `blueprints/`, rebuild and load the matching pack. Check `/mcore catalog info garden_wall`. A plugin can use [ModelCoreService](plugin-api.md) on the thread that owns the location. Store the handle for cleanup.

```java
ModelDisplay wall = api.display(owner, location, "garden_wall",
    ModelDisplay.Renderer.NATIVE, DisplayAnimation.paused(0, 0), 1);
var icon = api.createItem("garden_wall", DisplayAnimation.paused(0, 0), location.getWorld());
// On close or disable
wall.close();
```

## Geometry and materials

- Populate `BlockStructure.Builder` or call `BlockStructure.read(input, tiles, cell -> BlockStructure.STATIC)` for raw or gzipped Java structure NBT. The reader closes the stream. An optional fourth argument selects the zero-based palette. Limits are 65,536 cells, 512 per axis and 8 MiB decompressed. No block entity, command or fluid logic runs.
- Declare a `Tile` for every non-air ID. Choose `Layer.OPAQUE` for solid cubes and `TRANSPARENT` for glass or cutouts. An unmapped ID defaults to a diagnostic solid. Check `compile().warnings()` before export. Compilation is cached per immutable template. Both internal faces disappear only between opaque neighbours with the same movement bone and selection group. Transparent, independently moving and separately selectable boundaries remain. The example wall has 15 cells and goes from 90 faces to 62.
- `nativeGeometry(id, 16, resolver)` calls `resolver(state, face)` only for retained faces. Choose by state and direction, such as `minecraft:block/oak_log_top` for the ends of a vertical log. The exporter writes each face's `material_instance`. Set `{"backend":"native","native_block_textures":true}` in the sidecar. Use at most 256 distinct `namespace:block/path` names per model without `textures/` or an extension. See `native_block_textures` in `models-report.json` for dependencies.
- Use explicit full-cube faces. Stair shapes, connected fences, biome tint, water overlays, block entities and arbitrary state models need separate authoring. This mode excludes source PNGs, animation sidecars, attachments, material overrides, thumbnails, additional culling and LOD. The original `geometry(...)` API still supports your own atlas.

## Optional CraftEngine blocks

Load [CraftEngineCells](../../examples/runtime-extension/CraftEngineCells.java) only when CraftEngine is enabled. Check that the chunk is loaded and call `read` on the block's owning thread. It returns the registered ID and properties or an empty optional. Pass only immutable state to the builder. Map the state to the actual sprite defined by the pack. The ID does not guarantee a matching sprite name.

1. The [example block](../../examples/runtime-extension/blocks/resources/modelcore_inlay/configuration/blocks.yml) uses `demo:inlay` and `demo:block/inlay`. In a test setup copy `examples/runtime-extension/blocks/resources/modelcore_inlay` under CraftEngine's `resources/`. Check note block state reservations for conflicts first.
2. Run `java -cp "build/block-demo/classes;$api" BlockGallery build/block-demo/project demo:block/inlay`. Rebuild the same project into a fresh output directory. This adds `custom_wall`. Keep both blueprints and supply the item models and textures through the [CE workflow](configuration.md) or a matching pack stack.
3. On the 26.3 test server the placed CE block matched the centre of the wall. Both walls also appeared in ordinary item slots. This example uses `cube_all`. Custom CE meshes need explicit conversion. Offline checks validate references and models. Only a real client with the required resources can verify texture availability. External pack managers should call `confirmPack` only after a successful receipt for the matching deployment.
