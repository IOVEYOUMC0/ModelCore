[简体中文](COMMANDS.md)

# ModelCore Commands

Commands are grouped by player previews, the model catalog, world displays and administration. Running `/modelcore` opens the model center.

## Player previews

Preview commands require `modelcore.preview`, granted to all players by default.

| Command | Purpose |
| --- | --- |
| `/modelcore preview` | Open the model center |
| `/modelcore preview menu [model-id]` | Model center |
| `/modelcore preview grid [model-id]` | Model gallery |
| `/modelcore preview chest [model-id] [animation]` | Chest preview |
| `/modelcore preview dialog [model-id] [animation]` | Vanilla Dialog preview |
| `/modelcore preview camera [model-id]` | Fixed large-model studio |
| `/modelcore preview player [outfit-id]` | Player preview |
| `/modelcore preview wardrobe [outfit-id]` | Wardrobe preview |
| `/modelcore preview stop` | Close the current preview |

The console names an online player before the optional model arguments.

```text
/modelcore preview camera <online-player> [model-id]
```

## Model catalog

| Command | Purpose |
| --- | --- |
| `/modelcore catalog list` | List model, animation and outfit IDs |
| `/modelcore catalog info <model-id>` | Show backend, animation timing, capabilities and Native budget |

## Model items

Model item commands require `modelcore.item`, which lets all players view components, images and
CraftEngine snippets by default. Both `get` and `give` create inventory items. Their additional
permissions default to operators. Players with `modelcore.item.give` can also target themselves.

| Command | Purpose |
| --- | --- |
| `/modelcore item get <model-id> [animation] [amount]` | Give yourself an animated item, with `modelcore.item.get` |
| `/modelcore item give <player> <model-id> [animation] [amount]` | Give an online player an item, with `modelcore.item.give` |
| `/modelcore item component <model-id> [animation]` | Print an Adventure component with hover details and copy action |
| `/modelcore item image <model-id>` | Print a ModelCore image component, a CE `<image:...>` tag and its `images` block |
| `/modelcore item ce <model-id>` | Print a static CraftEngine `item_model` definition |

CraftEngine's public `custom_model_data` processor is integer-based and cannot encode ModelCore's
animated colour carrier. `item ce` prints a static item model configuration snippet. Use
`item get/give` or `ModelCoreService.renderItem(...)` for dynamic animation.

## World displays

```text
/modelcore world place <model-id> [animation] [speed] [scale]
/modelcore world clear
/modelcore world clear all
```

Placing and clearing personal previews requires `modelcore.world`. Clearing every player's displays requires `modelcore.world.clearall`.

## Administration

| Command | Purpose |
| --- | --- |
| `/modelcore admin reload` | Reload the catalog, building first when the converter is enabled |
| `/modelcore admin convert` | Run the Java builder, validate the result and hot-reload it |
| `/modelcore help [group]` | Show the overview or a group help page |

Administrative commands require `modelcore.reload`. Tab completion only shows groups and arguments available to the sender.

## Implementation modules

- `ModelCoreCommand` handles grouped routing, permission filtering, help and completion.
- `PreviewCommand` handles model, player and outfit previews.
- `ItemCommand` handles render components, CraftEngine snippets and item distribution.
- `WorldCommand` handles world placement and cleanup.
- `AdminCommand` handles catalog reload, conversion, validation, resource-pack publication and hot reload.
