# Trail Rover

[简体中文](README.md) · [Examples](../README_EN.md) · [Blueprint](../../blueprints/wayfarers/trail_rover.bbmodel) · [Export settings](../../blueprints/wayfarers/trail_rover.ui.json)

The fourth default blueprint uses revision 12. The filename and public ID are `trail_rover`. The embedded Blockbench project name, texture names, UUIDs, geometry and all 12 actions are preserved. Keep the single source under blueprints. Both plugins use the deployed ModelCore catalog.

## Run

Use JDK 25 at the repository root and choose a fresh output directory. Skip the pack build if the matching default deployment is already available.

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-plugin:jar :modelcore-api:sceneInspectorJar
.\gradlew.bat -p examples/trail-rover-plugin jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project . --output build/rover-demo
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/rover-demo
```

Follow [Getting started](../../docs/en/getting-started.md) for the 26.3 mixed pack and matching catalog. The inspector and driving plugins are optional and independent.

| Goal | Entry point |
| --- | --- |
| Open the left door | `/modelcore preview chest trail_rover door_left` |
| Play a world animation | `/modelcore world place trail_rover.native drive` |
| Select different components | Install [SceneInspector](../../docs/en/scene-inspector.md). Run `/inspectrover door` and `/inspectrover wheels` on separate players. |
| Drive manually | Install [TrailRover](../../docs/en/scene-motion.md). Run `/rover spawn` and `/rover ride` on level ground. |

## Why revision 12

The file has 892 cubes, four seat locators and 34 groups. Excluding the hidden hitbox leaves 891 exported cubes. Revision 12 adds a separate 64×32 emissive texture and more detail over revision 11. The main image is 512×352. The panel, window, handle and mirror share `rover_root/chassis/body/door_l`. They move together. The sidecar maps their geometry UUIDs to `panel`, `glass`, `handle` and `mirror` under `visual_components`. The Ray menu can select the handle independently while it follows the door bone.

`trail_rover` is the Ray menu entry. `trail_rover.native` supplies 16 rigid parts and four seat locators. At 24 blocks with two blocks of hysteresis, the face count drops from 4,379 to 4,147. Forty plane elements are one-sided. The exported clips are `idle`, `drive`, `wheel_left`, `wheel_right`, `door_left` and `door_right`. Exporting all twelve with the current runtime controls exceeds the Native sample budget.

## Regression

```powershell
$env:MODELCORE_TRAIL_PACK = (Resolve-Path build/rover-demo).Path
.\gradlew.bat :modelcore-plugin:test --tests "*MenuPreviewsTest.sceneComponents*" --tests "*RuntimePipelineTest.realTrailRover*"
python tools/bench/scene_gpu.py build/rover-demo build/rover-visible
```

Without the environment variable the tests stage this pair in a temporary project. The benchmark requires the [offscreen environment](../../docs/en/ray-patch.md) and writes `comparison.png` and `report.json`. See [capabilities and measurements](../../docs/en/scene-components.md).

### Differences between the Java and Python encoders

Run `python -X utf8 tools/java_equivalence.py --java-dist build/rover-demo --strict` from the repository root. This also checks the other three models and the outfits.

The first strict comparison failed. Early samples had 16 colour, 16 blend, three depth and two normal discrepancies, with overlapping counts. All four default models now return `strictMatch=true`. Across 178 rover poses the maximum pose and corner errors were 0.04562 and 0.04624 data units.

An independent check kept the same 36,450 rays and 10,634 shared hits. The last correction removed one Java/Python discrepancy in each steering direction and added none. Comparing against unquantised source geometry still flags 21 edge samples, down from 23. Agreement between encoders does not guarantee an exact match with the source. See [performance and regression notes](../../docs/en/performance.md).
