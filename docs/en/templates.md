# Build a model tooltip in YAML

[简体中文](../zh-CN/templates.md) · [Documentation](README.md)

The first card places the post fox near the center and a small square at the top left. The second adds stars at the top right and bottom left. Server owners can adjust artwork, layout and animation in YAML. Admin commands reload and inspect definitions. **A plugin still has to call `renderTemplate` to show a card.** Installing this file alone leaves existing item lore unchanged.

## Install the sample

1. Keep [post_fox.bbmodel](../../blueprints/wayfarers/post_fox.bbmodel) and [post_fox.ui.json](../../blueprints/wayfarers/post_fox.ui.json) in a 26.3 `mixed` project. The card defaults to `idle` on the Ray entry `post_fox`. The animated Native variant `post_fox.native` supports neither GUI previews nor model tooltips. Set `converter.project-root` as described in [deployment](configuration.md). New installations use `plugins/ModelCore/project/`. An empty value selects `plugins/ModelCore/`.
2. Save [templates.yml](../examples/templates.yml) at the project root. Copy [frame.png](../examples/images/frame.png) to `templates/images/frame.png` and [star.png](../examples/images/badge/star.png) to `templates/images/badge/star.png`. Keep the `badge/` directory.
3. Run `/modelcore admin check`, then `/modelcore admin convert` after the trial succeeds. Alternatively, use the [CLI](building.md) and deploy the entire output directory. Have players load the matching ZIP and confirm `LOADED`.
4. With `modelcore.reload`, run the following [commands](commands.md). Wait for the reload to finish, confirm both `base_card` and `animated_card`, then run `/modelcore catalog info post_fox` to check for `model_tooltip` and `idle`. Registration checks definitions and layout. Rendering checks the model and clip.

```text
/modelcore admin template reload
/modelcore admin template list
/modelcore admin template info base_card
```

## Complete file

```yaml
templates:
  base_card:
    variables:
      model: post_fox
      clip: idle
    canvas:
      width: 112
      height: 98
    model:
      id: "${model}"
      animation: "${clip}"
      size: 64
      x: 0
      y: 2
      scale: 1
      speed: 1
      auto-rotate: true
      yaw: 0
      pitch: 10
      background: transparent
      borderless: false
    background:
      - image: frame
        x: 4
        y: 4
        scale: 1

  animated_card:
    extends: base_card
    variables:
      clip: idle
    model:
      speed: 1.5
      auto-rotate: false
      yaw: 35
      pitch: 5
    background:
      - image: frame
        x: 4
        y: 4
        scale: 1
      - image: badge/star
        x: 83
        y: 8
        scale: .75
    foreground:
      - image: badge/star
        x: 8
        y: 76
        scale: .5
```

`animated_card` keeps the square and model settings, disables automatic rotation and plays at 1.5× speed. Use `extends` with a parent in the same file. Maps merge recursively. Each new list replaces the whole inherited list, so the child includes the square again.

## Adjust the layout and motion

| Field | Units, defaults and limits |
|---|---|
| `canvas.width`, `canvas.height` | GUI pixels. Default 96 × 88. Width 24–160, height 24–158. The renderer rounds height up to `ceil((height + 2) / 10) * 10 - 2` |
| `model.id`, `model.animation` | Supply an ID. An empty clip selects index 0. A name must be unique across animation pages |
| `model.size`, `model.x`, `model.y` | The square defaults to 48 pixels. Both offsets start at 0 relative to the center. Positive values move right and down. Leave at least 18 pixels on each axis after subtracting twice the absolute offset. An explicit side must fit and be at least 18. Use 0 to fit automatically. A border takes another 2 pixels off the automatic size |
| `model.scale` | Zoom inside the square without resizing the canvas. Default 1, range 0.5–2 |
| `model.auto-rotate`, `model.yaw`, `model.pitch` | Spin defaults to on. Set it to `false` for a fixed view. Yaw defaults to 0° and accepts finite angles. Pitch defaults to 10° and ranges from −70° to 70° |
| `model.speed`, `model.paused` | Defaults are 1 and `false`. Choose 0, 0.25, 0.5, 0.75, 1, 1.5, 2 or 3. A speed of 0 or a pause holds the first frame and stops rotation |
| `model.background`, `model.border` | The fill defaults to `transparent` and the border to `'#72628f'`. Use a quoted `'#RRGGBB'` or an integer RGB value. Keep the border opaque |
| `background`, `foreground` | Up to 32 layers combined. Omit the extension in `image`. Coordinates `x` and `y` start at 0 in the top left. Set `scale` from 0.5 to 2 in steps of 0.25, default 1. Keep the scaled image inside the canvas |

