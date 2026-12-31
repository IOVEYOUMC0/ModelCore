# Preview models in a plugin-owned chest

[简体中文](../zh-CN/menu-preview.md) · [Plugin API](plugin-api.md) · [Working button and paging example](../../examples/integration/MenuPreviewExample.java)

Check for `MENU_PREVIEW` in API 2 revision 4. Call on the Paper primary thread with `modules.api` and `modules.preview` enabled. The client draws the preview as part of the title. No world display, gameplay event subscription or per-tick update is needed. Folia is currently unsupported.

For new plugins, revision 6 offers [ReadOnlyMenu](plugin-resources.md) for inventory protection, queued buttons and cleanup. Keep using the interfaces below for a self-managed menu. See [playback and panels](preview-controls.md) for cameras, locators and multiple views. A fixed title supports continuous playback. Changing the title still reopens the screen. The [single-slot experiment](../../tools/experiments/live_gui/README.md) runs separately from the default menu.

## Prepare assets

Set `"menu_thumbnail": true` in the relevant `.ui.json` or `pack/gallery.json` entries, rebuild and deploy. Merge this option into the existing configuration.

```json
{
  "menu_thumbnail": true
}
```

- Thumbnail generation is off by default. It renders the visible bind pose and first texture frame to a 72×72 PNG with a fixed orthographic camera, common bottom alignment and margins. Framing includes imported accessories, hair and headwear. The nearest covered pixel supplies the color. Layered glass and dynamic lighting can differ.
- The `menu_preview` section of `models-report.json` reports dynamic support, thumbnail availability, uncompressed asset bytes and limitations. Inspect `menu_thumbnail` and `menu_phase` in `details(id).capabilities()`. Native-only packs can provide bitmap thumbnails. Moving images require a 26.3 mixed pack with Ray entries and Adventure sprite support.
- Existing Ray previews remain usable with older packs. Freezing an exact sample requires a pack built with the `menu_phase` marker. Missing or ambiguous actions, unsupported backends and unavailable phase control fall back to an available thumbnail. Unrenderable regions are marked `UNAVAILABLE`. If all regions are unavailable, opening returns an empty result.

## Create a private page

```java
var page = new MenuPreview.Page("post_fox").play("walk")
    .gallery(MenuPreview.Layout.LEFT, MenuPreview.Strategy.SELECTED_DYNAMIC,
        List.of("post_fox", "brass_skiff", "tide_coffer"));
var handle = api.openMenuPreview(owner, viewer, page, access, render -> {
    var chest = owner.getServer().createInventory(null, 54, render.title());
    // Add your buttons, leaving the slots in render.icons() empty.
    return chest;
});
```

Supply a fresh, unopened private inventory for each page. ModelCore opens it after checking the viewer, permissions and pack state. The player needs `modelcore.preview` permission. The `access` policy authorizes the canonical IDs displayed, including appearance replacements and physical animation pages. For unmanaged packs, confirm the viewer's installed version in this policy.

| Region | `LEFT` | `RIGHT` |
| --- | --- | --- |
| Default portrait | 90×90 on the left | 90×90 on the right |
| Up to four cards | Right columns 5–8 | Left columns 0–3 |
| Equipment icons | Sixth row, slots 45–53 | Sixth row, slots 45–53 |

Columns are zero-based. The cards fill two rows of 2×2 slots in reading order. Reserve the title and first five rows for the portrait. Use `Camera.FRONT`, `Camera.PRODUCT` or choose yaw, pitch, scale and spin explicitly.

Cancel clicks and drags in your menu. Schedule button actions for the next tick and capture the handle for that page. Call `turn(22.5)`, `zoom(1.2)`, `play("idle")` or `update(nextPage)` and keep the new handle on success. Changing the title reopens the inventory. Old handles cannot update or close their replacements. Closing the menu, disconnecting, disabling the caller, disabling the API or preview module, and resource replacement release handles and icons.

## Embed a Ray portrait in a textured menu

Merge these options into the Ray entry in `.ui.json` or `pack/gallery.json`. Rebuild and deploy the catalog and pack together. You can omit `component_selection` for whole-model framing. Focus, arrows and component effects require [component export](scene-components.md). The [inspector](scene-inspector.md) demonstrates per-viewer controls.

```json
{
  "component_selection": true,
  "menu_viewports": [
    {"id":"fit","padding":5},
    {"id":"detail","x":2,"y":3,"width":86,"height":84,
     "clip":[2,4,2,4],"padding":4,"offset_y":2,"auto_fit":true,
     "background":"#142232","opacity":235,"color":"#31E7FF",
     "outline_width":2,"tint":true,"dim":true,"locator":true}
  ]
}
```

Compile 1–16 viewports per model. Models with viewports can have up to 256 bones with geometry. Omit `menu_viewports` to keep the default rendering path. Read the ordered IDs via `api.details(id).orElseThrow().menuViewports()`. Older catalogs return an empty list. Check the actual appearance model and the page containing the animation. Explicit viewport requests fail for missing IDs or unavailable dynamic Ray portraits. For legacy packs or thumbnails, open a page without a viewport.

