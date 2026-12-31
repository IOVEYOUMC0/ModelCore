# Continuous previews, panels and materials

Use API 2 revision 6 and a 26.3 Ray pack. Follow [plugin resources](plugin-resources.md) to load Workshop. Try `/machine menu`, `/machine compare` and `/machine grid` for one, two and four views. [Integration.java](../../examples/machine-plugin/src/main/java/example/workshop/Integration.java) shows how to bind controls and release sessions. Native-only packs have no portrait shader.

## Clock

Enable `"menu_clock": true` and rebuild. Pass the compiled AnimationInfo and world getGameTime() to `MenuClock.start(action, now)`. Use `page.play("working").clock(clock)` once. No periodic page update is needed. To change direction, store the result of `clock.rate(now, MenuClock.Rate.BACK_HALF)` and update the handle. This samples the old phase at the same tick. Use seek(now, phase) or PAUSED for a manual stop.

Client time wraps every 24,000 game ticks. A loop must cover the full clip an integral number of times per day at its signed rate. One pass requires a plain portrait without selection or a viewport and must finish in less than 23,800 ticks. Send the final fixed pose when it ends. The optional menu_orbit uses from, to and degrees to orbit during part of that pass. Re-anchor to the new clock after changing worlds. The host owns chapters, waits and cleanup. A subrange, incompatible period or missing capability reports clock_manual_sample. Use `page.sample(now)` on demand and check `render.limitations()`.

Playback keeps the title. Changing camera, clip, clock anchor, selection or panels in that title reopens the vanilla container. Keep the session identity and validate clicks. Update just the slots for button changes. Vanilla clicks provide slot events without continuous mouse coordinates.

## Wire fields

| Path | Bits | Limits |
|---|---|---|
| Plain | RGB clip 4, yaw 6, pitch 4, scale 4, speed 3, spin 1, marker 2 | 5.625° yaw steps, pitch −70° to 70° in 10° steps, quarter-octave scale |
| Fixed | Odd advances in units of 1/2048 carry 10 phase bits | Both endpoints included, max error 1/2046 |
| Continuous | Prefix 110, rate 3, loop offset 10 | 1, 1/4, 1/2, 2, −1/2, −1, −2, pause. One pass uses nonzero even advances and integer X for the start tick, rounded within half a tick |
| Selection or viewport | 21 RGB and 10 advance bits. Mask 12, style 3, color or spin 1, clip 4, yaw 5, pitch 2, zoom 2, pose 2 | Zero clears selection. 1–2047 are masks, high bit addresses a node. 11.25° yaw, pitch −20° to 40° at 20° steps, scale about 0.707, 1, 1.414 or 2. Playback or fixed at 0, 0.5, 1 |
| Timed selection or viewport | Prefix 0001, group 4, style 3, flag 1, clip 4, yaw 5, pitch 2, zoom 2, rate 3, offset 6 | Groups 0–11, offset within 1/128 cycle, 64 paused values. Multiple groups or individual nodes require manual samples |
| Viewport table | Integer X carries 4 profile bits and 3 focus bits. Each record uses eight 24-bit words, up to 16 profiles | RGB highlight and 8-bit background opacity. Select a compiled resource for a new material |

## Placement and camera

menu_viewports uses logical pixels from the top left of the first chest slot. Integer x, y, offset_x and offset_y range from −128 to 127, increasing right and down. Width and height each range from 8 to 255. Clip insets are left, top, right and bottom. The far edges are exclusive. Empty results are rejected. Padding reserves space for fitting. Pick transparent or #RRGGBB for background and 0–255 for opacity. Auto_fit defaults on. Use follow_fixed_scale to track a pivot without zoom jitter. Use locator for markers and SceneAnnotation.layout for host-controlled labels.

Call `left.panels(right)` with up to three extra pages. Clipped rectangles must be disjoint and fit inside 162×90. Keep buttons on the bottom row. Views may share the same resource and use different cameras, clips, colors and clocks. Each glyph traces independently. Put intersecting parts in a single compiled blueprint for shared depth. Selection and focus work separately. When both are used the masks must match. Call unfocus() to restore the page. ModelScene.Camera supports transitions. Cancel a pending transition on manual input.

## Selection, effects and materials

Enable component_selection. Map uuid:, name:, path: or tag: selectors in visual_components to disjoint leaves of one moving bone each. Query with `Components.Query.visual("handle")`. Up to 11 composable groups and 2,047 addressable nodes are supported. Resolve ambiguous names with UUIDs. Revalidate after changing a skeleton.

Profiles accept tint, dim, outline_width 1–4 and color. Experimental effect accepts none, pulse, flow, hide, emissive, fault, fade, translucent and outside. Fault stays static unless allow_flash is enabled. Use cycles_per_minute 1–90 and surface_alpha 0–255 for fade or translucent. Section takes axis, at 0–1 and keep low or high. The single plane leaves the cut open. Outside outlines and transparency need extra traces. Packs without these effects omit the shader branch.

material_overrides takes targets with uuid: or name:, color or multiply, mix and emission 0–15. Texture alpha survives edits. Native and Ray use precompiled variants. Emission creates no world lighting. Run [materials.py](../../examples/trail-rover-plugin/materials.py) against a copy of the blueprints. Add --effects for the effect gallery and --lod for distant interior detail levels.

ParameterBindings supports bounded numbers with units, flags, choices and complete variant tables. Use instance(), observer() and clear() for inherited values. Invalid and nonfinite numbers fail. Use pose for normalized clip phase, rpm for driver rate, appearance for a Native viewer and page for a menu. Bone edits follow variants only on matching pose tracks. Budget for extra pack assets and display groups. Batch edits before applying.
