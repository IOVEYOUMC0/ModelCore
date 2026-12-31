# ModelCore commands

[简体中文](../zh-CN/commands.md) · [Documentation home](README.md) · [Getting started](getting-started.md)

Run `/modelcore` in game to open the model center. If the menu is unavailable, this command lists the catalog. Use `/modelcore help [group]` for help. Tab completion filters suggestions by permissions and available views. Replace `<...>` with required arguments and `[...]` with optional ones. Omit the brackets and leave off the leading `/` at the console.

`/mcore` is an alias for `/modelcore`. Enter `mcore` at the console to see the available groups. Help and Tab completion account for permissions, switches and the active transport.

## Packs and diagnostics

With `modelcore.reload`, check the project and output paths with `/mcore admin paths`. Use `/mcore admin status rendering` to inspect transport, bundle size, visibility limits and Native motion budgets. The Folia test build retains its existing restrictions.

Enable `converter.enabled`, then run `/mcore pack scan`, `/mcore pack check [id]` and `/mcore pack build` in order. Only the last step replaces the entire deployment. `pack import` also publishes the whole project and requires a standalone blueprint. Use `pack clips`, `pack nodes` and `pack pose` for source queries. Arguments match their existing `admin` forms below. `pack build` maps to `admin convert`. All previous grouped commands remain available.

## Player render preferences

On Paper, menus require `modelcore.preview` and the menu feature. Private world previews require `modelcore.world`, the world module, packet transport and a confirmed pack on this connection. The preference lasts for the current connection. Shared displays and explicit renderer selections retain their own settings.

| Command | Purpose |
|---|---|
| `/mcore render status [id]` | Show the default and current mode. With an ID, inspect each available target, actual representation, reasons and recovery. Shader status is unknown |
| `/mcore render quality` | Prefer Ray where available |
| `/mcore render performance` | Prefer Native for private displays with a Ray fallback. Prefer static gallery cards |
| `/mcore render compatibility` | Require Native for private displays. Look for a fixed menu thumbnail and report any limitations |
| `/mcore render menu post_fox` | Open a menu. Use the arrow and compass to rotate a dynamic portrait |
| `/mcore render show post_fox idle` | Start a private preview. The action is optional |
| `/mcore render stop` and `/mcore render reset` | Stop the private world preview and restore the server preference, respectively |

Owners can lock the mode in [settings/rendering.yml](configuration.md). The experimental Folia build disables this command group.

## Player previews

Previews and catalog queries require `modelcore.preview`, granted to all players by default. The server must support the view and the player must have loaded the current pack. Use the main Ray entry for GUI previews in the 26.3 `mixed` example. Run `/modelcore catalog info post_fox`, check for `gui` and `idle`, then try `/modelcore preview camera post_fox`. The animated Native variant `post_fox.native` is for world displays only.

| Command | Purpose |
| --- | --- |
| `/modelcore preview` | Open the model center or report why it is unavailable |
| `/modelcore preview menu [model-id]` | Model center |
| `/modelcore preview grid [model-id]` | Model gallery |
| `/modelcore preview chest [model-id] [animation]` | Chest preview |
| `/modelcore preview dialog [model-id] [animation]` | Vanilla Dialog preview |
| `/modelcore preview camera [model-id]` | Fixed large-model studio |
| `/modelcore preview player [outfit-id]` | Player preview |
| `/modelcore preview wardrobe [outfit-id]` | Wardrobe preview |
| `/modelcore preview stop` | End your interaction and close the preview chest. Press Esc if the dialog remains open |

Players can only open previews for themselves. Use `/modelcore preview post_fox idle` as a shortcut for `/modelcore preview chest post_fox idle`. Spell out `chest` if the model ID matches a view name or `stop`. Only `chest` and `dialog` take an animation argument.

At the console, put the online player's full name after the view name. Replace `Alex` in the examples below. Ask the player to confirm the model appeared even if the server reports that it sent or queued the request. Only the player can use `preview stop`.

```text
modelcore preview camera Alex post_fox
modelcore preview chest Alex post_fox idle
```

## Model catalog

Players and the console can query the active catalog. Both `/modelcore catalog` and `/modelcore catalog list` show the same list. Use `admin scan` to find unpublished sources.

| Command | Purpose |
| --- | --- |
| `/modelcore catalog list` | List model, animation and outfit IDs |
| `/modelcore catalog info <model-id>` | Show the item model key and animation timing. A compiler report adds the backend, capabilities and Native budget |

## Model items

