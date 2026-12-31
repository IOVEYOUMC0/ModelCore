# Rover component inspector

[简体中文](../zh-CN/scene-inspector.md) · [Source](../../examples/integration/SceneInspector.java) · [Chest previews](menu-preview.md) · [Part interaction](part-interaction.md)

This read-only Paper example uses the [trail rover](../../blueprints/wayfarers/trail_rover.bbmodel) and [component groups and viewports](../../blueprints/wayfarers/trail_rover.ui.json) in the default project. The `trail_rover` Ray portrait draws the model, component effects and animated arrow. Run the following from the repository root with JDK 25.

```powershell
.\gradlew.bat :modelcore-api:sceneInspectorJar :modelcore-plugin:jar :modelcore-cli:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project . --output build/inspector-pack
```

Install `api/build/examples/SceneInspector.jar` alongside matching ModelCore on the test server and [deploy the complete build](configuration.md) from `build/inspector-pack`. Enable API, preview and component selection, then confirm that the client loaded the matching 26.3 mixed pack. Older catalogs without `fit` use the ordinary portrait. Focus, rotation and arrow controls prompt a rebuild. Other plugins can define their own [named viewports and styles](menu-preview.md).

- Grant `sceneinspector.use` and `modelcore.preview`. Try `/inspectrover door` for the driver door and `/inspectrover wheels` on another client. Other presets are `interior` and `all`.
- The portrait uses the left five columns. The first two rows on the right show eight tree nodes with stable keys and paths. Click an exact node or use the four group buttons in row three. Row four changes pages, cycles the tag filter and restores the original view. Row five selects tint, dim, isolate and outline.
- Use `/inspectrover door inset` for a colored background, inset clipping and a downward offset. Press 44 once for the three-pixel orange outline. Combined effects and arrows switch to their own viewports.

| Slot (zero-based) | Action |
| --- | --- |
| 35 | Restore yaw 292.5°, pitch 20°, original zoom and the closed door. Clear focus, spin, arrows and highlights. |
| 41–44 | Tint, dim others, isolate or outline. Press 44 again to toggle a two-pixel cyan outline combined with tint and dimming. |
| 45–47 | Turn left, turn right or change zoom. |
| 48–49 | 48 cycles `door_left` through 0%, 50%, 100% and playback. 49 temporarily moves the selection to the right. |
| 50 | Focus the selection or return to the whole model. A full transition takes seven steps two ticks apart and retains manual camera changes. Isolate with 43 before focusing, or focus alone after restoring with 35. |
| 51 | Toggle continuous rotation. Hover to inspect actual style, limitations and LOD. Menu geometry is fixed. A world hit also reports the LOD at click time. |
| 52–53 | 52 toggles the foreground `Locator Arrow`. 53 closes the menu. |

The arrow follows the animated pivot of the lowest-index visible geometry bone in the selection, including during rotation. It leaves preview slots free. A multi-bone selection has one marker. Empty nodes have no geometry to mark. Pivots may lie outside the mesh and the viewport can clip the arrow. For a visual check, pause the door at 50%, then toggle combined outlines, the arrow, playback and spin. Move the pointer away to exclude tooltip overlap.

An owner can call `SceneInspector.bind(host, display, regions)` on the Paper primary thread. Provide named regions. Existing part interaction checks permissions, distance, occlusion and visibility. Close the returned handle when replacing the host or disabling the plugin. Reuse an existing callback if that display already owns a registration. Inspection does not modify driving state.

[SceneAnnotation](../../plugin/src/lab/modelcore/api/SceneAnnotation.java) separately projects text, arrows and boxes at locator, model or viewport coordinates. Projection returns a clipped pixel rectangle and depth. Foreground labels ignore occlusion. Background labels honor an explicit occlusion result. Integrators draw those annotations. The inspector's animated arrow is drawn directly in the Ray viewport.
