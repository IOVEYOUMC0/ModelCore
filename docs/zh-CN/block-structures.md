# 用方块纹理显示结构

[English](../en/block-structures.md) · [场景](scene-tutorial.md) · [编译目标](building.md#targets)

静态 Native 模型可引用客户端当前资源包里的 `minecraft:block/stone_bricks` 等纹理。替换玩家已加载的方块贴图也会改变模型外观。导出过程不需要原版客户端文件，不复制原版 PNG。它生成物品模型，可用于世界展示和普通物品格。Ray 大预览仍走独立数据图。

## 跑通示例

在仓库根目录用 JDK 25 执行。输出目录应当是新的，示例用 `CREATE_NEW` 保护已有文件。Linux 或 macOS 使用 `./gradlew`，并将 Java 类路径分隔符换成 `:`。

```powershell
.\gradlew.bat :modelcore-api:jar :modelcore-cli:jar
$api = 'api/build/libs/ModelCore-API.jar'
$cli = 'cli/build/libs/ModelCore-CLI.jar'
javac -proc:none -encoding UTF-8 -cp $api -d build/block-demo/classes examples/tutorial/BlockGallery.java
java -cp "build/block-demo/classes;$api" BlockGallery build/block-demo/project
java -jar $cli build --project build/block-demo/project --profile native-only --target 26.3 --output build/block-demo/pack
java -jar $cli check --target 26.3 --output build/block-demo/pack
```

[BlockGallery.java](../../examples/tutorial/BlockGallery.java) 生成 `blueprints/blocks/garden_wall.geo.json` 和 `garden_wall.ui.json`。把整个 `blocks` 目录放入自己的 ModelCore 工程，构建并让玩家加载匹配的包。用 `/mcore catalog info garden_wall` 查目录。第三方插件取得 [ModelCoreService](plugin-api.md) 后，在拥有位置的线程上创建并保存句柄。

```java
ModelDisplay wall = api.display(owner, location, "garden_wall",
    ModelDisplay.Renderer.NATIVE, DisplayAnimation.paused(0, 0), 1);
var icon = api.createItem("garden_wall", DisplayAnimation.paused(0, 0), location.getWorld());
// 展示会话结束或插件停用时释放
wall.close();
```

## 坐标、剔除和材质

- 用 `BlockStructure.Builder` 添加格子，或用 `BlockStructure.read(input, tiles, cell -> BlockStructure.STATIC)` 导入 Java 结构文件。输入流会关闭，支持原始及 gzip NBT，可用第四个参数指定从 0 起的调色板。体积上限 65,536 格，每轴最多 512，解压上限 8 MiB。不执行方块实体、命令和流体逻辑。
- 为每个非空气 ID 声明 `Tile`。实心用 `Layer.OPAQUE`，玻璃或有孔洞的材质用 `TRANSPARENT`。未映射的 ID 会按诊断用实心方块处理，应先检查 `compile().warnings()`。同一模板复用编译结果。只有共享运动骨骼和选择分组的两个不透明邻格会同时删掉内面。玻璃边界、独立运动和独立选择边界均保留。15 格示例墙从 90 面降到 62 面。
- `nativeGeometry(id, 16, resolver)` 只为保留的面调用 `resolver(state, face)`。按实际状态和面选择材质，例如竖直原木上下用 `minecraft:block/oak_log_top`。面上写 `material_instance`，侧车写 `{"backend":"native","native_block_textures":true}`。每个模型最多 256 个不同纹理，格式为 `namespace:block/path`，不带 `textures/` 和扩展名。`models-report.json` 中的 `native_block_textures` 是依赖清单。
- 仅处理显式全方块面。不会推演台阶、栅栏连接、植被染色、含水叠层、方块实体渲染或任意状态模型。需要这些几何时请提供显式模型。该开关不与 PNG、动画侧车、附件、材质覆盖、缩略图、二次剔除或 LOD 同用。原有 `geometry(...)` 自备图集方式仍可用。

## CraftEngine 自定义方块

ModelCore 核心不依赖 CE。可选调用方在确认 CE 启用、区块已加载后，在拥有方块的线程上用 [CraftEngineCells.read](../../examples/runtime-extension/CraftEngineCells.java) 读取注册 ID 和属性。未命中返回空。只把取得的不可变状态交给结构构建器。方块 ID 和实际贴图名称可能不同，需按 CE 配置建立对应关系。

1. [方块示例](../../examples/runtime-extension/blocks/resources/modelcore_inlay/configuration/blocks.yml) 使用 `demo:inlay` 和 `demo:block/inlay`。在独立环境将 `examples/runtime-extension/blocks/resources/modelcore_inlay` 放进 CE 的 `resources/`。先检查音符盒状态分配，避免与现有方块冲突。
2. 运行 `java -cp "build/block-demo/classes;$api" BlockGallery build/block-demo/project demo:block/inlay`，再对同一工程构建到新输出目录。多出 `custom_wall`。在 ModelCore 工程保留这组蓝图，用 [CE 合包流程](configuration.md) 或资源包栈同时提供物品模型和实际贴图。
3. 真实 26.3 测试中，放置的 CE 方块和结构中心显示相同的嵌件。客户端还显示了普通物品格里的两面墙。此例使用 `cube_all`。CE 自定义非立方几何不会被自动转换。独立校验只能检查依赖引用与模型，缺失贴图要检查玩家实际加载的整套资源。只有外部包管理器收到对应包的加载成功回执后，才调用 `confirmPack`。
