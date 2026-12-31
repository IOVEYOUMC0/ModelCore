# 按服务端和客户端版本选制品

[English](../en/compatibility.md) · [文档目录](README.md)

要用动态 Ray 菜单、三维提示卡或 Ray 世界展示，选 26.3 服务端和客户端，使用 `mixed`。只需要世界展示时，可为[支持的 14 个目标](building.md#targets)分别构建 `native-only`。`converter.target` 要与服务端版本一致。同一资源包格式下的两个版本也要分别校验。

从 1.21.5 到 26.4 的 13 个目标均以[方块墙](block-structures.md)分别通过 Native 构建和校验。另有 26.4.1 目标。每个 ZIP 只对应一个目标。这个样例只检查全方块、纹理引用和相邻面，不代表任意模型都能在旧版表达。旧版有角度和单轴限制。动态 Ray 菜单、Ray 世界、Mesh 实验与 Shader Composer 只有 26.3 适配器。纯 Native 可以使用资源中已有的静态缩略图。

## 插件和 Java

| 服务端 | 构建和验证范围 |
|---|---|
| Paper 1.21.5 至 1.21.11 | `-PpaperBaseline=1.21.11` 生成 Java 21 制品，`api-version` 为 1.21.5。七个版本分别完成无玩家检查，1.21.5 另测 Bukkit 实体 |
| 26.1 | 仅验证客户端资源导出 |
| Paper 26.1.1、26.1.2、26.2、26.4、26.4.1 和 Purpur 26.3 | 默认 Java 25 制品，编译基线为 Paper 26.3.build.175-stable，`api-version` 为 26.1。各版完成无玩家检查，26.4 另测 Bukkit 实体 |
| Folia | [独立测试包](folia-scheduling.md)仅开放受限的 Native PARTS 虚拟展示，已有调度模拟与 26.3-31 双区域实服记录。[发行包](../../plugin/src/plugin.yml)未声明 `folia-supported`，`supportsFolia()` 返回 `false` |

无玩家检查覆盖发包编解码、宿主跟随、暂停恢复、相同内容重载和清场。构建时用 JDK 25，`paperBaseline` 选择插件和 API 的编译依赖，`--target` 选择资源格式。两者的设置方法见[构建](building.md)。

1.21.5 至 1.21.8 可能缺少 Dialog 或文字图像接口。[兼容性测试](../../plugin/test/PreviewCompatibilityTest.java) 分别模拟缺少 Dialog、Adventure 图像和玩家头像时的加载。缺少这些接口会影响互动预览。仍可独立检查 Native 生命周期、目录和可用的纯文本命令。

## 有客户端画面的记录

| 客户端或组合 | 实际检查了什么 |
|---|---|
| Paper 1.21.11-133、26.2-135、26.4-71 与匹配原版客户端 | Native 0、1、100、250 只邮差狐，双人独立缩略图、世界试显与清场。1.21.11 用 OpenGL，另两版用 Vulkan。没有跨版 Ray 结论 |
| Paper 26.3-175 | OpenGL 与 Vulkan，双人菜单、教学、驾驶、私有试显、原版和可选 CE 方块墙 |
| 原版 1.21.5、1.21.8 | 单人自动化加载整模型和十个部件，检查两种翼姿、贴图翻页和删除。未联机验证连续插值 |
| Paper 26.2 配同版 OpenGL 客户端、Paper 26.4.1 配同版 Vulkan 客户端 | 单名玩家自动化，预装纯 Native 包并经 API 确认。检查放置、动作姿态、移动、重载、隐藏、恢复和移除 |
| 原版 26.3 | 有 OpenGL、Vulkan 画面和[历史姿态对照](research.md)。两种图形 API 的结果分别比较 |
| Purpur 26.3 | [第 7 轮](reports/compiler-rev-07.md)、[第 8 轮](reports/compiler-rev-08.md)及[移动模型实测](performance.md)分别列出客户端、服务端构建号和测量条件 |

要复测动作，可在[原版测试台](../../tools/client/README.md)固定机位，依次记录空场、两个姿态、关箱和移除后的画面。单人世界不能覆盖插件按钮和远程发包。真人操作、跨版本代理、其他驱动和未列出的组合需单独验证。

## 光影、Sodium 与资源包冲突

- **装有 Iris，关闭光影包**。先确认 ModelCore 的核心着色器生效，再试 Ray。Mesh 还需要[顶点子组扩展](rendering.md)。Sodium 0.9.2 参与了下述组合测试，其他版本需要分别验证。
- **开启第三方光影包**。26.3、OpenGL、Iris 1.11.7、Sodium 0.9.2 下，Native 灯笼和星潮鳐在八款光影中可见。Bliss 需开启 `TRANSLUCENT_ENTITIES` 检查天空前的透明条，Solas 需开启 `SHADOW_ENTITIES` 才有地面实体阴影。见[八款截图](../compiler/iris-native.jpg)、[选项对照](../compiler/iris-options.jpg)和[版本明细](reports/compiler-rev-07.md)。
- **光影下出现盒子**。[另一次实验](../compiler/archive/shader-grid.png)在相同八款光影下都看到了 Ray 的代理盒，核对过 `selected=true` 和 `fallback=false`。这组画面没有覆盖 Mesh 或 GUI。按[排查步骤](rendering.md#shader-box)生成 Native 变体。独立的 `tools/iris_ray.py` 演示只供专用光影实验。
- **多个资源包覆盖相同核心着色器**。用 [Shader Composer](building.md) 对 26.3 模块和目标资源包执行 `check`。合成前备份，在新输出中验证。Composer 处理核心着色器文件，无法为任意 Iris 光影包补齐模型求交和阴影程序。默认关闭的 lightmap alpha 旁路仍待 OpenGL 和 Vulkan 实机核对。

26.3 原版、单装 Sodium、Iris 关闭光影的 OpenGL 对照均能看见世界 Ray。开启 BSL v10.1.8 或 Complementary Reimagined r5.10 后，越野车的世界 Ray 显示黑色代理盒，Native 和所测箱子仍可见。五组驱动步骤完成，严格日志检查均有告警。用 `/mcore render status trail_rover` 查看可用表示，再手动选择 `compatibility`。服务端无法从这个状态判断客户端是否开启光影。

## 静态核对原版客户端

在仓库根目录运行下列命令。将 `CLIENT.jar` 换成本地原版客户端路径，报告文件名必须未占用。

```text
java -jar composer/build/libs/ModelCore-Composer.jar probe --client-jar CLIENT.jar --report probe.json
```

[探针](../../composer/src/lab/modelcore/composer/ClientProbe.java) 读取版本、格式和[参考清单](../../composer/src/adapters/26.3.sha256)中的 24 份着色器及 9 个类指纹，另列观察到的程序输入和类标记。返回 0 表示匹配，1 表示不匹配，2 表示参数或执行出错。静态匹配后还要在游戏里验证。

26.3 样本匹配 97.1。26.2 的 `item.vsh` 缺少 `UV3`，24 份着色器中 16 份变化、8 份缺失。26.4.1 的格式为 104.0，有 10 份着色器变化。`text.vsh` 中可以看到 `AFFECTED_BY_FOG_AND_LIGHT`，旧的 `IS_GUI` 与 `IS_SEE_THROUGH` 标记未出现。只改包格式无法完成适配。

## CraftEngine 是可选依赖

| 需要做的事 | 使用方法 |
|---|---|
| 发送虚拟展示 | `display-transport: auto` 可通过 CraftEngine 接口发包，缺少它时还有 Paper 和 Bukkit 路径 |
| 合成资源包 | 安装 CraftEngine 后由 `modelcore:shaders` 工作流调用合成器。见[接口和 26.12 测试依赖](../../plugin/stubs/README.md) |
| 静态图像和物品定义 | `/modelcore item image post_fox` 输出的 `images` 片段要先在 CraftEngine 中加载。`/modelcore item ce post_fox` 生成静态 `item_model` |
| 播放物品动作 | 使用[物品命令](commands.md)或 `renderItem`。静态图片和整数 `custom_model_data` 无法传递 ModelCore 的动画颜色标签 |
| 绑定整件家具 | `blueprint: modelcore/demo_rotor` 复用 CE 宿主，其他前缀继续交给其余提供方 |
| 同时显示多个模型 | `type: modelcore:model` 为每个元素创建独立展示。需支持私有观察者的发包传输 |

家具桥接按 CraftEngine 26.12 的公开 API 编译。隔离测试使用 Purpur 26.3 和 CraftEngine 26.12-SNAPSHOT，覆盖立即与延迟载入。26.12.2 已核对源码签名，尚未实服验证。更换注册项或插件 JAR 后完整重启。见[配置与示例](runtime-extensions.md)和[验证范围](reports/runtime-extensions-2026-12-29.md)。

在已有的 CraftEngine 资源包工作流中，把以下步骤放在 `validate` 之后、`optimize` 和 `zip` 之前。它需要已生成的资源包目录。这些接入均无需 ProtocolLib 或 PacketEvents。

```yaml
- type: modelcore:shaders
  on-conflict: fail
```

[工作流实现](../../plugin/src/lab/modelcore/CraftEngineShaders.java)优先读取已验证的运行中模块。手动部署时把 `ModelCore-module.zip` 与清单放在同一目录，新装为 `plugins/ModelCore/catalog/`，旧版可继续使用插件根目录。已发布制品还在等待校验时应等待完成。纯 Native 模块跳过合成。默认 `fail` 遇到不能处理的冲突会终止工作流，`skip` 允许不带本次合成结果继续，`partial` 请求部分合成。使用后两项要检查最终 ZIP 和画面。可用 `adapters` 提供适配文件列表，`libraries` 指定本地编译验证库目录。

接口测试不能覆盖所有实服插件组合。合包后由分发方记录包含的 ModelCore 版本，按[发包流程](configuration.md)确认每次连接。
