# Rotate a model in the studio

[简体中文](../zh-CN/dialog.md) · [Documentation](README.md)

Join a test server with `modelcore.preview` and the 26.3 `mixed` resource pack loaded. Run `/modelcore preview camera post_fox`. The studio uses the GUI-capable Ray entry `post_fox`. The animated Native variant `post_fox.native` is for world displays only. For a first run, follow [Preview the post fox](getting-started.md).

- Click either arrow to rotate the model by 15°. You can keep rotating through a full turn.
- Click the zoom icons to adjust magnification by 10 percentage points. Zoom stops at 60% and 220%. Further clicks in the same direction leave the size unchanged.
- Read the heading to check both values. Reset returns the fox to 0° and 100%. Return to the preview to pick another clip. Press Esc to close the window. `/modelcore preview stop` ends the session. If the Dialog stays on screen, press Esc.

## Clicks, hover text and stale pages

Vanilla text bounds define each icon's hit area. The client shows `HoverEvent.showText` locally. The server receives no hover state, pointer coordinates or drag path. Give players explicit buttons to switch models or try on outfits.

[PreviewViews](../../plugin/src/lab/modelcore/PreviewViews.java) assigns a random prefix to custom click IDs on each new page. [PreviewSessions](../../plugin/src/lab/modelcore/PreviewSessions.java) schedules the event on the thread that owns the player and checks the connection, page, pack and preview permission. Late clicks from a replaced page have no effect. With `pause(false)` and `afterAction(NONE)` the server can replace the page while minimizing cursor movement. At a zoom limit another click in that direction leaves the page in place.

## Fonts and camera state

The `space` font supplies positive and negative pixel advances. The `controls` font holds transparent hit areas and four visible icons. The `wardrobe` font draws outfits. A text component places a model sprite in the vanilla `items` atlas. The server tags the color and a core shader draws the model. For plain text or missing glyphs, check the pack version and [core shader conflicts](compatibility.md).

[PreviewCamera](../../plugin/src/lab/modelcore/PreviewCamera.java) stores 24 directions in `angle`. It can decode legacy `zoomPhase` values and clamps new clicks to levels 0–16. The large model, skin and outfit share red tag 44 in the studio. Green is 128 plus the direction index. The low 5 bits of blue encode zoom, bits 5 and 6 select the player pose and bit 7 marks slim arms. The regular wardrobe uses tag 41. The skin path recognizes only the face UV region from 8 to 16 pixels on both axes of a vanilla 64×64 skin and leaves the hat tile alone.

## From a data texture to the screen

1. The compiler stores geometry, textures, bones, clip windows, pose samples, visibility, materials and a spatial index. [gui_vertex.glsl](../../pack/shaders/gui_vertex.glsl) recognizes the carrier by its color and texture corner markers.
2. [scene.glsl](../../pack/shaders/scene.glsl) and [pose.glsl](../../pack/shaders/pose.glsl) read the selected clip and time window. Rigid rotations interpolate as quaternions. Translation and scale vary continuously.
3. [trace.glsl](../../pack/shaders/trace.glsl) finds visible surfaces for GUI color and depth. Items in the world use a [separate rendering path](rendering.md).

The [vanilla client bench](../../tools/client/README_EN.md) replays prepared scenes. Older scenes can show different controls. Test clicks on a server running the plugin and verify the heading, model, return action and final state after closing.