All item commands require `modelcore.item`. By default, everyone can view components, images and CraftEngine snippets. `get` and `give` each require an additional permission granted to operators by default. Players with `modelcore.item.give` can also target themselves.

| Command | Usage |
| --- | --- |
| `/modelcore item get <model-id> [animation] [amount]` | Give yourself an animated item. Players only, requires `modelcore.item.get` |
| `/modelcore item give <player> <model-id> [animation] [amount]` | Give items to an online player by full name. Requires `modelcore.item.give` |
| `/modelcore item component <model-id> [animation]` | Print an Adventure component with hover details, a copy action and the static item definition. The carrier is paused at the first frame. The console needs a loaded world |
| `/modelcore item image <model-id>` | Print a static image tag and an `images` block. Servers with Adventure sprite support also print the component |
| `/modelcore item ce <model-id> [animation]` | Print a static CraftEngine `item_model` definition. The optional animation only checks that the name or index resolves |

### Amounts and retries

The default animation index is 0. The amount defaults to 1 and accepts integers from 1 to 99. Supply the animation before the amount. `/modelcore item get post_fox 5` looks up animation 5. To get 5 items, use `/modelcore item get post_fox idle 5`.

If only 3 items fit, the command reports 3 delivered and 2 left over. The player keeps the delivered items. The server neither drops the rest nor queues them for later. Make room and run `/modelcore item get post_fox idle 2`. Repeating the original request for 5 would give the player 3 extra items.

At the console, use `modelcore item give Alex post_fox idle 5`. With region scheduling active, only the console can submit a cross-region delivery. The recipient's scheduler runs it. If the player disconnects first, the request may expire. Check the inventory before retrying a delivery with no confirmation. Successful delivery does not confirm the client has loaded the pack.

Grouped Native motion uses multiple parts and cannot run on a standalone item. Use `/modelcore world place` or [`ModelCoreService.placeNative(...)`](world-displays.md).

### Static CraftEngine images and items

You can print the snippets without installing CraftEngine (CE). Use `item image` for chat, lore and GUI titles. Check for `text_image` in a compiled catalog. For a manual catalog, check that the pack contains a standalone PNG. You can send the Adventure image component directly once the player loads the ModelCore resource pack.

Run `/modelcore item image post_fox` to use the fox in CE text. The sample tag is `<image:modelcore:item/post_fox>`. The following CE configuration uses the bundled resource. Manual catalogs can map aliases to different resources, so use the path returned by the command.

```yaml
images:
  modelcore:item/post_fox:
    file: modelcore:item/post_fox.png
    font: modelcore:images
```

Make `assets/modelcore/textures/item/post_fox.png` available to the CE pack build, register the image in CE, then rebuild and [distribute the pack](configuration.md). Once players load it, use the tag in text parsed by CE. Neither Paper nor the vanilla client parses that tag on its own.

`item image` uses a static texture. `item ce` defines a static `paper` item. An integer `custom_model_data` value cannot encode the animation clock that ModelCore writes to `custom_model_data.colors[0]`. To animate the item, use `item get`, `item give` or [`ModelCoreService.renderItem(...)`](plugin-api.md).

## World displays

```text
/modelcore world place <model-id> [animation] [speed] [scale]
/modelcore world follow <model-id> [idle] [walk] [scale]
/modelcore world follow <model-id> <animation> - <scale>
/modelcore world clear
/modelcore world clear all
```

Players need `modelcore.world`, granted to operators by default. Players who have loaded the current pack can create up to 16 previews in total across `place` and `follow`. Running `world clear` or disconnecting removes the caller’s previews in both modes. Players and the console also need `modelcore.world.clearall` for `world clear all`. This permission defaults to operators too. The command removes everyone's command previews and leaves other plugins' API displays, inventory items and preview screens alone.

