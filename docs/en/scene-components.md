# Components, menu effects and viewer budgets

[简体中文](../zh-CN/scene-components.md) · [Compilable consumer](../../examples/integration/SceneControls.java) · [Inspector](scene-inspector.md) · [Default rover](../../examples/rover/README_EN.md)

## From a model to a visible selection

API 2 revision 6 uses the existing ModelRole, PartRegion, MenuPreview, ModelParameters and animation drivers. Old settings remain valid. To opt in on a Ray entry set `"component_selection": true` in its .ui.json sidecar. For instance, `"component_groups": [["root"], ["door"], ["wheel_l", "wheel_r"]]` assigns geometry to the closest declared ancestor including the bone itself. Use full paths or unique names. Explicit partitions must cover all geometry. Deploy the complete pack and matching catalog together.

1. Blueprints imports the model. PackBuilder calls RayTile, which stores primitive ownership after BVH ordering. Header field 51 in tile version 5 points to the table. Material deduplication retains the bone identity. Projects without the option omit the table and shader variant. The previous deferred normal and layered transparency paths remain active.
2. ArtifactStore validates the catalog and builds `ModelDetails.components()`. Each physical Index caches up to 128 query results and 128 masks. Use `exact/tree/tag/region/union/without` for paths, subtrees, application tags, interaction targets, unions and exclusions. Ambiguities report all candidates. Keep the complete path, re-resolve after changing resources or outfits and discard stale handles.
3. MenuRenderer carries 21 bits in RGB and ten in fractional title spacing. Select any union of 11 complete partitions or one of 2,047 geometry bones. Without explicit groups, bone 11 and later share the final partition. Unsupported partial unions report a limitation. Use clip indices 0–15, 32 yaw steps, four pitch and zoom steps, client playback or held phase 0/50/100%. Without a viewport, selection offers gold or cyan and suspends auto-spin. Clearing restores ordinary precision. [Named viewports](menu-preview.md) allow independent focus, continuous spin and a color chosen by the viewport.
4. gui_vertex.glsl decodes the title. trace.glsl resolves visible alpha-tested hits. gui_fragment.glsl mixes in 45% accent color. DIM also scales other surfaces to 45% brightness. ISOLATE continues through nonmembers. The existing world outline pass provides any-hit coverage without a readable GUI neighbor mask. Experimental inner outlines compare two or four nearest-hit neighbors only on selected pixels. The default width is one framebuffer pixel. Named viewports support 1–4 pixels and can combine outlines with tint and dimming. EXPLODE offsets the selection 12 view units to camera right. It clips at the portrait edge and has no custom assembly axis.
5. NativeRig and NativeDisplays reuse existing rigid groups, animation phase and geometry LOD. NativeLooks validates the final visibility of a merged group as a whole. Close the personal appearance handle from `Components.isolate` to reveal the current underlying appearance. Entity glow can be visible through walls.

| Backend | World | Main chest portrait | Text |
| --- | --- | --- | --- |
| Ray | Existing world path, no component effects | 26.3 dynamic entries, verified offscreen and in MenuPreviewsTest | Image and camera only, see TooltipRendererTest |
| Native | Per-viewer isolation on separable Paper packet PARTS in RuntimePipelineTest | Optional static thumbnail | Static fallback |
| Mesh | Blank in the 26.3 OpenGL and Vulkan client trials. See [rendering limits](rendering.md) | No dynamic component path | No component effects |

## Consumer lifecycle

On the Paper main thread use a ModelCoreService named api, a player, the owner plugin, an access policy and a factory that creates a fresh private 54-slot chest. See [SceneInspector](../../examples/integration/SceneInspector.java) for event handling.

```java
String id = "trail_rover";
var decision = api.sceneCapabilities(id, SceneCapabilities.Target.MENU,
    api.packState(player), false, Components.Style.OUTLINE);
decision.requireExact();
var door = Components.Query.tree("rover_root/chassis/body/door_l");
var page = new MenuPreview.Page(id).play("door_left")
    .highlight(new Components.Highlight(door, Components.Style.OUTLINE, Components.Color.GOLD, true));
var menu = api.openMenuPreview(owner, player, page, access, factory).orElseThrow();
var actual = menu.render().actualStyle();
// Replace the current handle in a later button callback and close the latest handle on exit.
menu = menu.update(menu.page().highlight(null)).orElseThrow();
menu.close();
```

Query the physical resource. Resolve the world variant with `modelForBackend(id,"native")` first. The decision exposes actual, limits and alternatives. The final result is `menu.render().actualStyle()` with `limitations()`. Strict requests reject unsupported combinations. Managed clients need a loaded pack. Confirm external packs independently. Manual compatibility mode blocks dynamic requests. Shader status stays unknown. The experimental Folia service exposes no private menus, personal isolation or viewer budgets.

