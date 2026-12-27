<div align="right">

[简体中文](README.md) | [English](README_EN.md)

</div>

# ModelCore

A model compiler, resource-pack toolchain and Paper/Purpur runtime for vanilla Minecraft clients. ModelCore parses Blockbench, Bedrock and GeckoLib models and animations into a validated intermediate representation, then emits resource-pack data for the Ray, Mesh or Native backend.

The compiler preserves geometry, bone poses, animation time, material and texture semantics. The Java compiler handles production builds, caches, budgets and cancellation cleanup. Python remains a reference compiler and differential-testing baseline. Shader Composer integrates the renderer into client core shaders. The Paper plugin loads catalogs, publishes packs, provides Dialog previews and manages wardrobe and Native display lifecycles.

Ray targets GPU ray intersection and complex animation. Mesh is an experimental static-geometry raster path. Native uses ordinary ItemDisplays for world models that must remain independent of the ModelCore core shaders. The backends share model parsing, textures and compilation caches while retaining explicit capability diagnostics.

> This project is still experimental. Some features and third-party compatibility paths have not yet been fully verified.

## Features

### Runtime and previews

- Native Dialogs carry a fixed large-model studio, animation actions, a camera toolbar and settings interfaces.
- Custom bitmap, space and control fonts provide transparent hit regions, pixel spacing, hover hints and visible pixel icons.
- Model sprite objects placed in text layout route ordinary interface draws through the ModelCore shader module.
- Four visible font icons directly control turn left, turn right, zoom out and zoom in. Each click commits immediately and retains the client pointer.
- The studio keeps one large fixed model canvas without a long ruler list, repeated thumbnail models or a confirmation-based number slider.
- Wrapped yaw and zoom phases let repeated clicks cross both ends and complete a full 360-degree inspection.

### Model Rendering

- Real-time 3D model previews inside GUIs.
- World-space model rendering.
- Rendering in held items, inventories, and display entities.
- Player model and outfit previews.
- Model rotation, zoom, and camera controls.
- World-space depth occlusion, lighting, fog, and glow outlines.
- Per-model directional, ambient, or emissive lighting policies.
- Independent rotation, translation, and scale overrides for world item display contexts.
- A static Mesh backend with explicit descriptors that submits rest-pose models through ordinary rasterized geometry.
- A Native backend that exports ordinary Minecraft cuboids and optionally animates groups of rigid parts using ItemDisplays.

### Models and Animation

- Blockbench 4/5 model format support.
- Bedrock and GeckoLib model and animation format support.
- Partial Molang expression support.
- GPU skeletal animation with continuous interpolation.
- Bone visibility animation.
- Dynamic animation state and playback parameter control.
- Compile-time Molang parameter variants and logical playback progress for entity-backed or packet-driven displays.
- Independent clocks, speed, and cycle phase for geometry animation and texture flipbooks.
- Adaptive animation sampling and data texture encoding.

### Compilation and runtime performance

- Real-time GPU ray casting.
- BVH hierarchical bounding volume spatial indexing.
- Compact model and animation data encoding.
- Decoupling of rendering logic from model resources.
- Shared rendering core across multiple model instances.
- A versioned Bukkit `ServicesManager` API for catalog queries, previews, animated carrier items, and managed world displays.
- An optional background conversion coordinator that builds, validates, publishes and hot-reloads artifacts for `/modelcore reload` or `/modelcore convert`.

### Shader Composer

An independent shader composition tool designed to reduce conflicts between core shader resources.

- Structured GLSL parsing and code injection.
- Shader interface and symbol conflict detection.
- Automatic allocation of available interpolation channels.
- Repeated injection detection.
- Compile validation, diagnostics, and rollback.
- Standalone use, automatic injection, and manual integration.

### CraftEngine Integration

Optional resource-pack workflow integration for CraftEngine.

Through CraftEngine's public APIs, ModelCore shaders and model resources can be integrated into the resource-pack build workflow.

CraftEngine is not required by the project.

## How It Works

ModelCore does not depend on client mods. Ray and Mesh use resource-pack shaders. Native uses ordinary items and ItemDisplays. A Paper/Purpur server plugin can create Dialog content and respond to native control events.

A Dialog viewing session combines four parts:

1. **Interface carrier.** Native Dialogs provide a fixed model canvas, a toolbar, buttons and hover descriptions entirely inside the client interface.
2. **Font and text entry.** Custom fonts provide fixed advances, transparent hit glyphs and visible pixel icons. Model sprites placed in the text layout cause ordinary interface draws to enter the ModelCore shader module.
3. **Model data.** The offline compiler stores geometry, skeleton, animation, material and index data in textures. The client needs no display entity per bone and receives no per-frame pose stream.
4. **Real-time rendering and reconstructed interaction.** GLSL evaluates the current animation, time, interface marker and camera parameters. The server immediately updates yaw and zoom from a selected studio icon.

```mermaid
flowchart TD
    A[Model Assets] --> B[Model Compiler]
    B --> C[Data Textures]
    C --> D[GLSL Model Renderer]
    E[Vanilla Dialog] --> F[Custom Font and Text Layout]
    F --> D
    F --> G[Clickable Font Icons and Hover Hints]
    G --> H[Server Camera State]
    H --> E
    D --> I[360-degree Model View]
    C --> J[World, Item and Display Rendering]
```

