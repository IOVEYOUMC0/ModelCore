# Select animations, switch geometry and control bones

[简体中文](../zh-CN/runtime.md) · [Model options](models.md) · [Plugin API](plugin-api.md) · [Test report](reports/runtime-2026-12-29.md) · [Runtime extensions](runtime-extensions.md)

For dynamic expressions, state machines and attack events, see the [Signal example](animation-runtime.md) and [animation configuration](animation-config.md).

## Try Pilot

The [example project](../../examples/runtime/pack/gallery.json) includes its own model, texture and three source clips. `pilot` renders menus with Ray. `pilot.native` uses moving vanilla items. The deliberately broken `attack` clip demonstrates selective binding.

Run these commands from the repository root with JDK 25. Pick a fresh output directory for each build. Use `./gradlew` on Unix.

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-plugin:check :modelcore-api:check
$cli = "cli/build/libs/ModelCore-CLI.jar"
java -jar $cli diagnose --animations --project examples/runtime --model pilot
java -jar $cli build --project examples/runtime --output build/pilot --jobs 2
java -jar $cli check --output build/pilot
```

On a private 26.3 test server, install `plugin/build/libs/ModelCore.jar`. Follow the [deployment guide](configuration.md) to enable conversion, set `mixed` and target `26.3`, and use `display-transport: packet`. Put the sample's `pack/` in the empty project root. With the server stopped, install all five files from `build/pilot/` in `plugins/ModelCore/generated/`. Serve this exact `ModelCore.zip`, restart fully and confirm `LOADED` for both matching clients. With an external pack manager, confirm the current version on each connection. A TSV alone lacks the motion tracks.

With `modelcore.world` permission run `/modelcore world place pilot.native walk 1 1`. Observe from 4 and 35 blocks away, then trade positions. At a distance the trim and pack should disappear while the body keeps moving. Use `/modelcore world clear` to remove your command previews. To try the head and hand controls, run the caller below. For automated verification without a game client run `.\gradlew.bat :modelcore-plugin:test --tests "*RuntimePipelineTest"`.

## Bind selected clips

Use the model object in `pack/gallery.json` or its `.ui.json` sidecar. Tooltip template YAML is separate. `animation_import` defaults to `strict` with the existing static shortcuts. `selected` still reads the source and checks structure, paths, identifiers and budgets. It binds the first matching primary candidate, additional actions and necessary layer, blend and visibility dependencies. A broken match fails. Attached models have their own source scopes. Composition-only dependencies consume no playback slots.

```json
{"animation_import":"selected","animation":["idle","stand","static"],"animations":["walk"]}
```

In a copy of the sample remove `animations` and keep `"animation":"idle"`. In `models-report.json`, `import.discovered_count` is 3 while `parsed_count`, `bound` and `packed_slots` are 1 each. `walk` and `attack` are skipped. The latter references `bones.missing_wrist.rotation`. Selecting it directly or through a dependency fails. Run `diagnose --animations` to inspect every source clip, including dependencies, unresolved bones, expression inputs and known backend conflicts. Check `failed` and `selection_issues` even after a successful scan. `stage=source_binding` and `backend_compiled=false` mean a full build is still required.

## More than 16 actions

Replace `animation` and `animations` with `"import_clips":["idle","walk"],"clip_page_size":1` for a two-page demo. For a fully valid library, omit `animation` and set `"animations":"all","clip_page_size":16`. Page size is 1–16, with up to 256 actions per library. Full names must be unique ignoring case. The original limit still applies without paging. Allow up to 512 logical inputs and 4096 physical entries per project. Geometry levels add no catalog slots.

- `api.actions("pilot.native")` lists the full Native library. `api.actions("pilot.p2.native")` lists one page. `display.playAnimation("walk")` searches for a full name, then a unique suffix after the last dot, ignoring case. Invalid or ambiguous requests preserve the previous action. `play(DisplayAnimation.looping(0))` still means slot zero on the current page. Explicit playback restarts the action. Keep both automatic `Locomotion` clips on one page. Manually changing physical model ends automatic action selection until reattached.
- The 24-bit carrier still has four action bits. Action 120 at page size 16 uses page 8, slot 7. Native pages share the bind pose and part layout, preserving entity IDs and overrides. Ray switches the carrier item. Acquire a fresh sampling frame for the physical model after changing pages. A single item remaps by name within its page on reload or retires on ambiguity or loss. [Synchronized plain PARTS](plugin-api.md) can retain an unchanged named track across slot changes. An incompatible Native rig, motion or resource retires the group and notifies its listener.

## Geometry and update cadence

`cull` and `geometry_lod.enabled` default to off and work independently. Pilot uses these settings for its Native output.

```json
{
  "cull": true,
  "geometry_lod": {
    "enabled": true, "hysteresis": 2,
    "protect": ["body","head","arm"],
    "levels": [
      {"distance":12,"auto":["trim"],"max_size":1.1},
      {"distance":28,"exclude":["pack"]}
    ]
  },
  "runtime_bones":["head","arm"],
  "runtime_locators":["hand_tip"]
}
```

`cull` checks exported float coordinates on aligned, fully opaque, six-sided solids on the same source bone. It removes fully covered contact faces and strictly enclosed boxes. Missing faces, thin planes, rotated boxes, transparency and animated textures prevent this optimization. Reflected geometry disables culling throughout that scene. Each level starts with the original geometry and checks up to four million pairs. Remaining faces survive on budget exhaustion, with a warning. Native keeps [emissive elements](models.md#native-light) and split materials out of the solid occluder set. Ray and Mesh retain their intersections and triangles and report `backend_preserves_intersections`.

Geometry LOD is lossy. Keep the full appearance at level 0 and configure 1–4 additional levels up to 256 blocks. Removal is cumulative. `exclude` removes cubes on the named bones. `auto` visits the selected subtrees and filters cubes whose longest bind-space bounding-box side is at most `max_size` author pixels. Both rules apply. `protect` and the necessary control and locator ancestry take priority and conflicts generate warnings. Explicitly protect silhouettes and held objects. Unchanged parts reuse the preceding level.

Initial thresholds are 12 and 28 blocks. A hysteresis of 2 moves outward transitions to 14 and 30 and inward transitions to below 26 and 10. The first threshold must exceed the margin and subsequent gaps must exceed twice the margin. The `geometry_lod.levels` report records retained source cubes, nonempty `exported_cubes`, `faces`, `parts`, `visible_parts` and incremental uncompressed `extra_bytes`.

Packet Native single items and animated PARTS select resources per connection. `geometry(viewer)` returns level, faces, switch count and reason. A level of −1 indicates another representation or an untracked viewer. Pass 0, 1 or 2 to `geometryLevel` to pin this instance for all PARTS viewers, then −1 to restore distance selection. Bukkit entities share level 0 and reject forced levels. FRAMES and RAY are separate representations. `native-motion.distance` continues to govern the pose schedule. Geometry changes preserve the clock and allocated part count.

## External plugin

Follow the [compile-only dependency instructions](plugin-api.md) for Paper, the matching ModelCore API and Composer if referencing its public module types. API major 2, revision 1. Include [ModelCoreProbe](../../examples/integration/ModelCoreProbe.java) and [RuntimePilot](../../examples/integration/RuntimePilot.java) in the caller. The probe works with early API 2 and delays adapter loading. Check service features, model nodes and each viewer's representation separately.

```java
var session = example.RuntimePilot.start(owner, viewer).orElseThrow();
// Use the saved session in later commands or events.
session.geometryLevel(1);
session.geometryLevel(-1);
session.restorePose();
session.pose();
session.close();
```

`start` attaches Pilot beside the player, turns the head 30°, raises the arm 90° and sends hand particles to this viewer. Keep a separate session per player and close it on exit or disable. For an existing `NativeDisplay` use the following calls.

```java
display.playAnimation("walk");
display.setBoneOverride("bone:head", BoneOverride.rotate(0, 1, 0, 1));
BonePose tip = display.bonePose("locator:hand_tip");
display.clearBoneOverride("bone:head");
```

- `runtime_bones` and `runtime_locators` require `native_motion: true` or `native_variant: "motion"`. Inspect `boneNodes()` for keys and write access. Ancestors and locators are read-only by default. Limits are 128 retained nodes and 64 parts, with 1 MiB of tracks, one million bone samples and four million cube samples across the Native bank. Separate control chains can increase the number of parts.
- `setBoneOverrides(Map)` validates the entire batch first. ADD uses parent-axis translation, right-multiplied rotation and multiplicative uniform scale. REPLACE changes only supplied channels. Translation permits ±256 author pixels per axis, nonzero xyzw quaternions are normalized, and scale ranges from 1/16 to 16. The accumulated scale ratio must stay within 1/256 to 256. Controlled chains require positive uniform scale. Unsupported global rotations, shear, singularities and nonfinite values fail. Overrides disable unsafe display width and height culling. Pure Ray and Mesh offer no bone writes.
- Active overrides route all viewers of that instance to PARTS. `preferredRepresentation` retains intent while `representation` reports the effective choice. Clearing restores eligible views at the current logical time. `bonePose` is immutable. Its row-major 3×4 `local` and `model` matrices use author pixels and `world` uses blocks. The last column locates the pivot or locator. The client may still be interpolating. `NativeSampler` remains an offline sample without instance corrections.
- Use the owning thread for displays, hosts and players. Pass immutable snapshots to background work. This example runs on the Paper main thread. Full Folia support is unverified. Existing configurations remain usable. Rebuild and redistribute the pack to enable new features. To roll back, restore the previous plugin, settings and complete set of five artifacts together and reconfirm the version on each connection.
