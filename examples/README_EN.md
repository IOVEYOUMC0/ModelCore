# ModelCore examples

[简体中文](README.md) · [Documentation](../docs/en/README.md) · [Plugin API](../docs/en/plugin-api.md)

The repository root is the default project. The [four blueprints](../blueprints/wayfarers/) each have a matching sidecar. See [Getting started](../docs/en/getting-started.md) for the build.

| ID | Model options | Use |
| --- | --- | --- |
| `post_fox` | [Post Fox](../blueprints/wayfarers/post_fox.ui.json) | Preview and walking |
| `brass_skiff` | [Brass Skiff](../blueprints/wayfarers/brass_skiff.ui.json) | Cruise animation |
| `tide_coffer` | [Tide Coffer](../blueprints/wayfarers/tide_coffer.ui.json) | Non-looping opening and closing |
| `trail_rover` | [Trail Rover](../blueprints/wayfarers/trail_rover.ui.json) | [Complex model](rover/README_EN.md), emissive image, doors and wheels |

## Scenes and tools

| Type | Resource or code | Start here |
| --- | --- | --- |
| Menu inspector | [SceneInspector](integration/SceneInspector.java) · [SceneControls](integration/SceneControls.java) | [Select components and manage private views](../docs/en/scene-inspector.md) |
| Driving | [Standalone Paper project](trail-rover-plugin/) | [Use the default rover](rover/README_EN.md) |
| Standalone machine | [Workshop](machine-plugin/) · [Integration](machine-plugin/src/main/java/example/workshop/Integration.java) | [Register assets](../docs/en/plugin-resources.md) · [Multiple views](../docs/en/preview-controls.md) |
| Two-model scene | [paired.json](tutorial/scenes/paired.json) | [Edit and export from Blockbench](../docs/en/scene-editor.md) |
| Block wall | [Generate geometry](tutorial/BlockGallery.java) · [Optional CE reader](runtime-extension/CraftEngineCells.java) | [Texture references and face culling](../docs/en/block-structures.md) |
| Press and kitchen | [Blueprints](tutorial/) · [Timeline](integration/SceneLesson.java) · [Plugin](integration/SceneExample.java) | [Playback, projection and build checks](../docs/en/scene-tutorial.md) |
| Single-window experiment | [Gears, press and door](../tools/experiments/ponder/classroom.yml) | [Build and verify separately](../tools/experiments/ponder/README_EN.md) on 26.3 QA |
| Shared motion | [Two humanoid rigs](retargeting/) | [Retargeting and constraints](../docs/en/scene-motion.md) |
| Roles and assets | [Role project](roles/) · [Blockbench plugin](../tools/blockbench/modelcore_scene.js) | [CLI, variants, cache and editor](../docs/en/scene-assets.md) |
| Entity binding | [Actor](actor/) · [Consumer](integration/ManagedActor.java) | [Animation runtime](../docs/en/animation-runtime.md) |

## Standalone projects

- [Three dials](sync/README_EN.md) covers different clip lengths, reverse, rate changes, joining, detaching, scrubbing and distance.
- [Rotor locator](runtime-extension/README_EN.md) covers items and child models, interruption, viewer looks, springs and optional CraftEngine furniture.
- [Native lamps](native-light/README_EN.md) compares light floors 0, 7 and 15 and mixes bright and ordinary faces in one display.
- [Pilot](../docs/en/runtime.md) demonstrates geometry LOD. [Signal](../docs/en/animation-config.md) demonstrates a layered state machine.
- `:modelcore-api:compileIntegrationExamples` compiles the [consumer code](integration/) against the packaged API JAR.

Each project has a separate catalog. Point `--project` at the chosen directory and `--output` at a new empty directory. To run multiple examples together, combine nonconflicting catalog entries before rebuilding.
