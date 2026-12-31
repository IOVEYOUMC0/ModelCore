# Match the server, client and build

[简体中文](../zh-CN/compatibility.md) · [Documentation](README.md)

For dynamic Ray menus, 3D tooltips or Ray world displays, use a 26.3 server and client with `mixed`. For world displays alone, build `native-only` separately for each of the [14 targets](building.md#targets). Match `converter.target` to the server release. Check each release even when two share a resource pack format.

The [block wall](block-structures.md) passed Native build and validation separately for all 13 targets from 1.21.5 through 26.4. There is an additional 26.4.1 target. Each ZIP has one target. This fixture covers cubes, texture references and adjacent faces. Older versions restrict element angles and axes. Dynamic Ray menus, Ray world displays, the Mesh experiment and Shader Composer have a 26.3 adapter only. Native-only packs can include static thumbnails.

## Plugin and Java

| Server | Build and verification |
|---|---|
| Paper 1.21.5 through 1.21.11 | `-PpaperBaseline=1.21.11` produces Java 21 artifacts with `api-version` 1.21.5. All seven releases passed server checks without players. The 1.21.5 run also covered Bukkit entities |
| 26.1 | Client resource export only |
| Paper 26.1.1, 26.1.2, 26.2, 26.4, 26.4.1 and Purpur 26.3 | Default Java 25 artifacts built against Paper 26.3.build.175-stable with `api-version` 26.1. Each passed server checks without players. The 26.4 run also covered Bukkit entities |
| Folia | The [test plugin](folia-scheduling.md) permits a restricted virtual Native PARTS path. Scheduler simulation and a two-region run on 26.3-31 are recorded. The [release descriptor](../../plugin/src/plugin.yml) omits `folia-supported` and `supportsFolia()` returns `false` |

Server checks without players covered packet codecs, following a host, pause and resume, identical-content reloads and cleanup. Build with JDK 25. Use `paperBaseline` for plugin and API dependencies and `--target` for resource formats. See [Building](building.md).

Versions 1.21.5 through 1.21.8 may lack Dialog or text image APIs. [Compatibility tests](../../plugin/test/PreviewCompatibilityTest.java) simulate missing Dialog, Adventure image and player head classes separately. These gaps affect interactive previews. Check the Native lifecycle, catalog and available text commands independently.

## Recorded client sessions

| Client or pairing | What the session covered |
|---|---|
| Matching vanilla clients on Paper 1.21.11-133, 26.2-135 and 26.4-71 | Native 0, 1, 100 and 250 foxes, separate menu thumbnails, private displays and cleanup. OpenGL on 1.21.11 and Vulkan on 26.2 and 26.4. No Ray adapter tested on these versions |
| Paper 26.3-175 | OpenGL and Vulkan runs covering separate menus, tutorials, driving, private previews, vanilla and optional CE block walls |
| Vanilla 1.21.5 and 1.21.8 | Single-player automation displayed the whole model and ten parts, checked two fin poses, texture flipbooks and removal. Continuous interpolation over a server connection remains unverified |
| Paper 26.2 with a matching OpenGL client and Paper 26.4.1 with a matching Vulkan client | One automated player per run with a preinstalled Native-only pack confirmed through the API. Placement, poses, movement, reload, hide, restore and removal |
| Vanilla 26.3 | OpenGL and Vulkan captures with [historical pose comparisons](research.md). Each graphics API has its own control |
| Purpur 26.3 | [Revision 7](reports/compiler-rev-07.md), [revision 8](reports/compiler-rev-08.md) and the [moving model measurements](performance.md) list their client and server builds and conditions |

To repeat a visual check, use a fixed camera on the [vanilla bench](../../tools/client/README_EN.md). Capture the empty scene, two poses, the scene after closing the chest and the final clear. Single-player scenes do not exercise plugin buttons or remote packets. Test human input, protocol proxies, other drivers and unlisted combinations separately.

## Shader packs, Sodium and conflicting resources

- **Iris installed, shader pack off.** Verify that the ModelCore core shaders are active before testing Ray. Mesh also needs [vertex subgroup support](rendering.md). Sodium 0.9.2 was part of the combination below. Other versions need separate verification.
- **Third-party shader pack on.** With 26.3, OpenGL, Iris 1.11.7 and Sodium 0.9.2, eight packs displayed the Native lantern and manta. Enable `TRANSLUCENT_ENTITIES` in Bliss to see the translucent strip against the sky and `SHADOW_ENTITIES` in Solas for entity shadows on the ground. See the [eight captures](../compiler/iris-native.jpg), [option pairs](../compiler/iris-options.jpg) and [pack versions](reports/compiler-rev-07.md).
- **A box with shaders on.** A [separate experiment](../compiler/archive/shader-grid.png) exposed the Ray proxy in all eight packs, with `selected=true` and `fallback=false`. This set did not test Mesh or GUI views. [Build a Native variant](rendering.md#shader-box). The standalone `tools/iris_ray.py` example is for a dedicated experimental shader pack.
- **Several resource packs override the same core shader.** Run [Shader Composer](building.md) `check` on the 26.3 module and destination resource pack. Back up the input and verify a new output. Composer handles core shader files. It cannot add model intersections and shadow passes to arbitrary Iris packs. The lightmap alpha experiment is off by default and still needs OpenGL and Vulkan client checks.

On 26.3 OpenGL, the world Ray model appeared on vanilla, Sodium alone and Iris with shaders off. BSL v10.1.8 and Complementary Reimagined r5.10 exposed a black proxy for the Ray rover. Native and the tested chest remained visible. All five sequences completed with warnings in the strict log checks. Use `/mcore render status trail_rover` and select `compatibility` manually. The server cannot infer the client’s shader settings from this plan.

## Check a vanilla client archive

Run this from the repository root. Replace `CLIENT.jar` with a local vanilla client path. Use a new report filename.

```text
java -jar composer/build/libs/ModelCore-Composer.jar probe --client-jar CLIENT.jar --report probe.json
```

The [probe](../../composer/src/lab/modelcore/composer/ClientProbe.java) checks the version and format and compares 24 shader and 9 class fingerprints in the [reference list](../../composer/src/adapters/26.3.sha256). It also lists observed inputs and class markers. Exit codes are 0 for a match, 1 for a mismatch and 2 for an argument or execution error. Follow a static match with a game test.

The 26.3 sample matched format 97.1. The 26.2 `item.vsh` lacked `UV3`. Of 24 shader files, 16 differed and 8 were missing. The 26.4.1 sample used format 104.0 and had 10 changed shader files. Its `text.vsh` showed `AFFECTED_BY_FOG_AND_LIGHT` without the old `IS_GUI` and `IS_SEE_THROUGH` markers. Editing the pack format alone will not port these programs.

## Optional CraftEngine integration

| Task | Integration |
|---|---|
| Send virtual displays | `display-transport: auto` can use CraftEngine packets. Paper and Bukkit paths remain available without it |
| Compose a resource pack | With CraftEngine installed, the `modelcore:shaders` workflow calls Composer. See [interfaces and 26.12 test dependencies](../../plugin/stubs/README_EN.md) |
| Define a static image or item | Load the `images` entry from `/modelcore item image post_fox` in CraftEngine first. `/modelcore item ce post_fox` generates a static `item_model` |
| Animate an item | Use [item commands](commands.md) or `renderItem`. Static pictures and integer `custom_model_data` cannot carry ModelCore animation color tags |
| Bind a whole piece of furniture | `blueprint: modelcore/demo_rotor` uses the existing CE host. Other providers keep their prefixes |
| Show several models at once | `type: modelcore:model` creates an independent display per element. Requires private packet delivery |

The furniture bridge compiles against the public CraftEngine 26.12 API. Isolated runs used Purpur 26.3 and CraftEngine 26.12-SNAPSHOT with immediate and delayed loading. The 26.12.2 check covered source signatures only. Restart the server after changing registrations or replacing plugin JARs. See [examples](runtime-extensions.md) and [test coverage](reports/runtime-extensions-2026-12-29.md).

In an existing CraftEngine resource pack workflow, put the following step after `validate` and before `optimize` and `zip`. It needs a generated pack directory. These integrations work without ProtocolLib or PacketEvents.

```yaml
- type: modelcore:shaders
  on-conflict: fail
```

The [workflow](../../plugin/src/lab/modelcore/CraftEngineShaders.java) prefers the validated live module. For manual deployment, place `ModelCore-module.zip` beside the TSV in `plugins/ModelCore/catalog/` or the legacy data root. Wait if the published artifacts are still being validated. Native-only modules skip composition. The default `fail` stops on unresolved conflicts. With `skip` the workflow can continue without the injection. With `partial` it requests partial composition. Inspect the final ZIP and game view in both cases. Set `adapters` to a list of adapter files and `libraries` to a local library directory for compilation checks.

Interface tests cover a limited set of plugin combinations. When merging packs, record the included ModelCore version and follow the [confirmation process](configuration.md) for each connection.
