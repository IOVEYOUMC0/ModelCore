# Mechanical press, cooking and tabletop projection

[简体中文](../zh-CN/scene-tutorial.md) · [Plugin API](plugin-api.md) · [Score](../../examples/integration/SceneLesson.java) · [Paper example](../../examples/integration/SceneExample.java)

## Run on a test server

From the repository root with JDK 25 and PowerShell, build the optional plugin. ModelCore itself registers no extra commands or tasks.

```powershell
.\gradlew.bat :modelcore-api:pressLessonJar :modelcore-cli:jar :modelcore-plugin:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project examples/tutorial --output build/lesson-pack
```

[Deploy](building.md) the pack and catalog, matching ModelCore and `api/build/examples/PressLesson.jar` on an isolated Paper server. Use a 26.3 mixed pack, vanilla client and primary thread. Enable the API, preview and world display modules. Operators need both `presslesson.use` and `modelcore.preview`. Verify unmanaged packs manually. Add `-PpaperBaseline=1.21.11` to Gradle for the Java 21 example in `api/build/paper-1.21.11/examples/`. Dynamic menus still require a 26.3 mixed pack.

| Command | Behavior |
| --- | --- |
| `/presslesson menu` | Private six-row chest. Bottom row controls replay, reverse, pause or continue, speed, orbit, zoom, gears, ram and close. |
| `/presslesson kitchen` | Private cooking lesson. Use `/presslesson kitchen world` for a shared display |
| `/presslesson sample fluid_level 0.5` | Inspect a half-full pot. Also try `temperature 60`, `pressure 60` or `cooking_stage served` |
| `/presslesson file paired` | Play the [two-model scene](scene-editor.md). Requires `presslesson.file` and its model resources |
| `/presslesson text` | One 90×90 Ray sprite via guiComponent. The client runs its own clock without the interactive stop. |
| `/presslesson world` | Shared Native display at the operator’s feet. Run `/presslesson 2`, `8` or `16` to set the denominator, `1` or `reset` for full size. Use `pause`, `resume` and `stop`. |
| `/presslesson check` | Compare the 7×7 stone brick platform underfoot and the air above it. At most 12 cells per tick. Private green particle outlines indicate missing blocks and red indicates errors. At most 8 markers. Use `stop` to leave. |

The whole lesson window is read-only, including the player inventory. Use ordinary left clicks on the controls. Number keys, shift clicks, double-click collection and drags cannot move items. Each viewer has an independent queue. The first 32 ordinary controls per update run in arrival order. The first overflow per session logs a warning and excess controls are dropped. Close always has priority, even with a full queue. It discards pending controls and closes the window after the click event returns. Esc uses the regular inventory close path. Pending controls never carry over to another session.

The clock advances before controls run. The menu draws once for the batch, so rotating and zooming do not stall playback. Built-in lessons with `menu_orbit` use the [client clock](preview-controls.md). Chapter text, waits, endpoints and user controls can update the page. Changing the title reopens the screen. Custom files and models without this capability use manual sampling every four ticks. At a page boundary a click may fail to reach the menu listener. Pause first for precise adjustments.

Each player owns one session. Replacing a session, leaving, switching worlds, changing resource version or disabling the plugin releases it. Block changes enqueue checks, with a refresh every 100 ticks. No forced loads or world changes. The task stops when idle. Existing tracking distance and entity culling can hide small or distant models. Each grid unit is four author pixels, requiring display scale four at full size. Only full-size integer-grid checks read the world.

## Label a part

Try `/presslesson world press --offset -7 1 -1.25 The ram forms the ingot`. The optional `--offset` takes three local coordinates relative to the pivot in author pixels, up to ±128 per axis. Here it places the text above the gold pointer built into the model. The label and down arrow follow the world position of `press`. Only the operator sees the text. For the pot, try `/presslesson kitchen world pressure Pressure gauge`. Pause, resize and stop as usual. Leaving out both arguments creates no label entity.

[PartLabel.java](../../examples/integration/PartLabel.java) uses the public API and Paper. Enable bone points and export the target in `runtime_bones` or `runtime_locators` on the Native rig. Resolve `rig.point(name)` once and pass it and a text component to `PartLabel`. On the main thread, call `update()` after changing the pose or scale, then `close()` when the scene ends. Each visible label uses one nonpersistent vanilla `TextDisplay` and the existing lesson timer. It follows the logical pose and can be occluded by geometry. The example command accepts 1–96 plain characters.

In a chest, try `/presslesson file paired`. The right arrow points to the output gear. At the wait point the title shows both the part and the prompt. Hover over the green dye to read the full text when the title is shortened. Set the node, anchor and localized text with `annotate`. Use `text` or `wait_for_input` for the current step. Hiding a parent also hides its child notes. A title change still opens a new page. `SceneAnnotation.layout` estimates screen positions and leader endpoints. This example keeps text in the title and tooltip.