| Field | Meaning and default |
| --- | --- |
| `id` | Required and unique. Must match `[a-z0-9_.-]{1,48}`. |
| `x`, `y` | Offset from `(7,17)` measured from the standard 54-slot chest's top left. Positive moves right and down. Integers −128 to 127, default 0. |
| `width`, `height` | Integers 8–255, default 90. |
| `clip`, `padding` | Inset by `[left,top,right,bottom]`, default all zero, then center inside the remaining rectangle. Padding defaults to 4, reduced for small regions. Use nonnegative integers and leave positive width and height after padding both sides. |
| `auto_fit`, `offset_x`, `offset_y` | By default, fit the projected boxes of visible bones at the current pose. Texture transparency and gaps can affect perceived margins. Disable to keep the original whole-model framing while allowing explicit focus. Offsets are integers −128 to 127, default 0. Manual zoom or offsets can crop the edges. |
| `background`, `opacity` | `transparent` (default) or `#RRGGBB`. Opacity ranges from 0 to 255, defaulting to 0 for transparent and 255 for a color. |
| `color`, `outline_width` | Tint and outline use the viewport's `#RRGGBB` color, default `#FFD54A`. Width is 1–4 framebuffer pixels, default 1. Other dimensions and offsets use GUI pixels. |
| `ping_pong` | Play forward and back during client playback of a one-way action. Off by default. Frozen poses and world playback are unaffected. |
| `tint`, `dim`, `locator` | All default off. Outlines can also tint the selection and dim the rest. The arrow follows the pivot of the lowest-index visible geometry bone in the target. |

The viewport positions the portrait independently. `Layout` still positions cards. Place your buttons outside the portrait and reserve `render.icons()`. Only the standard 54-slot chest title origin is supported. For a custom texture, append your own glyph component `frameArt` with zero net advance after `render.title()` and leave a transparent window for the portrait. Keep any text that advances the cursor after the preview. Check draw order, GUI scales and window resizing on the target client and pack.

Use the service, access policy and player from above. Here `id` is your deployed model and `key` uniquely identifies a geometry bone.

```java
var query = Components.Query.exact(key);
var base = new MenuPreview.Page(id).viewport("fit")
    .camera(new MenuPreview.Camera(22.5, 20, 1, false));
var selected = base.highlight(query, Components.Style.OUTLINE);
var focused = base.focus(query, 1.0);
var combined = selected.viewport("detail").focus(query, 1.0);
var menu = api.openMenuPreview(owner, viewer, combined, access, render ->
    owner.getServer().createInventory(null, 54, render.title().append(frameArt))
).orElseThrow();
```

`selected` highlights alone and `focused` frames the target alone. For isolation with focus use `base.highlight(query, Components.Style.ISOLATE).focus(query, 1.0)` in place of `combined`. Focus and highlight share a component mask. Both queries must resolve to the same mask. `focus(null, amount)` follows the current highlight. `amount` ranges from 0 to 1, rounded to eight levels. To animate the transition, advance through `i / 7.0` on subsequent ticks. Each change replaces the title. Stop scheduling on close or interruption.

In the deferred button callback, call `menu.update(menu.page().unfocus())` on the latest handle and store the new handle on success. This preserves manual camera changes and the active highlight. To clear only the highlight use `highlight(null)`, specifying an explicit focus target if needed. Close the latest handle on exit.

Named viewports support auto-spin. Manual yaw has 32 steps, pitch uses −20°, 0°, 20° or 40°, and zoom is approximately 0.707, 1, 1.414 or 2. Clips 0–15 support playback or held poses at 0%, 50% and 100%. The 1024 phase values described below apply to ordinary dynamic portraits without component effects or named viewports.

## Try-ons and machine state

`page.tryOn(appearance, equipment)` accepts the same `ViewerAppearance` as the world display and item snapshots keyed by slot name. Model, animation and equipment visibility apply only to this page. The first nine visible items in name order appear as icons. Check `render.limitations()` for unsupported node masks and 3D mounts. Appearance and item options require `modules.viewer-appearance` and `modules.attachments` respectively.

Open `new MenuPreview.Page(id).frame(parameters.frame())` and call `handle.update(parameters.frame())` after state changes. The page reads one resolved clip, items and reported limitations. Ordinary Ray portraits use 1024 phase values including both endpoints. An empty action freezes the first pose. Reading this state never updates a world model, triggers harvest events or drops items. Use Native PARTS for independent world animation layers.

## Three page strategies

The public `blueprints/wayfarers` models supply the `post_fox` portrait and three cards. Each model has one Ray entry and one Native variant. ZIP deltas compare the same build with thumbnails disabled and enabled. [MenuPreviewsTest](../../plugin/test/MenuPreviewsTest.java) used the real service and catalog with simulated connections and inventories. It alternated the three strategies with 100 warmups and 500 samples per strategy. [menu_gpu.py](../../tools/bench/menu_gpu.py) used an Intel RaptorLake-S Mobile GPU, OpenGL 4.5.0 32.0.101.7085, GUI scale 3 at 486×270 and a fixed animation time, with 10 warmups and 100 samples per strategy.

| Strategy | Active previews | ZIP delta | Server page setup median / P95 | GPU draw median / P95 |
| --- | ---: | ---: | ---: | ---: |
| `ALL_DYNAMIC` | 4 | 0 B | 21.40 / 34.50 µs | 439.82 / 480.19 µs |
| `THUMBNAILS` | 0 | 8,317 B | 14.80 / 23.90 µs | 38.92 / 44.31 µs |
| `SELECTED_DYNAMIC` | 1 | 8,317 B | 16.60 / 26.20 µs | 179.92 / 186.75 µs |

The mixed portrait matched the all-dynamic portrait pixel for pixel. Its cards matched the all-static cards. Measurements cover server-side page setup and offscreen preview drawing only. Network delivery, client layout, the rest of the game frame and end-to-end opening latency were outside the measurement.
