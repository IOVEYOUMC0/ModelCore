# Feature switches and reloads

[简体中文](../zh-CN/modules.md) · [Full configuration](configuration.md) · [Commands](commands.md) · [Runtime API](runtime-extensions.md) · [Emission and module tests](reports/native-modules-2026-12-29.md)

New installs put CE switches in [settings/craftengine.yml](../../plugin/src/settings/craftengine.yml). The main file can override individual keys. Reload validates every file, on Paper applies switches, [named profiles and render preferences](configuration.md) and lists any keys still awaiting a restart.

Edit `plugins/ModelCore/config.yml`. Existing installations can omit new keys. The [bundled defaults](../../plugin/src/config.yml) enable all switches except `converter.enabled`. Platform support, installed plugins, model resources and permissions still apply.

## Operator workflow

1. With `modelcore.reload` permission, run `/modelcore admin modules` to see disabled switches and the active display transport. `/modelcore admin status` also reports bindings and instance counts.
2. Merge the example below into existing sections. Use `/modelcore admin modules reload` to apply switches, profiles and render preferences. This leaves the deployed catalog and pack in place. `/modelcore admin reload` applies switches first, then compiles or reads the manual catalog according to the new converter setting. If the following catalog validation fails, the previous catalog stays live and the applied switches stay in effect.
3. Check completion, module status and feature queries in the calling plugin. Acquire new handles after re-enabling a feature. Changes to paths, targets, budgets, `display-transport` and other settings require a server restart.

```yaml
modules:
  items: false
  channel-mixing: true
  bone-springs: false
converter:
  enabled: false
craftengine:
  packets: false
```

Use YAML booleans. An empty file, duplicate keys, unknown entries under `modules` or quoted strings such as `"false"` fail validation and leave the previous state intact. File reads and template preparation run on the worker. Retry after a busy conversion or reload finishes. Registrations and object cleanup run on Paper's main thread. The Folia test build applies switches at startup only.

## Disabling a feature

| Key | Effect |
| --- | --- |
| `modules.preview` | Unregister preview events, end open interactions and remove the `preview` command. Isolated sessions receive `RELOADED`. |
| `modules.catalog` | Remove the `catalog` command. Other consumers keep access to the shared index. |
| `modules.world-displays` | Remove world commands and listeners. Release command and plugin placements, followers and entity bindings. Persistent declarations can be explicitly reclaimed later. Private CE hosts continue independently. |
| `modules.items` | Remove `item`, reject item factories and retire standalone playback. GUI slot writes return `STALE`. Existing item copies stay with their recipients. |
| `modules.templates` | Remove template commands and release the registry and image descriptors. Re-enabling validates definitions first. Messages and basic tooltips remain available. |
| `converter.enabled` | Remove source queries, scans, trial builds, imports and conversion. Manual deployments, catalog validation and inspection remain available. `prepareBones` needs a matching source project and an enabled converter. |
| `modules.api` | Unregister `ModelCoreService` from Bukkit, retire third-party displays, groups and isolated previews, and reject pending display jobs. A valid CE host can recreate displays whose handles were exposed. Internal commands and CE keep the shared runtime. |
| `modules.animation-sync` | Close groups, bindings, listeners and owned drivers. Bound displays hold their current pose. Re-enabling creates a fresh sync service. Requires `modules.api`. |
| `modules.bone-points` | A. Invalidate live points and stop live queries. New offline samplers omit points. Previously delivered immutable resource snapshots remain usable. Mounts and physics retain their internal skeleton. |
| `modules.attachments` | B. Release runtime slots and items, detach `BORROW` children and retire `TRANSFER` children. Compile-time composition remains intact. |
| `modules.channel-mixing` | C. Stop tracks with nonempty `Channels` lists and release their transitions. A synchronized masked base is also unbound. Regular tracks, declared bone masks and automatic states continue. |
| `modules.viewer-appearance` | D. Revoke connection-specific layers, release mirrors and attachment copies, and restore the current base representation. |
| `modules.bone-springs` | E. Release springs and clear offsets. Re-enabling loads compiled `runtime_springs` defaults. Recreate any temporary springs in the calling plugin. |
| `craftengine.packets` | On a compatible packet path, detach the CE sender and deliver via Paper with the same entity IDs. Re-enabling attempts to bind CE again. Bukkit entities are unaffected. |

## CraftEngine registrations

With CraftEngine installed, `craftengine.model-provider`, `craftengine.furniture-elements` and `craftengine.shader-workflow` register the `modelcore/` blueprint prefix, `modelcore:model` element and shader workflow respectively. These are independent startup registrations. CE has no matching live unregister operation. Changing any of them rejects the entire switch reload, names the affected keys and requests a full server restart. The running catalog and other switches stay intact. To apply other switches first, restore the current registration values in the file. A CE reload cannot replace a server restart.

## Third-party plugins

Listen for Bukkit `ServiceRegisterEvent` and `ServiceUnregisterEvent` or resolve the service from `ServicesManager` before creating a display. Discard withdrawn registrations. Re-enabling exports a new service object. Use `features()` for available entry points, then `runtimeSupport` for the specific model, representation and transport. Handle empty optionals, `UNSUPPORTED` and retired resources. To resume a clock after shutdown, keep a checkpoint in advance, then use a fresh driver and the current models.
