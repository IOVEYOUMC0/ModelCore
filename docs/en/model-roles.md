# Model roles, batch preflight and machine parameters

[简体中文](../zh-CN/model-roles.md) · [Mappings and assets](../../examples/roles/templates.yml) · [Plugin example](../../examples/integration/RoleExample.java) · [Part picking](part-interaction.md) · [Chest preview](menu-preview.md)

## Run the four examples

Use Java 21 or newer from the repository root. The default mixed pack targets a vanilla 26.3 client. Three original worker rigs and a pot with a hinged lid, contents and steam each have a Ray entry and a Native motion variant.

```sh
java -jar cli/build/libs/ModelCore-CLI.jar roles --project examples/roles
java -jar cli/build/libs/ModelCore-CLI.jar build --project examples/roles --output build/roles-demo
```

Use the same project's `templates.yml` on the server and follow the [deployment guide](building.md). Reacquire roles and refresh bindings after a template or catalog change. Check for API 2 revision 4 and `MODEL_ROLES`. Enable `modules.api` and `modules.templates`. Moving points also need `modules.bone-points` and an exported Native skeleton.

## Resolution

1. In `templates.yml`, keys under `role-defaults` are project-relative directories ending in a slash. Parents apply first. Matching preview templates with role fields apply next in template ID order, using the model ID from the default variables. Entries under `roles` keyed by model ID take precedence. Nested maps merge and lists replace. Each logical model resolves to one role.
2. A slot accepts a full path with an optional leading slash, a canonical key, a unique short name or an ID. Ambiguous names produce candidate paths. Attachment offsets are in local blocks, rotations are XYZ angles in degrees and scale is uniform. Regions use author pixels relative to the pivot, independently of item placement.
3. Slots are optional by default. Actions are required by default. Missing requirements disable the role only. Inspect `ready()` and `issues()`. The first unique match in `clips` wins. The earliest matching marker supplies a cue in seconds. If missing, `fallback-phase` multiplies the actual clip length. With neither source the action is unavailable. A fallback time never emits a synthetic gameplay event.
4. Use `api.role(id)` for deployed templates or `api.role(id, mapping)` for a Java map with the same fields. Both share the CLI resolver. The CLI groups source results by logical model, reports geometry, animation and behavior independently, and suggests nodes. The runtime checks exported points, pages and markers. A point present in the source may have been omitted at export.

| Logical model | Hand or slot | Action | Cue |
| --- | --- | --- | --- |
| maid_a | body/right_arm/grip | harvest | impact at 0.55 s |
| maid_b | Body/RightArm/ItemR | hoe_use | impact at 0.55 s |
| maid_c | ri_tlm_item_right | alternate swing | fallback at 55% |
| pot | bowl | fill and raise_lid | caller progress |

For authorized BM or MEG exports, provide a generic ModelCore manifest and policy. Run `import --format manifest --project DIR --policy FILE --output NEW_DIR --roles TEMPLATE_FILE`. Read `preflight` in the JSON output. The importer preserves originals and leaves the decision to install any suggestion to the author. Source-specific scripts and gameplay stay with the caller. Imported directories use `blueprints/model-<id>/`.

## Project one state into a display and a menu

```java
var role = api.role(display.modelId()).orElseThrow();
if (!role.ready()) {
    owner.getLogger().warning(role.modelId() + " " + role.issues());
    return;
}
var state = role.parametersState().set("progress", 0.65)
    .set("lid_open", true).item("contents", food);
var world = state.project(display);
var limitations = world.apply();
var page = new MenuPreview.Page(role.modelId()).frame(state.frame());
```

Keep the state on the owner thread. Call `apply()` after each batch of changes and read the per-field limitations. Call `world.close()` to release its tracks, attachments and optional sync group. A null item clears the slot. Items and menu frames are copied. Pass `state.frame()` to the menu handle's `update` method for a read-only refresh. For a visibility flag such as `steaming`, install a removable layer with `world.show(owner, player, priority)` and refresh its handle with `update(state.appearance(), priority)`.

| Path | Behavior |
| --- | --- |
| Native PARTS | With runtime_animation enabled, scalars and switches seek separate paused tracks silently. The author controls clip, layer key and priority. Item mounts and viewer layers require their modules and packet transport. |
| Native FRAMES | For a discrete closed loop, set progress before calling `state.projectLoop(display, sync, owner, groupId, "progress")`. Choose viewers with `display.representation(player, FRAMES)`. Incompatible loops, missing frames or live corrections reject binding. |
| Ray or single-clip carrier | One paused action, selected by `menu: true` then priority. State retains other inputs. Native supports 3D attachments and node masks. The menu uses a generated thumbnail when the requested dynamic preview is unavailable. |

Call `state.inspect(display, kind)` for a capability result and reason. Ray needs a matching client pack. Standalone Ray accepts explicit fixed regions only. Use a Native logical instance to retain moving points across compatible visual changes. Rebind to the new role if a replacement skin changes the skeleton's point names.

The caller in `RoleExample.Operation` keeps a single operation clock and one consumed flag across skin, LOD and viewer changes. When using authored events instead, filter subscriptions by instance and playback generation. Choose a single trigger source. Previews do not run gameplay logic.
