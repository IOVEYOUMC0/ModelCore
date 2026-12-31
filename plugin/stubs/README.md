# CraftEngine 接口桩

[English](README_EN.md) · [文档目录](../../docs/zh-CN/README.md)

插件用非传递的 `compileOnly` 引用真实的 `net.momirealms:craft-engine-core:26.12`。Gradle 已排除旧的 core 接口桩，仅保留原有的 [Bukkit 工作流事件](net/momirealms/craftengine/bukkit/)本地签名。CE 与接口桩都不进入发布 JAR。服务器可独立运行 ModelCore。

## 构建与测试

在仓库根目录使用 JDK 25。只打包时运行第一条命令。修改接口签名后还要运行第二条，核对真实 CraftEngine 类。

```powershell
.\gradlew.bat :modelcore-plugin:jar
.\gradlew.bat :modelcore-plugin:test
```

Linux 和 macOS 使用 `./gradlew`。[Gradle 配置](../../build.gradle)将 `stubs` 编译到独立的源集，主代码用 `compileOnly sourceSets.stubs.output` 引用。默认插件输出为 `plugin/build/libs/ModelCore.jar`。用 `jar tf plugin/build/libs/ModelCore.jar` 检查，应该能找到 `lab/modelcore/CraftEngineShaders.class`，不应包含 `net/momirealms/` 下的类。

[plugin/build.ps1](../build.ps1) 只调用 `:modelcore-plugin:jar`，随后覆盖 `plugin/ModelCore.jar`。如果仓库根目录有 `build/paper-libs/`，脚本会把它作为 `-PpaperLibs` 传给 Gradle。`-Jdk` 设置 `JAVA_HOME`，`-Server` 和 `-Jimfs` 仅发出兼容性提示。脚本不会搜索 CraftEngine 缓存、再次编译或执行测试。

## 实际用到的接口

[plugin.yml](../src/plugin.yml) 通过 `softdepend` 声明 CraftEngine。[ModelCore.onLoad()](../src/lab/modelcore/ModelCore.java) 检测到它时，才会通过 [CraftEngineShaders](../src/lab/modelcore/CraftEngineShaders.java) 注册 `modelcore:shaders`。工作流用到的签名包括 `PackWorkflow`、`ConfigSection` 和 `AsyncResourcePackGenerateEvent`。更新签名时只保留调用所需的声明。

Gradle 测试使用 `testImplementation` 的 `net.momirealms:craft-engine-core:26.12` 和 `testRuntimeOnly` 的 `net.momirealms:craft-engine-bukkit:26.12`。首次解析需要能访问依赖仓库，离线构建需有对应缓存。

- [CraftEngineTest](../test/CraftEngineTest.java) 由 [StandaloneTest](../../gradle/test/StandaloneTest.java) 发现。它用真实工作流类解析步骤，通过模拟的上下文处理内存中的资源包。
- 世界展示的发包适配器 [CraftEnginePackets](../src/lab/modelcore/CraftEnginePackets.java) 在运行时通过反射查找接口。[CraftEnginePacketsTest](../test/CraftEnginePacketsTest.java) 检查绑定、用户缺失和提交次数。
- [CraftFurnitureTest](../test/CraftFurnitureTest.java)验证注册、CE 真实元素解析、条件、键冲突和提供方契约。详见[家具接入](../../docs/zh-CN/runtime-extensions.md)。

这些测试都不会启动游戏服务器。部署前按[兼容性说明](../../docs/zh-CN/compatibility.md)核对版本、参考提交、许可及用途，再按[构建说明](../../docs/zh-CN/building.md)核验目标制品。外部参考源码只供查阅。
