[简体中文](COMMANDS.md) | [English](COMMANDS_EN.md)

# ModelCore Commands

Independent modules route the root command. `/modelcore` without arguments opens the chest preview.

## Preview

Preview commands require `modelcore.preview`, granted to all players by default.

| Command | Purpose |
| --- | --- |
| `/modelcore menu [model-id]` | Model center |
| `/modelcore grid [model-id]` | Multi-model gallery |
| `/modelcore chest [model-id] [animation]` | Chest preview |
| `/modelcore dialog [model-id] [animation]` | Single-model Dialog preview |
| `/modelcore camera [model-id]` | Fixed large-model studio with four font buttons |
| `/modelcore player [outfit-id]` | Player and outfit preview |
| `/modelcore wardrobe [outfit-id]` | Player wardrobe |
| `/modelcore list` | List model, animation and outfit IDs |
| `/modelcore stop` | Close the current preview |

The console can name an online target after the mode:

```text
/modelcore camera <online-player> [model-id]
```

## World preview

```text
/modelcore world <model-id> [animation] [speed] [scale]
/modelcore world clear
/modelcore world clear all
```

Placing and clearing personal previews requires `modelcore.world`. Clearing every player's preview requires `modelcore.world.clearall`.

## Administration

| Command | Purpose |
| --- | --- |
| `/modelcore reload` | Reload the current catalog, or build and hot-reload when the converter is enabled |
| `/modelcore convert` | Run the configured offline builder, validate and hot-reload new artifacts |
| `/modelcore help` | Show the grouped command summary |
| `/modelcore help preview` | Complete preview command help |
| `/modelcore help world` | World-preview help |
| `/modelcore help admin` | Administration and conversion help |

Administrative commands require `modelcore.reload`. The root command no longer requires preview permission globally, so an administrator responsible only for reload or world preview can use that module. Tab completion hides groups and commands the sender cannot use.

## Plugin modules

- `ModelCore` handles only Bukkit enable/disable and event delegation.
- `ModelCoreCommand` is the root router for module dispatch, grouped help and permission-aware completion.
- `PreviewCommand` owns catalog, animation, Dialog, studio, gallery and player previews.
- `WorldCommand` owns placement, limits, animation, speed and scale arguments.
- `AdminCommand` owns reload, convert, staged artifact installation, hot reload and resource-pack publishing.
- `ModelCoreRuntime` owns the hot-replaceable catalog, preview sessions, world displays, external API and event lifecycle.
- `ModelCoreStorage` centralizes data-folder, active-catalog and generated-output resolution.
