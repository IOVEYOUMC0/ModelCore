# ModelCore changelog

[简体中文](CHANGELOG.md) · [Project home](README_EN.md) · [Documentation](docs/en/README.md)

## Unreleased

### Server owners and model authors

- The default project includes the [skiff, fox, coffer and rover](examples/README_EN.md), each with its own export settings. Older samples remain available as test fixtures. Existing custom projects can keep their directories.
- [Blueprints and resource projects](docs/en/models.md) support clip filters, geometry LOD, component selection and [Native emissive textures](docs/en/models.md#native-light). [Templates](docs/en/templates.md) combine images, models and text.
- [Module switches](docs/en/modules.md) release commands, services, listeners and instances. Changing registered CraftEngine behavior requires a server restart. Use the [command guide](docs/en/commands.md) to check paths, resources and visibility.
- [World displays](docs/en/world-displays.md) support per-viewer representations, budgets, entity bindings and diagnostics. Check [versions and shader compatibility](docs/en/compatibility.md) before deployment.

### Plugin developers

- [API 2 revision 6](docs/en/plugin-api.md) adds feature negotiation, [plugin resource registration](docs/en/plugin-resources.md), read-only menus and scene controls. Consumer examples compile against the packaged API.
- [Animation groups](docs/en/plugin-api.md#multi-model-animation-sync) accept time, progress, distance and custom drivers. They handle rate changes, reverse motion, phase offsets, batch binding and late joins. Inspect precision and limits for each backend.
- [Runtime extensions](docs/en/runtime-extensions.md) cover bone sampling, locators, attachments, channel mixing, personal appearances and springs. Both the CraftEngine model provider and its furniture element are optional.
- [Lessons](docs/en/scene-tutorial.md) and the [Blockbench editor](docs/en/scene-editor.md) support timelines, cameras and target projection. [Block structures](docs/en/block-structures.md) reference vanilla textures, cull adjacent solid faces and can read custom blocks through an optional adapter.

### Verification and experiments

- [Separate builds](docs/en/building.md) produce Java 25 and Java 21 artifacts. The [Folia test build](docs/en/folia-scheduling.md) covered two regions and reconnection on 26.3-31. The release plugin still does not support Folia.
- The 26.3 [Mesh client trials](docs/en/rendering.md) produced a blank view on both OpenGL and Vulkan. All four models pass strict Java/Python comparison. The rover retains [21 edge cases](examples/rover/README_EN.md) against source geometry.
- [Live lesson captions](tools/experiments/ponder/README_EN.md) demonstrate tracking lines, bilingual layout, dynamic numbers and optional PlaceholderAPI in a separate 26.3 test build. The production plugin does not load the experiment.

## Foundation

- Ray, experimental Mesh and vanilla Native share a Java compiler, Composer and CLI for pack generation and validation. Python remains the reference encoder.
- V5 tracks support rigid meshes, attachments, discontinuous keys and flipbooks. Shared endpoints, rigid subtree folding and build caches reduce repeated work.
- The Paper plugin delivers packs and displays models in menus, on items and in the world. Native export targets several versions. Packet displays can share data and unchanged reloads can preserve previews.
