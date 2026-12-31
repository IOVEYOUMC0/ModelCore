# From Blockbench to a tutorial menu

[中文](../zh-CN/scene-editor.md) · [Install the tutorial](scene-tutorial.md) · [Workshop](plugin-resources.md) · [Structures](block-structures.md)

[ModelCore Scenes](../../tools/blockbench/modelcore_scene.js) is an optional editor prototype tested in Blockbench 5.2.4. Load the file as a local plugin and choose **Tools → ModelCore Scene Timeline**. The separate **ModelCore Scenes** action inspects the active model.

## Make a two-model lesson

1. Open [paired.json](../../examples/tutorial/scenes/paired.json) or create `workshop:paired` with a duration of 80 ticks. Add `drive` for `workshop:crusher` in the `left` viewport and `output` for `local:crusher` in `meter`.
2. Use **Model / NBT** to preview a local bbmodel, Bedrock geometry or a Java structure. You can also use the current project, load clips and pick a locator. Drag nodes, align siblings on X, Y or Z and try Undo and Redo. The box preview checks placement and timing. Confirm materials, transparency, captions, depth and motion in Minecraft.
3. Start two `play` events for `working` at tick 0, one in each direction. Add a camera transition. Tint `drive` at `gear` on tick 8 and annotate `output` at `gear` on tick 16. Insert `wait_for_input` with step `lesson:pause` at tick 40. Return to the wide view after continuing. Check the result by scrubbing, playing and pausing.
4. Choose **Export JSON** with a new filename. Reopen and export again. Scenes save resource references. Editor preview data stays separate from model sources. Keep the original file if the editor rejects fields or a version. The first CLI check below validates the document on its own. For the second, replace `build/scenes-published` with the complete published directory containing both models and viewports.

```powershell
node --test tools/blockbench/modelcore_scene.test.js
java -jar cli/build/libs/ModelCore-CLI.jar scene --file examples/tutorial/scenes/paired.json
java -jar cli/build/libs/ModelCore-CLI.jar scene --file examples/tutorial/scenes/paired.json --output build/scenes-published
```

Install [Workshop](plugin-resources.md), copy the same machine's `models` folder to `plugins/Workshop/extra/models`, rebuild and load the resulting pack. Update the example sidecar if your old catalog lacks `meter`. Install the scene as `plugins/PressLesson/scenes/paired.json`. With `presslesson.use`, `presslesson.file` and `modelcore.preview` run `/presslesson file paired`. Continue at tick 40 and finish at 80. The sampled multi-model lesson still reopens the chest.

At the tick 40 pause, check that both “Output” and “Compare” appear. Hover over the green dye for the full text. Replay should clear the note until tick 16. See [world labels](scene-tutorial.md) for a Native example.

## Using the API

Version 1 uses `version`, `id`, `duration`, `models` and `timeline`. Captions may carry a translation key, `text` and `zh`. The size limit is 1 MiB. Use API 2 revision 6 with its matching Composer dependency. Resolve a new program on the owning thread before replacing a working scene.

```java
var document = lab.modelcore.composer.SceneDocument.parse("paired.json", json);
var program = SceneProgram.resolveMenu(api, document);
try (var session = program.timeline().play(startTick, false)) {
    var state = session.advance(startTick);
    var page = program.menu(state, program.camera(state));
    var caption = program.caption(state, java.util.Locale.ENGLISH);
}
```

This reads one frame. Keep a session per viewer, pass monotonic server ticks and submit changes to a [read-only menu](plugin-resources.md). Close both the display and session on exit. Check `program.current(api)` after resource changes. Keep the working program on parse failure and re-resolve stale assets. Use `SceneProgram.resolve`, `scene()` and `apply` with your own world display bindings. The caller decides how to present `hint` and `item` events.
