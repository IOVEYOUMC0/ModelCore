# 原版 Native 发光纹理

[English](README_EN.md) · [模型选项](../../docs/zh-CN/models.md#native-light) · [Java 示例](../integration/RuntimeExtensions.java)

在仓库根目录用 JDK 25 构建到空目录。示例使用三盏同色的灯，全部由一个静态物品展示。

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-api:compileIntegrationExamples :modelcore-plugin:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project examples/native-light --output build/native-light --profile native-only --target 26.3 --jobs 2
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/native-light
```

将构建目录部署到隔离服的 `plugins/ModelCore/generated/`，按[部署说明](../../docs/zh-CN/configuration.md)选择 `converter.enabled: true`、`profile: native-only` 和匹配的目标。加载 `ModelCore.zip` 并按发包方式确认资源。启用 `modules.api` 和 `modules.world-displays`。把示例类编入第三方插件，在 Paper 主线程按已加载的 `Location at` 和调用插件 `owner` 执行。

```java
WorldDisplay strip = example.RuntimeExtensions.lamps(owner, at);
strip.brightness(new org.bukkit.entity.Display.Brightness(0, 0));
```

在暗处从正面观察。三盏灯分别采用环境光、`light_emission: 7` 和前后两面的 `render_mode: emissive`。从斜侧面看，最后一盏的侧壁依然随环境变暗。转到另一面时左右顺序可能相反。调用 `strip.brightness(null)` 恢复世界光照，结束时调用 `strip.remove()`。

对照 [lamps.bbmodel](pack/lamps.bbmodel) 和 ZIP 内的 `assets/modelcore/models/item/demo_lamps.json`。3 个源盒子导出为 4 个元素，光照下限按源顺序为 0、7、0、15，零值省略。第三个盒子的两组面互不重叠。全部 18 个面共用一个静态图集。此效果不向周边方块投光。