`model.borderless` defaults to `true`. This example sets it to `false` to show the border. Set its color with `model.border`. The Java builder enables the border when you call `border(...)`. Call `borderless(true)` last to hide it.

Keep `templates.yml` within 1 MiB and 256 templates. IDs must match `[a-z0-9_-]{1,48}`. Image IDs accept lowercase letters, digits, underscores, hyphens and `/` between directories, up to 96 characters. Use up to 32 source PNGs, each at most 4 MiB and 128 pixels on either side. The pack includes only the image variants in use.

## Pass variables and show a card

Give every placeholder a default in `variables`. Callers can override each value by name. Use placeholders such as `${model}` in string fields under `model`, including IDs, clip names and hex colors. Substitution produces text. Even a numeric default for `v` fails in `speed: "${v}"`. Write `speed: 1.5` directly. Use literal booleans as well. Keep variables out of the canvas and image layout.

On the Paper main thread, use the [registered service](plugin-api.md) as `service` and an online player as `viewer`. Import `java.util.Map` and `net.kyori.adventure.text.Component`. Hover over Post Fox in chat to see the result. Switch to `animated_card` to check the two stars.

```java
var variables = Map.of("model", "post_fox", "clip", "idle");
var card = service.renderTemplate(viewer, "base_card", variables, Component.text("Post Fox"));
viewer.sendMessage(Component.text("Post Fox").hoverEvent(card.hoverEvent()));
```

If you kept both other sample pairs, pass `Map.of("model", "brass_skiff", "clip", "cruise")` for the skiff or `Map.of("model", "tide_coffer", "clip", "reveal")` for the coffer. Update the chat label and fallback text to match.

Call `service.template(id, variables)` to inspect a resolved definition. `TemplateRenderer` uses `TooltipRenderer` for the model, then appends the two lists in order to the first and last lines. Each layer has its own font with a `U+E000` glyph. Avoid layouts that depend on overlapping the model within one line. Use `lore()` line by line for items and `component()` for a Dialog. Recreate components after a pack change.

Check `card.status()` for `READY`. For `PACK_NOT_LOADED`, check the current connection. For `UNKNOWN_MODEL`, `UNKNOWN_ANIMATION` or `AMBIGUOUS_ANIMATION`, check the catalog. For `UNSUPPORTED_MODEL`, `UNSUPPORTED_PACK` or `UNSUPPORTED_CLIENT`, verify Ray support, tooltip metadata and client capabilities. An unavailable service or template can return `UNAVAILABLE`. Failure leaves only your fallback text.

## What to reload

- For an existing model, change the clip, orientation, size or offsets, or move an image horizontally. Run `/modelcore admin template reload` and recreate the card.
- Rebuild, distribute and confirm the pack before reloading definitions if you change PNGs, image scale, vertical position, order, layer count, template ID or the foreground row. Font names include the template, zone and index. Font `ascent` is `7 - y + baseline`. The background uses 0 and the foreground uses `(rows - 1) * 10`, so changing canvas height can move it. `convert` leaves the live template list unchanged.
- Check relative paths and case for missing images. Add scaled dimensions to the offsets if a layer overflows. Cycles and parse errors leave the previous definitions active, though translations may already have reloaded. Removing or emptying the file and reloading clears the list.
