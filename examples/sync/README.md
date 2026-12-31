# 三个独立转盘

[English](README_EN.md) · [同步 API](../../docs/zh-CN/plugin-api.md#多模型动画同步) · [Java 示例](../integration/AnimationSyncExamples.java)

在仓库根目录使用 JDK 25，输出目录应为空或尚不存在。

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-api:compileIntegrationExamples :modelcore-plugin:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project examples/sync --output build/dial-example --profile native-only --jobs 2
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/dial-example
```

将输出部署到隔离测试服的 `plugins/ModelCore/generated/`，让观察者加载同一份 `ModelCore.zip`。在调用插件中编进 `AnimationSyncExamples.java`，通过 ModelCore 的公开 API 在 Paper 主线程调用。取三个同世界、已加载且横向相隔约 1.7 方块的位置。前两个显示可立即用以下代码创建。

```java
var scene = new example.AnimationSyncExamples.Dials(owner, "dials", atA, atB);
var group = scene.group();
```

1. 在后续 tick 读取 `group.snapshot().driver().position()`。自然运行至 1 圈时，`spin2` 对齐参考线，3 秒的 `spin3` 在半圈。以已发布位置判断边界，调度器之间的先后次序可能使计时器提前读到上一帧。
2. 让另一位已加载资源包的玩家加入。`group.setRate(.5)` 后运行至 1.25 圈，调用 `var c = scene.join(atC)`。5 秒的 `spin5` 首相位为 0.125，另外两个为 0.25 和 0.375。
3. 调用 `group.pause()`、`group.setRate(-1)` 和 `group.resume()`。反向运行后调用 `scene.changeRatio()`，第二个成员以当前相位为锚点变为 -0.25 倍。让第二位玩家先拉远到约 34 方块再返回。调用 `scene.removeFirst()`，其余两个继续播放。
4. 调用 `scene.manualProgress()`，再通过新的 `scene.group()` 分别传入 `setProgress(0)`、`setProgress(.3)`、`setProgress(1)`、`setProgress(.4)`。两个非循环片段应同时到达末端并返回 40%。每个操作间留出观察时间。
5. `scene.group().close()` 后用 `scene.display(1).playAnimation("spin3")` 验证独立播放，最后 `scene.close()`。调用插件停用时也要关闭场景。累计位移和自定义角度示例见同文件的 `distance` 与 `custom`。