ModelCore does not receive arbitrary continuous mouse coordinates. Dialog hover hints remain client-side and never send pointer position to the server. The studio maps four clickable pixel icons into discrete camera and zoom states. Wrapping those states supplies a full 360-degree inspection.

## Compatibility

| Environment | Status |
| --- | --- |
| Minecraft 26.3 vanilla client | Supported |
| Paper / Purpur 26.3 Dialog API | Server-side interaction carrier |
| Vanilla OpenGL renderer | Verified |
| Vanilla Vulkan renderer | Verified |
| CraftEngine | Optional integration; real-server verification pending |
| Third-party core shader packs | Partially supported through Shader Composer |
| Sodium | Not yet verified |
| Iris / third-party shader packs | Native tested with eight packs. Ray and Mesh depend on ModelCore core programs |

> Shadow and translucency settings vary by pack. See the [client comparisons](docs/compiler/JAVA7.md).
>
> Shader Composer resolves conflicts between resource-pack core shaders. It does not provide compatibility with third-party shader packs.

ModelCore extends Minecraft core shaders. Resource packs that modify the same shaders require composition through Shader Composer or manual integration.

Automatic composition is not guaranteed for every third-party shader.

## Performance

ModelCore uses GPU spatial indexing, animation interpolation, track trimming and compact data encoding to reduce the rendering and storage cost of complex models. Reports distinguish compiler time, pack size, server MSPT, network packets and client frame time. Estimates do not replace measurements.

Actual performance depends on:

- Model geometry complexity.
- Skeleton and animation complexity.
- Screen-space coverage of the model.
- Number of visible models.
- GPU architecture and rendering backend.

See the project verification documentation for test environments, performance measurements, and known limitations.

## Limitations

- Only the specified Minecraft client version is currently supported.
- Compatibility with every third-party core shader and shader pack is not guaranteed.
- Some advanced animation features are not yet implemented.
- The experimental `mesh` backend accepts static world item models on devices with eight-lane subgroup support. Without the extension Mesh carriers are not drawn. Java GUI navigation uses models with the `gui` capability.
- Native accepts 26.3 cuboid Euler rotations. Set `native_motion: true` for experimental rigid groups. Triangles, shear, flipbooks, emissive materials and dynamic scaling are rejected.
- The lightmap alpha data side channel is an experimental build option disabled by default and still requires OpenGL and Vulkan client validation.
- New models and animations still require rebuilding and loading the resource pack.
- Production conversion and `/modelcore convert` use the embedded Java compiler. Python, NumPy, Pillow and a client JAR are no longer required. Python remains a reference compiler and differential-testing baseline; see [Java compiler](docs/JAVA_COMPILER.md) for current coverage.
- Runtime parameters are limited by the data channels exposed by the vanilla client.
- The server cannot obtain arbitrary continuous pointer coordinates. Hover hints remain client-side. Interaction state is reconstructed from studio icon hits.
- Low-end GPUs and additional hardware configurations still require further testing.

## Roadmap

- [ ] Expand real-server environment testing.
- [ ] Extend Minecraft version compatibility.
- [ ] Improve third-party shader and shader-pack compatibility.
- [ ] Optimize the ordinary text and item rendering paths.
- [ ] Improve runtime animation control.
- [ ] Provide a stable developer API.
- [ ] Improve model compilation tools and developer documentation.

## Documentation

Project documentation covers:

- Model data format
- Rendering parameter protocol
- World-space rendering
- Shader integration specification
- CraftEngine integration
- Verification and performance test records
- [New model options](MODEL_OPTIONS_EN.md)
- [Render backends and Iris support boundaries](docs/RENDER_BACKENDS.md)
- [Backend measurements](docs/PERFORMANCE.md)
- [External plugin API](docs/PLUGIN_API_EN.md)
- [Java compiler, CLI and migration limits](docs/JAVA_COMPILER_EN.md)
- [Commands and plugin modules](docs/COMMANDS_EN.md)
- [Dialog interaction and font rendering model](docs/INTERACTION_MODEL_EN.md)

## Contributing

Issues, pull requests, compatibility reports, and performance test results are welcome.

When reporting a rendering issue, please include the Minecraft version, GPU model, rendering backend, resource-pack configuration, and a reproducible model resource whenever possible.

## Technical References

The following projects informed the display-context, raster proxy geometry, carrier recovery, and lighting side-channel work in this branch:

- [Godlander/objmc](https://github.com/Godlander/objmc)
- [JagerMeistars/obj-cubed](https://github.com/JagerMeistars/obj-cubed)
- [JNNGL/vanilla-shaders](https://github.com/JNNGL/vanilla-shaders)
- [DartCat25/CEM-S](https://github.com/DartCat25/CEM-S)

All four projects use the MIT License. ModelCore retains an independent data format and shader architecture.

## Contributors

Special thanks to [ChengZhiMeow](https://github.com/ChengZhiMeow) for contributing to the renderer architecture, optimization, shader compatibility, and testing.
