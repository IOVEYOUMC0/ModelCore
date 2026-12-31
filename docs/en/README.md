# ModelCore documentation

[简体中文](../zh-CN/README.md) · [Project home](../../README_EN.md)

## Getting started

- [Build a machine plugin](plugin-resources.md) with your own resources, a private menu and a world display.
- [Preview the postal fox on a test server](getting-started.md). Build the plugin and resource pack, open the studio, place a model and clear it.
- [Choose a version](compatibility.md). Match Java and the server build to a pack target and check which clients have been tested.
- [Commands and permissions](commands.md). Use `/mcore`, manage packs and check permissions for players and the console.

## Configuration and models

- [Configure the server](configuration.md). Set up conversion, caches, reloads, translations and pack confirmation.
- [Feature switches](modules.md). Apply module changes, check registrations and plan CE restarts.
- [Import models and animations](models.md). Produce two outputs from one blueprint and handle textures, clips, attachments and one-sided decorations.
- [Run the Pilot example](runtime.md). Select clips, switch geometry by distance, turn the head and follow a hand locator.
- [Configure Signal](animation-config.md) with layers, variables, transitions and markers.
- [Use the runtime API](animation-runtime.md) for mixing, event locators and [mob bindings](entity-bindings.md). See the [two-line test and performance report](reports/actor-2026-12-29.md).
- [Choose a backend](rendering.md). Compare Ray, Native and Mesh or [fix a box under shaders](rendering.md#shader-box).
- [Build a model tooltip](templates.md). Combine a background, a model and foreground images in YAML and show the card through a plugin.

## Plugin development

- [Plugin API](plugin-api.md). Get the service, query models, open previews, create items and sample bones.
- [Model roles and named parameters](model-roles.md). Apply directory defaults, check large catalogs and control three characters and a machine through the same API.
- [Part interactions](part-interaction.md). Follow moving bones and check permissions, reach and occlusion.
- [Chest menu previews](menu-preview.md). Add a skin selector, try-on controls and static thumbnails to your own menu.
- [Runtime extensions](runtime-extensions.md) covers [synchronized dials](../../examples/sync/README_EN.md), bones, attachments, viewer appearance, springs and optional CE furniture.
- [World displays](world-displays.md). Bind an entity, play clips, switch representations per viewer and retire the display.
- [Dialog studio](dialog.md). Learn how icons, clicks, hover text and camera controls work.
- [CraftEngine stubs](../../plugin/stubs/README_EN.md). Check where the optional dependency enters compilation and tests.

## Scenes and examples

- [Component effects and viewer budgets](scene-components.md) covers API capabilities, limits, attribution and timings.
- [Rover inspector](scene-inspector.md) uses the [default complex model](../../examples/rover/README_EN.md) for a component tree, doors and separate selections.
- [Press and kitchen lessons](scene-tutorial.md) cover timelines, parameters, projection and read-only build checks.
- [Live lesson captions](../../tools/experiments/ponder/README_EN.md) demonstrate annotations, translation and placeholders in a separate QA build.
- [Playback and panels](preview-controls.md) explains how clocks, selections, cameras and materials fit together.
- [Scene editor](scene-editor.md) takes two models from Blockbench through validation into a chest menu.
- [Block structures](block-structures.md) explains how to reference vanilla and CraftEngine textures and cull opaque internal faces.
- [Retargeting, constraints and driving](scene-motion.md) explains the animation applications and verification limits.
- [Variants, CLI, cache and distant impostors](scene-assets.md) includes the offline Blockbench tool.

## Development and testing

- [Build and test](building.md). Use Gradle, the CLI, [pack formats](building.md#targets), import manifests, caches and regression commands.
- [Folia scheduling and verification](folia-scheduling.md). Build the test plugin, inspect owner boundaries and reproduce cross-region delivery on an isolated server.
- [Shared QA server](qa.md). Deploy a pack, connect two viewers, switch versions and reset only the world.
- [Vanilla client bench](../../tools/client/README_EN.md). Run scenes, capture frames, measure performance and diagnose failures.
- [Performance](performance.md). Compare frame times, server costs, network traffic and resource sizes.
- [Ray optimization and off-screen results](ray-patch.md). Compare texture reads and pixels by pass and reproduce the measurements.
- [Experiments from 2026-12-27](research.md). Review selected shader captures, pose and viewer-scan results.

### Compiler history

Revision numbers identify the compiler. Each report retains the artifacts and conditions of its own run.

- [Revision 6 · Off-screen pixels, JFR and external models](reports/compiler-rev-06.md)
- [Revision 7 · Native animation, shader packs and reloads](reports/compiler-rev-07.md)
- [Revision 8 · One hundred models, interpolation and display lifetimes](reports/compiler-rev-08.md)
