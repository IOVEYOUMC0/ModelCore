# ModelCore

[简体中文](README.md) · [Documentation](docs/en/README.md) · [First run](docs/en/getting-started.md) · [Changelog](CHANGELOG_EN.md)

ModelCore is a Minecraft model engine for Paper servers. It compiles Blockbench, Bedrock and GeckoLib models into resource packs. Players can inspect animated models in menus and item tooltips or watch models follow entities in the world. They need a matching vanilla client and resource pack.

Server owners can use [YAML templates](docs/en/templates.md) to layer images, set a camera angle and select a clip. Plugin developers can use the [Java API](docs/en/plugin-api.md) to create displays, control bones, blend tracks and manage entity bindings. Both use the same compiled assets.

## Try the four models

Follow [First run](docs/en/getting-started.md) to build and install the **26.3 mixed pack**. Run each command on a test server and close the current preview before starting another.

| Model | In-game command | What to check |
|---|---|---|
| [Post fox](blueprints/wayfarers/post_fox.bbmodel) | `/modelcore preview dialog post_fox walk` | Rotate the view while the fox walks |
| [Brass skiff](blueprints/wayfarers/brass_skiff.bbmodel) | `/modelcore preview chest brass_skiff cruise` | Watch the propellers in the chest preview |
| [Tide coffer](blueprints/wayfarers/tide_coffer.bbmodel) | `/modelcore world place tide_coffer reveal` | Watch the lid and relic, then run `/modelcore world clear` |
| [Trail rover](blueprints/wayfarers/trail_rover.bbmodel) | `/modelcore preview chest trail_rover door_left` | Watch the driver door, then try the [component inspector](docs/en/scene-inspector.md) or [driving demo](docs/en/scene-motion.md) |

Each model comes with a [matching configuration file](examples/README_EN.md). Use the base ID in menus. After a [full deployment](docs/en/configuration.md), use a separate ID such as `post_fox.native` for Native motion in the world. World previews require `modelcore.world`.

Use `/mcore` as a short alias. On the [shared test server](docs/en/qa.md), run `/mcore admin paths` to locate project and output files and `/mcore admin status rendering` to inspect the active renderer. With conversion enabled, use `/mcore pack check` for a trial build.

## Choose a deployment

- **Menus, tooltips and world displays**. Build the default plugin with JDK 25 and use Paper or Purpur 26.3 with a matching client. Ray requires core shaders.
- **Shader packs or other target releases**. Check [compatibility](docs/en/compatibility.md) and [Native export](docs/en/building.md#targets). Native world models work without core shaders. Verify the chosen shader pack on the client.
- **Folia**. Use the [separate experimental build](docs/en/folia-scheduling.md) for testing. The regular plugin does not declare Folia support.

## Guides

| Goal | Start here |
|---|---|
| Build a machine plugin | [Standalone Workshop project](docs/en/plugin-resources.md) · [Playback, panels and highlights](docs/en/preview-controls.md) |
| Create a tutorial | [Press and kitchen](docs/en/scene-tutorial.md) · [Blockbench timeline](docs/en/scene-editor.md) · [Vanilla and CraftEngine block structures](docs/en/block-structures.md) |
| Explore live annotations | [26.3 teaching experiment](tools/experiments/ponder/README_EN.md) with tracking lines, translations and live text. Requires a separate build. |
| Publish a model | [Import and animation](docs/en/models.md) · [Configuration and pack delivery](docs/en/configuration.md) · [Commands and permissions](docs/en/commands.md) |
| Display a model in the world | [Backends and shader issues](docs/en/rendering.md) · [Attachments](docs/en/world-displays.md) · [Entity bindings](docs/en/entity-bindings.md) |
| Synchronize multiple world models | [Multi-model animation sync in the plugin API](docs/en/plugin-api.md#multi-model-animation-sync) · [Public examples](examples/integration/AnimationSyncExamples.java) |
| Mount items and models, mix poses or integrate furniture | [Runtime extensions](docs/en/runtime-extensions.md) · [Rotor](examples/runtime-extension/README_EN.md) · [Dials](examples/sync/README_EN.md) |
| Control modules or set up emissive textures | [Switches and reloads](docs/en/modules.md) · [Three lamps](examples/native-light/README_EN.md) |
| Control motion and detail | [Selection, LOD and bones](docs/en/runtime.md) · [State machines and events](docs/en/animation-config.md) · [Mixing tracks](docs/en/animation-runtime.md) |
| Verify changes and performance | [Build and test](docs/en/building.md) · [Measurements](docs/en/performance.md) · [Runtime validation](docs/en/reports/actor-2026-12-29.md) |

## Development and feedback

ModelCore is experimental. For rendering issues, include the server and client versions, GPU, graphics API, backend, resource pack, shader settings and a minimal model you can share. Issues and pull requests are welcome.

## Credits and references

Copyright (c) 2026 HuiDu_OwO · [MIT license](LICENSE)

Thanks to [ChengZhiMeow (橙汁喵)](https://github.com/ChengZhiMeow) for work on the renderer architecture, performance optimization, shader compatibility and testing.

These MIT-licensed projects informed research into display contexts, raster proxy geometry, carrier reconstruction and alternative lighting paths. ModelCore uses its own data format and shader architecture.

[Godlander/objmc](https://github.com/Godlander/objmc) · [JagerMeistars/obj-cubed](https://github.com/JagerMeistars/obj-cubed) · [JNNGL/vanilla-shaders](https://github.com/JNNGL/vanilla-shaders) · [DartCat25/CEM-S](https://github.com/DartCat25/CEM-S)
