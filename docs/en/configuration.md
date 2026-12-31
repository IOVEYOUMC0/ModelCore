# Configure the server and deliver the pack

[简体中文](../zh-CN/configuration.md) · [Documentation](README.md) · [Runtime extensions](runtime-extensions.md)

The first start creates `plugins/ModelCore/config.yml`. Decide who delivers the pack before changing the file. Use `/modelcore admin modules reload` for [feature switches](modules.md), named profiles and render preferences on Paper. `/modelcore admin reload` applies switches before processing the catalog. Other configuration changes require a server restart.

| Workflow | Configuration | How to check readiness |
|---|---|---|
| [Local trial](getting-started.md) | `converter.enabled: false` and a manual `models.tsv` | `UNMANAGED` allows ordinary previews. Check the local ZIP yourself |
| ModelCore sends a download request | Enable conversion and set `converter.resource-pack.url` | Wait for `SUCCESSFULLY_LOADED` on this request |
| Another plugin delivers or merges packs | Enable conversion and leave the URL empty | Call `confirmPack` after the manager verifies loading on this connection |

## Deploy a complete project

Merge this override into the root config.yml. Replace the example URL with a public HTTP(S) address, preferably HTTPS. Host the ZIP yourself. For an external pack manager, set the URL to `""`.

```yaml
converter:
  enabled: true
  project-root: "project"
  profile: mixed
  target: "26.3"
  resource-pack:
    url: "https://example.invalid/ModelCore.zip"
```

1. Put each model and its matching `.ui.json` under `plugins/ModelCore/project/blueprints/`. Alternatively, point `converter.project-root` at a project containing `pack/gallery.json` and all files it references. Relative paths start at the plugin data folder. A blank path uses that folder.
2. Restart. Run `/mcore pack scan`, `/mcore pack check` and `/mcore pack build` in order. Wait for each to finish. `check` runs a trial build. `build` validates and replaces the entire deployment. `import` also requires at least one standalone blueprint.
3. The default destination is `plugins/ModelCore/generated/`. For a CLI deployment, stop the server and install all five files from one build there. Keep the sources for future conversions. The plugin validates the deployment on startup. Copying only `models.tsv` loses the capabilities, geometry and motion tracks in `models-report.json`, the `build.json` receipt and both ZIPs. Keep unrelated files out of `generated/`.
4. Serve this exact `ModelCore.zip` from the download URL. Publish before players join or serve the deployed file directly. Reserve `ModelCore-module.zip` for the composer. Check the SHA-1 of the bytes a player downloads in case a CDN still serves the previous version. `resourceVersion()` identifies the ModelCore ZIP by its SHA-1.
5. Rejoin with a matching client, check for `LOADED` from `packState(player)` and try `/modelcore catalog info post_fox` and a preview. If the URL was stale during delivery, correct it and rejoin. Repeating `build` can reuse an unchanged deployment and request.

An external manager should capture the current version and player connection when it requests a pack. Record which ModelCore build a merged pack includes. Call `confirmPack(player, version)` only on the matching success event. Discard stale callbacks after a replacement or reconnect. Confirmation fails for the built-in URL workflow, a disconnected player or a mismatched version. See the [plugin API](plugin-api.md).

## Defaults and tuning

### New installs and upgrades

New installs use `layout-version: 2` in [config.yml](../../plugin/src/config.yml). Startup creates missing settings files and keeps existing ones. A value in the main file overrides the matching leaf of a settings file. Sibling keys remain in effect. Merge examples into the existing mappings. Duplicate keys fail validation.

| Path relative to the plugin data folder | Contents |
| --- | --- |
| [config.yml](../../plugin/src/config.yml) | Layout, modules, `converter.enabled` and language |
| [settings/rendering.yml](../../plugin/src/settings/rendering.yml) | Display transport, network ranges and batching, API quotas and Native sampling |
| [settings/pack.yml](../../plugin/src/settings/pack.yml) | Target, project, cache, build limits, publication and delivery |
| [settings/craftengine.yml](../../plugin/src/settings/craftengine.yml) | Optional workflow, provider, furniture elements and CE packet delivery |
| `project/blueprints/`, `project/templates.yml` | Model sources, sidecars and templates. A full project can also include `pack/`, `models/` and `fashion/` |
| `catalog/` | Manually installed `models.tsv` and matching `ModelCore-module.zip` |
| `generated/`, `cache/models/`, `messages/` | Replaceable five-file deployment, rebuildable cache and translation overrides |

An unversioned installation keeps its single file, sources at the data root and default `.model-cache`. No files move automatically. Manual loading prefers `catalog/models.tsv` and falls back to the root TSV. Manual CE composition reads the module only beside the selected TSV. A validated live module takes priority. Check the actual paths with `/mcore admin paths`.

For a manual upgrade, stop the server, keep the old file and models, merge switches and language into the new main file and place each setting in its matching file. To keep the old paths, explicitly set `project-root: ""` and `cache-directory: ".model-cache"`. Restart and run `/mcore pack scan`. A missing settings file during reload, invalid type or overlapping output path rejects the entire switch change. Registered CE behaviors require a restart.

### Packet visibility and batching

Edit these defaults in `settings/rendering.yml`. Restart for global distance and bundle changes. Inspect `/mcore admin status rendering`.

