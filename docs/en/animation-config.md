# Configure animation layers and events

[简体中文](../zh-CN/animation-config.md) · [Clip pages, LOD and bones](runtime.md) · [Plugin API](plugin-api.md) · [Runtime extensions](runtime-extensions.md)

## Try Signal

Open the [complete configuration](../../examples/actor/pack/gallery.json), [skeleton](../../examples/actor/pack/actor.geo.json) and [ten source clips](../../examples/actor/pack/actor.animation.json). Use the Ray model `actor` for menu previews and `actor.native` for world displays or bindings. Trigger `attack` while the host walks. The right arm should swing without restarting the leg cycle. At 0.40 seconds the subscriber should receive `attack_hit` with the world pose of `weapon_tip`. The example deals no damage.

From the repository root, use JDK 25 and an empty output directory separate from any running server.

```powershell
.\gradlew.bat :modelcore-cli:jar
$cli = "cli/build/libs/ModelCore-CLI.jar"
java -jar $cli diagnose --animations --project examples/actor --model actor
java -jar $cli build --project examples/actor --output build/actor-check --jobs 2
java -jar $cli check --output build/actor-check
```

`diagnose` attempts every source clip, including excluded clips. Inspect `selection_issues`, `failed` and each clip's `via` field. Building and verifying the artifacts also checks the state graph, locators and Native limits. Find `actor.native` in `models-report.json` and check that `capabilities.runtime_animation` is `true`. Deploy the complete set from the same build using the [configuration and pack guide](configuration.md).

## Choose a backend and clips

Use a model entry in `pack/gallery.json`, or a sidecar at `models/<name>.ui.json`. Blueprints also support an adjacent `.ui.json`. This sidecar enables the controller for a Native model with `idle` and `attack`. The calling plugin controls playback.

```json
{
  "backend": "native",
  "native_motion": true,
  "animation_import": "selected",
  "animation": "idle",
  "animations": ["attack"],
  "runtime_animation": {"enabled": true}
}
```

- Runtime animation is off by default. For a dual build, replace the first two fields with `"backend":"ray","native_variant":"motion"`. Ray, item and menu previews use the build-time baseline. Native instances evaluate live expressions, layers and bone overrides on the server, switching to PARTS when necessary.
- `animation_import` defaults to `strict`. In `selected` mode, clips referenced by states and markers join the playback list. Use full, case-sensitive source names. If you omit `animation` and have runtime references, selection uses the first such reference for slot zero. Specify the first clip explicitly when order matters.
- `import_clips` replaces `animation` and `animations` with an explicit allowlist. It must include every state and marker reference. Above 16 clips add `"clip_page_size":16`. Each page holds 1–16 clips and a library can contain up to 256. A state layer may use clips from multiple pages. Paging without `import_clips` selects the entire library. Each runtime clip needs a positive duration of at most 3600 seconds. Use `error` for `missing_bones`, `invalid_tracks` and `invalid_clips`.
- The full skeleton and locators must fit within 128 nodes combined. `runtime_bones` grants API write access. Geometry LOD also protects explicit `runtime_bones`, `runtime_locators` and their ancestors. Local scale must be positive, uniform and at most 64. The product along a parent chain must be between 1/4096 and 4096. Dynamic visibility and mirrored scale are unsupported.

## Declare inputs

Declare up to 64 entries in `runtime_animation.variables`. Use lowercase letters, digits and underscores, up to 64 characters. A name cannot start with a digit. Each instance has its own values. Plugins update a batch using short names. Expressions read `v.offset` or `variable.offset`.

```json
{
  "offset": {"type": "number", "min": -60, "max": 60, "default": 0, "persistent": true},
  "armed": {"type": "boolean", "default": false}
}
```

Numbers default to 0 in the range −65536 to 65536. Custom bounds must each have an absolute value below 1000000. Boolean values are 0 or 1 in expressions and API updates. `persistent` defaults to false. Opting in allows a persistent binding to include the variable. The caller must also enable persistence on the binding. Playback positions, subscriptions and past hits are never stored as variable values.

| Input | Units and defaults without a host |
| --- | --- |
| `q.anim_time`, `q.life_time`, `q.delta_time` | Current clip time, instance lifetime and step length in seconds. A normal step is 0.05 seconds |
| `q.ground_speed`, `q.vertical_speed` | Blocks per second, default 0, reset on teleport |
| `q.health`, `q.max_health` | Health and maximum health, both default to 20 |
| `q.is_on_ground`, `q.is_sneaking`, `q.is_sprinting`, `q.is_swimming`, `q.is_riding` | Only the ground flag defaults to 1 |
| `q.head_y_rotation`, `q.head_x_rotation` | Head yaw and pitch in degrees, default 0 |

`q.` is short for `query.`. Keyframes, source `blend_weight`, state `weight` and transition `when` accept bounded Molang expressions. Signal uses `query.health / query.max_health * 40 + variable.offset` for its head. Health 10/20 with offset 5 yields 25°. Health 20/20 with offset 0 yields 40°.