## Timeline and camera

```java
var score = new SceneTimeline.Builder().step("guide:begin")
    .parallel(a -> a.tween("guide:y", -5, 0, 20, 0),
              b -> b.delay(10).set("guide:visible", 1))
    .delay(140).await().tween("guide:yaw", 0, 360, 40, 0).build();
try (var session = score.play(1000, false)) {
    session.rate(1010, 0.5);
    var state = session.advance(1030);
    session.seek(1030, "guide:begin");
}
```

`SceneTimeline` uses Drivers with nondecreasing server ticks and 20 score ticks per second at normal speed. Higher priority wins, then later start and later declaration. Winners hold their final value. Pure checkpoints support seeks, loops and reversal without gameplay callbacks. Waits are per session. Use `audience` to choose between advancing and freezing when empty. Close the session and any displays you own.

`ModelScene` stores immutable namespaced definitions. Use `observe` on an instance and release the view when done. In local block units apply uniform scale, quaternion rotation about the origin, then translation. Bridge a BonePoint via `Pose.anchor`. A parent change only invalidates its subtree. Every separate display still needs a transform. Include resource revision, action, phase and all blend inputs in shared sample keys. Bypass sharing for springs, random or player-specific inputs. The orthographic layout camera supports orbit, zoom, pan and diameter fitting. Conversion to a chest camera still rejects pan. Custom menus can set portrait position, offsets and component focus through [named viewports](menu-preview.md).

The precompiled ten-second lesson raises the base at tick 0 and shows the yellow input shaft at 20. The gears spin at +32 and −16 RPM from 60. At 100 the item changes and the arrow follows the reciprocating ram. At 160 the operator continues into an orbit and overview. The yellow shaft uses authored material. The neutral bind clip uses unit scale. Dormant parts shrink to 6% and may leave small specks. Missing animation support falls back to a thumbnail.

Replay restores the starting view facing the ram at 157.5° yaw, 20° pitch and 1.05 zoom. Follow the **pink tooth** on the orange input gear and the **lime tooth** on the teal output gear. From this view the left wheel turns clockwise and the right wheel counterclockwise. Reverse swaps both directions. Repeated teeth can appear to turn backwards at low refresh rates. The ram can briefly hide a marker. Rotate or pause to inspect it. Rebuild the tutorial pack and catalog together and reload client resources after updating the example.

## Kitchen controls

Both the [press](../../examples/tutorial/scenes/press.json) and [kitchen](../../examples/tutorial/scenes/kitchen.json) run for 200 ticks. Watch ingredients enter, the pot fill and the gauge move as the soup heats. At tick 160 select the green dye to serve and return to the overview. Inventory and ingredients stay untouched. The `sample` command accepts `fluid_level` from 0 to 1, `temperature` from 20 to 100 °C, `pressure` from 0 to 120 kPa, or `cooking_stage` set to `raw`, `hot` or `served`. Out-of-range values are rejected.

For static walls using vanilla textures, see [block structures](block-structures.md). The regeneration commands below write lesson assets. Run them in a project copy to preserve your edits.

## Structures and measurements

[Foundation.java](../../examples/tutorial/Foundation.java) builds the platform or accepts a single-palette Java structure NBT as the second argument. Supply a horizontal texture atlas. Only full cubes and limited directions are supported. Transparent, moving and independently selectable boundaries retain faces. Unknown blocks use tile zero with coordinates in the report. No fluid, multipart or block entity execution. Limits are 8 MiB decompressed, depth 32, one million elements and 65,536 cells. Regeneration requires Python and Pillow.

```powershell
java -cp api/build/libs/ModelCore-API.jar examples/tutorial/Foundation.java build/lesson-floor.json
python examples/tutorial/generate.py build/lesson-floor.json
.\gradlew.bat :modelcore-api:test --tests "lab.modelcore.api.Scene*Test" --tests "example.SceneLessonInputTest"
```

`StructureProjection` supports local origins, quarter turns, X reflection, facing and axis remapping, ignored properties and explicit air cells. Return empty for unloaded positions. The sample only checks types and air.

The initial offline checks passed fourteen targeted tests. A solid 16³ volume went from 24,576 to 1,536 faces. Three warmed compiles took 2.01–4.94 ms and cache reads took 0.3–4 µs. The initial tutorial ZIP was 77,852 bytes. With 1, 100 and 1,000 nodes, one gear resolved once and 100 idle flushes produced zero updates. Three rounds of 200 parent moves at 1,000 nodes measured P50 76.2–112.1 µs, P95 119.6–185.6 µs, P99 192.5–303.3 µs, peak 4.0112 ms and thread allocation around 272–288 KB per move. These are simulated sinks. These timings exclude real network traffic, client rendering and two-player input. No second BVH was introduced.