Allocate Components.Layers per session. A null viewer supplies a shared layer. Higher priorities win, with the newest write breaking ties. Compose with the current page on every change to retain equipment. Call leave on departure and close at teardown. Release is idempotent. Replace the handle after each change. A stale callback cannot dismiss a new page. Repeating an identical selection rechecks access and reuses the handle. Closing the last menu unregisters its listener. These paths use modules.api, modules.preview, modules.world-displays and modules.viewer-appearance. Optional examples own their commands and tasks.

## Attribution and budgets

```text
/modelcore admin diagnose cost start 200
/modelcore admin diagnose cost top bytes
/modelcore admin diagnose cost clear
```

Admin only, with world displays enabled. Recording defaults off. Choose 1–1,200 ticks. The top 30 rows group by plugin, model, backend and target. Sort by `instances observers entities bones updates dirty hits packets bytes`. The first three are peaks per tick, the rest are window totals. Shared resources count once per backend and model ID. Unattributed keys become unknown. Menus count active portraits and updates. A zero cannot establish viewer count or traffic for unmanaged Bukkit entities. The virtual transport estimates 64 bytes per spawn message and 32 per update before framing, retries and compression.

`viewerBudget(player, policy)` sets one coordinated policy per Paper packet connection. Begin in OBSERVE, opt into APPLY, then restore ViewerBudget.OFF. Thresholds count parts. Update protected and prioritized IDs from `display.entityIds(player).getFirst()` after representation changes. Eligibility precedes interaction, priority, distance, waiting credit, approximate coverage based on part count and stable order. Automatic poses can slow down, use exported low geometry, hold or hide. Interaction, explicit sync, revocation and cleanup take precedence. Movement, visibility controls and gameplay remain independent. Minimum residence and change caps can spread adoption over several ticks. Report returns eligible and rendered parts, tier counts and changes for the frame plus cumulative message estimates for the current policy. Tiers are predictions in observation mode. No GPU or FPS feedback is available.

## Measurements

The following outline measurements cover the default one-pixel path. Auto-fit, thicker outlines and combined effects require separate measurements.

Use the [default rover instructions](../../examples/rover/README_EN.md). Pack 26.3 format 97.1. RTX 5070 Laptop, OpenGL 4.5 NVIDIA 610.62. Closed driver door at yaw 292.5°, pitch 20°, white light sampler, 90×90 portrait at GUI scale 3. Three rounds of ten warm-ups plus 30 timed draws. Medians of the three percentiles and overall maximum in microseconds. ShaderC and vanilla interface reflection passed 37 variants in each depth convention.

| Effect | P50 / P95 / P99 / max | Texture reads | Trace calls |
| --- | --- | --- | --- |
| Off | 226.02 / 261.76 / 266.28 / 272.00 | 4,600,028 | 23,336 |
| Tint | 225.57 / 254.85 / 263.89 / 270.72 | 4,644,508 | 23,336 |
| Two directions | 287.84 / 321.48 / 338.91 / 361.38 | 5,438,746 | 28,414 |
| Four directions | 340.21 / 383.64 / 418.08 / 449.31 | 6,186,266 | 33,282 |

Open at 225° and closed at 292.5° were compared at scales 1–4. Tint and outline preserve alpha. These measurements isolate draw time. Live clients, Vulkan device pipelines, Iris and end-to-end frame rate remain unverified.

JDK 25 PacketDisplaysTest, 100 moving single-part groups and two simulated observers. Three rounds of 50 warm-up ticks plus 200 timed ticks. Full/visible limits 20/50 and 50/80, six ticks of residence, ten changes per tick. Counts exclude initial spawn and include switches.

| Policy | P50 / P95 / P99 / max (µs) | Messages per round A / B |
| --- | --- | --- |
| Off | 209.7 / 293.5 / 441.0 / 1766.9 | 20,000 / 20,000 |
| Costs only | 175.4 / 427.6 / 505.5 / 2599.7 | 20,000 / 20,000 |
| Observe | 350.1 / 498.0 / 783.0 / 1406.0 | 20,000 / 20,000 |
| Apply | 434.6 / 570.8 / 683.3 / 5298.1 | 9,390–9,500 / 16,000 |

The first sampling round reached 988.9 µs P50. Variation rules out a speedup claim. Sorting costs more CPU, so enforcement stays off by default. Allocated bytes, compressed network traffic and client FPS were not measured.