Explicit `molang` parameters keep their build-time values in source clips. Remove or rename a fixed parameter or editor placeholder that collides with an instance variable. Expressions can assign `t.` temporaries and source-local values. They cannot write to declared external variables. Unknown queries, scripts, external functions and random functions are rejected. Expressions are limited to 1024 characters and an expansion cost of 512. The per-clip cost limit is 65536. Inspect `controller.snapshot().faults()` and `diagnostic()` after a runtime error.

## Combine layers

`masks`, `layers` and `markers` under `runtime_animation` are optional. With no layers, an instance starts with one `base` track. A plugin can replace it or add tracks using `controller().play(...)`. With layers, each starts at its `initial` state and the state machine reserves the layer IDs. Use controller methods to switch clips on these instances.

| Setting | Behavior |
| --- | --- |
| `masks.<name>` | Select bones or subtrees with `include` and `include_subtrees`, then apply `exclude` and `exclude_subtrees`. Omitting both inclusion lists starts with the entire skeleton. Use unique names, stable IDs, node keys or full paths such as `/root/body/right_arm`. Ambiguous or missing selectors and empty masks fail the build |
| `layers[]` | Each layer needs a unique `id`, an `initial` state and `states`. Optional fields are `mask` and integer `priority`, which defaults to 0 and ranges from −32768 to 32767 |
| `states.<name>` | `{}` is an empty state. Use `clip` for the action. `loop` accepts `true` or `"loop"`, `false` or `"once"`, and `"hold"`. Looping is the default. `speed` ranges from 0.001 to 16 and `weight` from 0 to 1. Both default to 1 |
| `transitions[]` | Specify `from` and `to`. `from:"*"` matches any eligible state. Conditions include `trigger`, `when` and `"on":"finished"`. A completion rule needs an explicit source state with a non-looping clip |
| Timing | Both states and rules accept `min_hold`. The longer value wins. A rule's `cooldown` limits how soon that same rule can fire again. Both range from 0 to 3600 seconds. `fade` ranges from 0 to 60 seconds. All three default to 0 |

The controller checks layers and then rules in descending priority, preserving declaration order for ties. Triggers participate in the next unpaused logical step. Identical pending inputs coalesce. Each trigger is consumed once or expires. States are interruptible by default. `interruptible:false` blocks normal exits. A rule with `interrupt:true` can bypass this restriction and the minimum hold. `exclusive:true` stops other tracks and locks other layers. `terminal:true` prevents automatic exits. Use `force` to lock a layer in a chosen state, `release` to restore its initial state, or `reset` to restart the controller.

Signal starts walking above 0.15 blocks per second and returns to idle below 0.08. This avoids flicker near the threshold. The `breathing` layer adds upper-body movement. The `action` layer controls the right arm on `attack`. A `hurt` trigger can interrupt it. The `life` layer takes exclusive control on `death` and holds the last frame. Smaller models can omit unused states and their transitions.

Poses mix from lower to higher priority. A mask only affects keyed channels. The default `blend:"weighted"` normalizes consecutive weighted tracks at equal priority per channel and keeps the lower pose's contribution when total weight is below 1. `override` interpolates toward the target. `additive` applies displacement, local rotation change and positive scale ratio relative to bind. It right-multiplies the current local rotation by the rotation delta. Manual bone overrides apply after mixing and before parent composition. Limits are 64 masks, 8 layers, 64 states and 256 rules per layer.

## Events and artifact updates

Under `runtime_animation.markers`, list events by full clip name. This entry adds a hit notification to `attack`.

```json
{
  "attack": [
    {"time": 0.40, "id": "attack_hit", "locator": "weapon_tip", "payload": {"hand": "right"}}
  ]
}
```

- `time` is measured in clip seconds and includes both endpoints. `kind` defaults to `marker` and also accepts `sound` or `particle`. The optional `locator` must resolve to a locator. `payload` is a JSON object of up to 1024 bytes in compact UTF-8.
- Gecko supports `timeline`, `sound_effects` and `particle_effects`. Blockbench supports `timeline`, `sound` and `particle` channels in `animators.effects.keyframes`. Timelines accept identifiers only. Sound and particle data use an `effect` ID. Subscribers decide how to present these records. Keep file paths, network addresses and executable scripts out of effects.
- Events at the same time retain their individual sequence numbers, with source entries before configuration entries. Matching IDs still produce separate notifications. Avoid defining the same hit in both places. Extra source clips used for compile-time blending do not dispatch separate events. Each library permits 4096 configured events and 4096 source events, with a combined limit of 4096 per clip.
- Fading-out tracks stop dispatching future events. Pausing, read-only sampling, viewer changes and seeking do not replay missed notifications. Structural changes requested in callbacks wait for the next safe boundary. Delivery guarantees apply within the current process and playback generation.
- The server report stores local keyframes, variables, events and state definitions. Allow up to 2 MiB per page and 4 MiB in total for a paged library. Rebuild and verify after changes. Moving a marker on an existing clip invalidates the cache and updates the report while the client ZIP can remain identical. After changing the skeleton, clip selection, textures or baseline pose, compare pack hashes and update clients accordingly. Check instance and subscription validity after reload.

Run `RuntimeAnimationTest` for both input formats, clip pages, invalid state graphs, keyframe jumps, caching and corrupted artifacts. `MolangRuntimeTest` covers expression boundaries and read-only snapshots.
