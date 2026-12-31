# 旋转挂点和独立家具元素

[English](README_EN.md) · [运行时扩展](../../docs/zh-CN/runtime-extensions.md) · [Java 示例](../integration/RuntimeExtensions.java)

在仓库根目录使用 JDK 25，选择空目录或新目录。

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-api:compileIntegrationExamples :modelcore-plugin:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project examples/runtime-extension --output build/rotor-example --profile native-only --jobs 2
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/rotor-example
```

先在无 CraftEngine 的隔离 Paper 测试服部署 ModelCore。把输出放进 `plugins/ModelCore/generated/`，加载对应的 `ModelCore.zip`，检查日志已选择 Paper packets。将 [RuntimeExtensions.java](../integration/RuntimeExtensions.java) 编入调用插件。资源就绪后在 Paper 主线程执行，`a` 和 `b` 是两位观察者。

```java
var scene = new example.RuntimeExtensions(owner, at, new ItemStack(Material.DIAMOND));
var hideB = scene.hideBadge(b);
```

1. 底层 `spin` 持续转动，`hinge` 仅混合旋转，`tab` 通过弹簧响应输入，`tip` 上有钻石。A 看到钻石，B 看不到。
2. 第四个逻辑 tick 调用 `scene.tilt(false)` 打断过渡，`scene.readWorld(out)` 将挂点写入 12 个 double。用 `scene.driveTab(10)` 和 `scene.resetTab()` 控制弹簧。
3. `var liftA = scene.showLift(a)` 单独替换 A 的动作。跨几个 tick 后先 `liftA.close()`，B 应继续隐藏附件。再 `hideB.close()`，两人恢复到相同外观。用 `scene.mount(child, ModelAttachment.Ownership.BORROW)` 测子模型，关闭返回的槽后应能独立控制子模型。最后关闭场景和借用的子模型。
4. 可选 CE 验证时，在停服状态将 [craftengine 目录](craftengine/pack.yml)作为独立资源包放入 `plugins/CraftEngine/resources/modelcore_demo/`。完整重启并检查两项注册日志。按 CE 的放置方式分别使用 `demo:rotor`、`demo:assembly` 的 `ground` 变体。用 `RuntimeExtensions.setHostedTilt(api, hostUuid, "rotor")` 单独控制后者的旋转元素。`gated` 变体只显示给具备 `modelcore.example.view` 权限的玩家。撤销权限、切换 `empty`、卸载或移除后检查两端显示和 `hostedModels`。