- `place` positions a model in front of you. Speed defaults to 1. Choose `0` (paused), `0.25`, `0.5`, `0.75`, `1`, `1.5`, `2` or `3`. Supply the animation and speed before the scale, as in `/modelcore world place post_fox idle 1 0.5`.
- `follow` tracks your position and yaw 1.5 blocks to your side at foot height. Clips loop at normal speed. Omit the animation to use index 0. Supply one clip to loop it continuously. To set the scale as well, put `-` in the walk slot, as in `/modelcore world follow post_fox idle - 0.5`. Following ends on a world change or an unloaded destination chunk.
- With two clips, the model starts idle, walks on horizontal movement and returns to idle when you stop. Export two distinct clips with unique names. Use clip names or indexes starting at 0. Use an index for names containing spaces or a walk clip named `-`. See the [movement thresholds](world-displays.md#switch-between-idle-and-walk-as-the-host-moves).
- Scale defaults to 1 in both modes and accepts 0.1 through 16 with up to three decimal places. Choose the backend by its full catalog ID. Test animated Native playback with `/modelcore world follow post_fox.native idle walk 1.5`. On this entry you can also use indices `0 1`. Try `/modelcore world place brass_skiff.native cruise 1 0.75` to see the skiff cruising.

## Administration

Players and the console need `modelcore.reload`, granted to operators by default. Before querying sources, testing builds or publishing, enable `converter.enabled` in `plugins/ModelCore/config.yml`, match `converter.target` to the server version and restart if the target or profile changed. For a switch-only change, run `/modelcore admin modules reload`. Set `converter.profile` to `mixed` for a mixed 26.3 pack. Use `native-only` on other supported versions. A blank `converter.project-root` uses `plugins/ModelCore/`.

| Command | Purpose |
| --- | --- |
| `/modelcore admin scan [page]` | List source IDs, backends and paths and refresh source ID completion. Skips model and image decoding |
| `/modelcore admin clips <id> [page]` | List source clips before selection and bone binding to help choose actions from a shared library |
| `/modelcore admin nodes <id> [page]` | Read the model and attachments and list bone and locator selectors |
| `/modelcore admin pose <id> <clip-or-> <seconds> <node>` | Show source visibility and model-space position in author pixels. Use `-` for the primary clip |
| `/modelcore admin check [id]` | Build and validate in temporary storage, then discard the result. An ID limits the build to one source and its paired variant and skips outfits |
| `/modelcore admin import` | Require a model under `blueprints/` and validate and publish the **entire project** |
| `/modelcore admin convert` | Build, validate and publish the entire project. Also works with just `models/` or `pack/gallery.json` |
| `/modelcore admin modules [reload]` | Report disabled switches and transport. Add `reload` to [apply switches](modules.md) without changing the catalog |
| `/modelcore admin reload` | Apply switches, then convert if enabled or reload the manual `models.tsv` catalog |
| `/modelcore admin status [animation]` | Count managed bindings, Native instances, charged parts and active runtime controllers. On Paper, add `animation` for the first eight [controller snapshots](animation-runtime.md). The [Folia test build](folia-scheduling.md) reports regional counters to the console |
| `/modelcore admin inspect <id> [scale] [clip]` | Read geometry, logical displays, dimensions, probe error and warnings from the active validated report. Defaults to scale 1 and all clips |
| `/modelcore admin diagnose cost start [ticks]`, `cost top [metric]`, `cost clear` | [Sample cost by owner](scene-components.md) for 1–1,200 ticks, default 200 |
| `/modelcore admin diagnose <player> <model-id> [instance] [details] [--clip <name>] [--view <parts\|frames\|ray>]` | Check model visibility without changing runtime state. Shows the first blocker and next step by default |
| `/modelcore admin compat <player> <model-id> [clip]` | Invite the player to a temporary private Native display trial |

`scan`, `clips` and `nodes` show 10 entries per page, starting at 1. `pose` takes finite nonnegative seconds
and accepts spaces in the final node argument. `inspect` accepts a clip name or an index starting at 0.
Scale and clip only change the reported bounds in blocks. Manual catalogs lack a report for `inspect`.
Wait for each background operation to finish before starting another query or build.

`admin reload` leaves `config.yml` and the active templates unchanged. Wait for compilation, validation and installation to finish. If validation fails, correct the inputs and try again. After publishing, confirm that players loaded the new pack. Switching deployments clears existing command previews.

### Diagnose model visibility

On Paper, players and the console with `modelcore.reload` can diagnose an online player. The Folia test build does not expose diagnosis or trials. Model IDs and clip names come from the published catalog. Omit the instance to check resources, modules and capabilities, including the current resource pack receipt. To select a live display, use the short identifier from Tab completion (`d-` followed by 12 hexadecimal characters) or the UUID of an existing display part. Use Tab again after a display is recreated.

Administrators can also check the current model for themselves from the model center. The result appears in chat. `catalog info` and `admin status` link to the same command.

```text
/modelcore admin diagnose Alex post_fox --clip idle
/modelcore admin diagnose Alex post_fox d-0123456789ab details --view frames
```

Replace `Alex` with the player's full name and the sample identifier with an identifier from Tab completion. Use `--clip` to check that a clip was published. Use `--view` with an instance to check whether the requested representation is available for its current action. Both options leave playback and rendering unchanged. Use double quotes around a clip name that contains spaces, for example `--clip "walk cycle"`. The default `post_fox` sample omits `native_frames`, so `--view frames` can demonstrate an unavailable representation.

Add `details` to see who manages pack delivery, the expected and deployed version digests and the latest receipt. With an instance selected, the report also shows its effective representation, fallback reason, chunk delivery, display transport and audience isolation. It separates server observations from inferred or unknown results. Display transport is reported separately as Bukkit entities, Paper packets or CraftEngine packets. The report omits signed URLs, absolute paths, raw UUIDs, private player configuration and audience lists.

`LOADED` means that the server has a successful receipt or an external confirmation for the current resource version and connection. `UNMANAGED` leaves the client's pack state unknown. Pack receipts and server delivery records cannot show what the client drew or whether it is running Iris.

### Run a private Native trial

If the current pack has been confirmed and a player still sees a proxy box, an administrator can invite them to a trial on Paper. For example, with the 26.3 `mixed` sample published and its Native variant for `post_fox` available, run the following command.

```text
/modelcore admin compat Alex post_fox idle
```

When the invited player clicks to start, the server places a temporary display in front of them and sends it only to that connection. Animated Native resources use `PARTS`. Static Native resources use a single item display. Once the player has seen the test, they can use the separate confirmation button to remember the preference for this connection.

After confirming, players with `modelcore.world` can start another private test with `/modelcore compat show post_fox idle`. Use `/modelcore compat reset` to clear the preference and end the trial. Disconnecting or disabling the world displays module also clears the preference. Invitations expire after 60 seconds and displays last up to 30 seconds. Existing displays and other players' views stay unchanged.

The world display module must be enabled. The trial requires confirmation of the current pack, a compatible Native resource for the selected action and packet transport that can isolate the connection. The Bukkit entity path refuses the trial so private content stays private. Native model availability and eligibility for a private trial are separate checks.

### Manage templates

These three commands also require `modelcore.reload`. You can use them with conversion disabled.

| Command | Purpose |
| --- | --- |
| `/modelcore admin template reload` | Reread the current language file, `templates.yml` at the project root and `templates/images/` in the background. Wait for the completion message |
| `/modelcore admin template list` | List loaded template IDs |
| `/modelcore admin template info <id>` | Resolve the template with default variables and query its model ID, canvas dimensions, model size and background and foreground layer counts |

If template validation fails, the previous templates remain active. A missing `templates.yml` loads an empty list. Language changes take effect before template validation. `info` neither checks that the model has been published nor opens a preview. If you change images or layout settings used to generate fonts, follow the [template guide](templates.md) to rebuild and distribute the pack, then refresh the templates.

To complete a loaded template ID, type a space after `/modelcore admin template info` and press Tab.

### Import an animated model

The repository includes three `.bbmodel` files with matching `.ui.json` files in [the sample blueprint directory](../../blueprints/wayfarers/). If the 26.3 `mixed` project uses the repository root, run the commands below directly. For a separate project, copy all three pairs to `blueprints/wayfarers/`. The [default gallery](../../pack/gallery.json) contains `[]`. Keep each ID in one place. Query sources by their main IDs and inspect `.native` variants after publication.

```text
/modelcore admin scan
/modelcore admin clips post_fox
/modelcore admin nodes post_fox
/modelcore admin pose post_fox sniff 0.5 bone:head
/modelcore admin pose brass_skiff cruise 0.5 bone:rudder
/modelcore admin pose tide_coffer open 1 locator:lid_handle
/modelcore admin check post_fox
/modelcore admin import
/modelcore admin inspect post_fox.native 1 walk
```

`check` can populate the cache. `import`, `convert` and converter-enabled `reload` can skip rebuilding after checking all inputs and deployed artifacts. See [configuration and pack delivery](configuration.md) and [attachments and clip selection](models.md).

## Implementation modules

- [`ModelCoreCommand`](../../plugin/src/lab/modelcore/ModelCoreCommand.java) handles grouped routing, permission filtering, help and completion.
- [`PreviewCommand`](../../plugin/src/lab/modelcore/PreviewCommand.java) handles model, player and outfit previews.
- [`ItemCommand`](../../plugin/src/lab/modelcore/ItemCommand.java) handles render components, CraftEngine snippets and item distribution.
- [`WorldCommand`](../../plugin/src/lab/modelcore/WorldCommand.java) handles placement, following and cleanup.
- [`AdminCommand`](../../plugin/src/lab/modelcore/AdminCommand.java) handles administration and query results. [`ConverterService`](../../plugin/src/lab/modelcore/ConverterService.java) runs queries, test builds and pre-publication checks on a worker.
