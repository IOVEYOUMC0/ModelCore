# Three independent dials

[简体中文](README.md) · [Sync API](../../docs/en/plugin-api.md#multi-model-animation-sync) · [Java example](../integration/AnimationSyncExamples.java)

Use JDK 25 in the repository root and a new or empty output directory.

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-api:compileIntegrationExamples :modelcore-plugin:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project examples/sync --output build/dial-example --profile native-only --jobs 2
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/dial-example
```

Deploy the output under `plugins/ModelCore/generated/` on an isolated test server. Have viewers load the same `ModelCore.zip`. Include `AnimationSyncExamples.java` in a consuming plugin and call it on the Paper main thread. Choose three loaded positions in one world about 1.7 blocks apart horizontally.

```java
var scene = new example.AnimationSyncExamples.Dials(owner, "dials", atA, atB);
var group = scene.group();
```

1. On subsequent ticks read `group.snapshot().driver().position()`. At one natural source cycle, `spin2` lines up with its reference mark and the three-second `spin3` is at half a turn. Use the published position because a timer can run before the corresponding display tick.
2. Join with a second viewer who loaded the pack. Call `group.setRate(.5)`, then `var c = scene.join(atC)` at 1.25 cycles. The five-second `spin5` starts at 0.125 while the others are at 0.25 and 0.375.
3. Call `group.pause()`, `group.setRate(-1)` and `group.resume()`. During reverse playback, call `scene.changeRatio()`. The second member anchors its new -0.25 ratio at the current phase. Move the second viewer about 34 blocks away and back. Call `scene.removeFirst()`. The remaining two keep playing.
4. Call `scene.manualProgress()` and use the new `scene.group()` for `setProgress(0)`, `setProgress(.3)`, `setProgress(1)` and `setProgress(.4)` on separate steps. The two non-looping clips should reach the end and return to 40% together.
5. After `scene.group().close()`, call `scene.display(1).playAnimation("spin3")` to check independent playback. Call `scene.close()` when done or when the owner disables. See `distance` and `custom` in the same file for cumulative distance and custom angle input.