```yaml
network:
  render-mode: quality
  player-render-mode: true
  bundle-size: 2048
  max-distance: 0
  max-vertical-distance: 0
  hysteresis: 2
```

Ranges measure the player's position against the model origin. Both spherical radius and independent height difference accept 0 to 4096 blocks. Zero disables the corresponding filter. The exit margin of 0 to 64 blocks applies only to connections already seeing the model. With radius 8 and margin 2, a model appears within 8 blocks and disappears beyond 10. Returning to 9 blocks after removal keeps the model hidden until the viewer comes within 8. Chunk tracking, pack readiness and per-viewer visibility still apply. Allow room for large models and offset anchors.

`bundle-size` accepts 1 to 4096 messages. It caps merging adjacent updates for the same audience. Individual model updates stay atomic and can exceed this soft limit. The vanilla protocol limit remains 4096. Bukkit tracks real entities directly. Native sleep and geometry LOD use their own distance settings.

### Set a model’s visibility range

Choose `quality`, `performance` or `compatibility` in `network.render-mode`. Set `player-render-mode: false` to lock the server choice. Check the effective mode and fallback reasons with [player render commands](commands.md). Add profiles at the top level of `settings/rendering.yml`. This example limits the rover’s packet audience.

```yaml
render-profiles:
  vehicle:
    models: [trail_rover]
    max-distance: 96
    max-vertical-distance: 48
    hysteresis: 6
```

These values illustrate the syntax. Resolution checks the instance selection, exact physical ID, ID without the `.native` suffix and finally global settings. Each omitted limit inherits the global value. List each physical ID only once, with up to 128 profiles. Chunk tracking, audience rules and budgets still apply.

On Paper, use `/mcore admin modules reload` for profiles and mode settings, then inspect `/mcore admin status rendering`. Invalid profiles or removing a profile explicitly used by a live instance blocks the change. Restart for global range or bundle settings. The Folia experiment also requires a restart for profile changes.

### Runtime limits

- `display-transport` controls world displays. `auto` tries CraftEngine packets, Paper packets and then Bukkit entities. `packet` requires packet support. `bukkit` forces real entities. See [World displays](world-displays.md).
- The [switch reference](modules.md) covers disabled commands, service lifetimes and active sessions. `craftengine.shader-workflow` controls startup registration. A live change to this or either furniture registration with CraftEngine installed rejects the whole reload and requests a restart. `craftengine.packets` can switch the sender between CE and Paper during operation.
- When CraftEngine is installed, `craftengine.model-provider` registers the `modelcore/` blueprint prefix and `craftengine.furniture-elements` registers the `modelcore:model` element. Toggle them independently and restart. Elements need private packet delivery. The shader workflow and packet integration remain independent.
- `craftengine.max-pending` limits new targets to 1–16384. `craftengine.checks-per-tick` limits updates, creations and liveness checks separately to 1–1024 per step. Larger budgets reduce cleanup delays during mass variant changes. See [Runtime extensions](runtime-extensions.md).
- `api` counts real and virtual parts per plugin and globally. Displays larger than `max-culling-extent` in blocks skip frustum culling. Animated Native displays also have per-model and total entity limits.
- `native-motion` defaults to 10 updates per second nearby, half that beyond 24 blocks, and suspension beyond 48 blocks with 2 blocks of hysteresis. Keep `hysteresis` below one quarter of `distance`. A zero `adaptive-error-mrad` disables additional throttling. When enabled, `max-interval` limits the gap in ticks. `shared-movement` is experimental on 26.3 with Paper packets.
- Match `target` exactly to the server release. Use `mixed` only for 26.3 and `native-only` for other [targets](building.md#targets). Ranges are 1–16 for `jobs`, 64–65536 for `memory-mb`, 900–8192 for `ray-steps` and 10–3600 for `timeout-seconds`. The memory budget is an estimate. Cancellation is cooperative and blocking calls can outlast the deadline.
- Resolve `cache-directory` from the plugin data folder independently of the project root. Keep `output-directory` a direct child of the data folder, separate from inputs and caches. `prompt` supplies the client prompt. `force` makes the pack required.
- Set `language.locale` to `en` or `zh_cn`. Edit `en.yml` or `zh_cn.yml` under the relative `language.directory`. Keep the `{name}` or `<arg:name>` placeholders. Local keys take priority, followed by bundled translations, Simplified Chinese and finally the key. Some older commands and screens still use fixed Chinese text. Use `/modelcore admin template reload` to reread the language file along with [templates](templates.md).

## Recover from failed deployments

With conversion off, `admin reload` reads the manual catalog and `admin convert` is unavailable. With it on, both commands build the entire project. Run one trial, query or deployment at a time. Correct the reported error and retry without clearing the cache. A validation failure before publication leaves the running version in place. An incomplete deployment at startup can leave players waiting for validation. Restore a complete backup or rebuild it. An individual download failure after publication does not roll back the server.

The initial manual catalog starts in `UNMANAGED` mode. Reloading the same catalog can preserve that state. Reloading a changed TSV assigns a `catalog-` version followed by the TSV SHA-256 and can leave players in `WAITING`. Have the external manager verify and confirm the new pack. On a test server without a manager, stop the server, install the matching catalog and client ZIP, then start it again.
