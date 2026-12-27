<div align="right">

[简体中文](README.md) | [English](README_EN.md)

</div>

# ModelCore

面向 Minecraft 原版客户端的模型编译器、资源包工具链和 Paper/Purpur 运行时。项目把 Blockbench、Bedrock、GeckoLib 模型与动画解析成可验证的中间表示，再按 Ray、Mesh 或 Native 后端生成资源包和运行时数据。

ModelCore 的核心工作是保持几何、骨骼姿态、动画时间、材质和纹理语义的一致性。Java 编译器负责生产构建、缓存、预算控制和取消清理，Python 实现保留为参考编译器与差分测试基线。Shader Composer 负责把模型渲染模块接入客户端核心着色器，Paper 插件负责目录加载、资源包发布、Dialog 预览、时装和 Native 展示实体生命周期。

Ray 面向 GPU 射线求交和复杂动画，Mesh 是实验性的静态几何光栅路径，Native 使用原版 ItemDisplay 承载不依赖 ModelCore 核心着色器的世界模型。三个后端共享模型解析、纹理和编译缓存，但能力边界和诊断保持明确。

> 本项目仍处于实验性开发阶段，部分功能及第三方兼容性尚未完成全面验证。

## Features / 特性

### 运行时与预览

- 使用原版 Dialog 承载固定的大模型工作室、动作按钮、视角工具栏和设置界面。
- 使用自定义 bitmap、space 和 control 字体构造透明点击区域、像素间距、悬停提示和可见像素图标。
- 在文字布局中放置模型精灵对象，由 ModelCore 着色器模块把界面载体扩展为实时三维画面。
- 使用四个可见字体图标直接控制左转、右转、缩小和放大，点击后立即更新并保留客户端光标。
- 工作室固定显示大尺寸模型，不再叠加长刻度列表、重复小模型或需要二次确认的数字滑条。
- yaw 与缩放相位使用循环步进，连续点击即可跨越首尾并完成完整 360° 查看。

### 模型渲染

- GUI 内实时三维模型预览。
- 世界空间模型渲染。
- 手持物品、物品栏及展示实体渲染。
- 玩家模型与装扮预览。
- 模型旋转、缩放及视角控制。
- 世界空间深度遮挡、光照、雾及发光描边。
- 按模型选择 directional、ambient 或 emissive 光照策略。
- 世界物品的显示上下文可使用独立旋转、平移和缩放覆盖。
- 静态 Mesh 后端，以显式描述符把静止模型提交到普通光栅几何路径。
- Native 后端将可表示的立方体导出为原版物品，实验性的刚体动画通过分组 ItemDisplay 播放。

### 模型与动画

- 支持 Blockbench 4/5 模型格式。
- 支持 Bedrock 与 GeckoLib 模型及动画格式。
- 支持部分 Molang 表达式。
- GPU 骨骼动画与连续插值。
- 骨骼可见性动画。
- 动态动画状态及播放参数控制。
- 编译期 Molang 参数变体，以及供真实或发包展示使用的逻辑播放进度。
- 几何动画与纹理翻页使用独立时钟、速度和周期相位。
- 自适应动画采样与数据纹理编码。

### 编译与运行性能

- GPU 实时射线求交。
- BVH 层次包围盒空间索引。
- 紧凑的模型及动画数据编码。
- 渲染逻辑与模型资源解耦。
- 多模型实例共享渲染核心。
- 通过 Bukkit `ServicesManager` 向外部插件提供版本化目录、预览、物品载体和世界展示接口。
- 可选的后台转换协调器，在 `/modelcore admin reload` 或 `/modelcore admin convert` 时生成、校验并热重载资源包制品。

### Shader Composer

内置独立的着色器合成工具，用于降低核心着色器之间的资源冲突。

- GLSL 结构化解析与代码注入。
- 着色器接口及符号冲突检测。
- 自动分配可用的插值通道。
- 支持重复注入检测。
- 支持编译验证、错误诊断及回滚。
- 支持独立使用、自动注入及手动集成。

### 世界展示与 CraftEngine

世界预览、`place()` 和 `placeNative()` 共享插件 `config.yml` 顶层的 `display-transport` 设置。修改后重启服务端。

| 设置 | 启动时的选择 |
| --- | --- |
| `auto`（默认） | 优先通过已启用的 CraftEngine 发包，再尝试 Paper 发包。两者都无法初始化时使用 Bukkit 实体。 |
| `packet` | 同样优先使用 CraftEngine。无法初始化发包接口时启动失败。 |
| `bukkit` | 创建临时 Bukkit ItemDisplay，供需要世界实体查询或实体事件的插件使用。 |

发包模式只在客户端创建展示。目标区块须已加载，玩家收到区块、满足资源包和可见性条件后才会看到模型。
外部插件可用 [`virtual()` 和展示句柄](docs/PLUGIN_API.md#代管世界展示) 管理模型。虚拟 UUID 无法从 Bukkit 世界查到实体。
CraftEngine 还提供独立可选的资源包构建工作流。两种集成都不要求安装 ProtocolLib 或 PacketEvents。

## How It Works / 工作原理

ModelCore 不依赖客户端模组。Ray 和 Mesh 使用资源包着色器，Native 使用原版物品和 ItemDisplay。服务端仍可使用 Paper/Purpur 的 Dialog API 创建预览并响应原版控件事件。

一次 Dialog 查看会话分为四个相互配合的部分：

1. **界面载体。** 原版 Dialog 提供固定模型画布、工具栏、按钮和悬停说明，所有交互都发生在客户端原生界面内。
2. **字体与文字入口。** 自定义字体提供固定步长、透明命中字形和可见像素图标。模型精灵放入文字布局后，普通图形绘制会进入 ModelCore 着色器模块。
3. **模型数据。** 离线编译器把几何、骨骼、动画、材质和索引写入数据纹理。客户端无需为每个骨骼创建实体，也不需要逐帧接收模型姿态。
4. **实时渲染与交互反推。** GLSL 根据当前动作、时间、界面标记和相机参数计算实时三维画面。服务端根据命中的工作室图标立即更新 yaw 和缩放倍率。

```mermaid
flowchart TD
    A[Model Assets] --> B[Model Compiler]
    B --> C[Data Textures]
    C --> D[GLSL Model Renderer]
    E[Vanilla Dialog] --> F[Custom Font and Text Layout]
    F --> D
    F --> G[Clickable Font Icons and Hover Hints]
    G --> H[Server Camera State]
    H --> E
    D --> I[360-degree Model View]
    C --> J[World, Item and Display Rendering]
```

ModelCore 不会读取任意连续的鼠标坐标。原版 Dialog 的悬停提示属于客户端界面行为，不会把鼠标位置发送给服务端。工作室把四个可点击像素图标映射为离散的视角与缩放状态，再通过循环选择实现完整的 360° 查看体验。

## Compatibility / 兼容性

| 环境 | 支持状态 |
| --- | --- |
| Minecraft 26.3 原版客户端 | 支持 |
| Paper / Purpur 26.3 Dialog API | 服务端交互载体 |
| Paper 26.2 OpenGL、26.4.1 Vulkan | 纯 Native 已用同版原版客户端单人自动化验证放置、动作姿态、移动、重载、隐藏、恢复和移除。预装资源包，经 API 确认 |
| Paper 1.21.5 至 1.21.11 | Java 21 兼容构建，七个发行版分别通过无玩家发包编解码、宿主跟随、暂停恢复、同内容重载及清场。1.21.5 另测 Bukkit 实体。1.21.5 至 1.21.8 缺少文本图像或界面 API |
| Paper 26.1.1、26.1.2、26.2、26.4、26.4.1 和 Purpur 26.3 | Java 25 默认构建，各版通过上述无玩家发包检查，26.4 另测 Bukkit 实体。26.1 只验证了客户端资源导出 |
| Minecraft 1.21.5、1.21.8 | 原版单人自动化验证整模型、十部件姿态、翻页动画及删除。未联机验证连续插值 |
| 原版 OpenGL 渲染 | 已验证 |
| 原版 Vulkan 渲染 | 已验证 |
| CraftEngine | 可选的资源包工作流和虚拟展示发包接口 |
| 第三方核心着色器资源包 | 部分支持，可通过 Shader Composer 集成 |
| Sodium | 尚未验证 |
| Iris / 第三方光影 | Native 已在 8 个光影包实测。Ray 和 Mesh 依赖 ModelCore 核心程序 |

> 实体阴影与半透明显示取决于光影包设置。参见 [Native 实机画面与设置对照](docs/compiler/JAVA7.md)。
>
> Shader Composer 用于解决资源包核心着色器之间的冲突，并不提供第三方光影兼容能力。

混合模式会扩展 Minecraft 核心着色器。对于修改相同着色器的第三方资源包，需要通过 Shader Composer 或手动方式进行合成。纯 Native 包不包含核心着色器。

不保证任意第三方着色器均可自动合成。

## Performance / 性能

项目使用 GPU 空间索引、动画插值、轨迹裁剪和紧凑的数据编码，以降低复杂模型的渲染与存储开销。性能报告必须区分编译耗时、资源包体积、服务端 MSPT、网络发包量和客户端帧时间，估算值不会代替实测值。

实际性能取决于：

- 模型几何复杂度。
- 骨骼及动画复杂度。
- 模型的屏幕覆盖面积。
- 同屏模型数量。
- GPU 架构及渲染后端。

详细测试环境、性能数据及已知限制请参阅项目验证文档。

## Limitations / 已知限制

- 当前仅支持指定的 Minecraft 客户端版本。
- 不保证与所有第三方核心着色器及光影兼容。
- 部分高级动画特性尚未实现。
- `mesh` 后端仍为实验性，只支持静态世界物品模型和连续八 lane 的 subgroup 环境。缺少扩展时 Mesh 载体不绘制。Java 目录的 GUI 预览仅展示带 `gui` 能力的模型。
- Native 支持 26.3 立方体 Euler 旋转。设置 `native_motion: true` 可启用受限的刚体动画。支持外部 [PNG 动画侧车](MODEL_OPTIONS.md#外部-png-动画) 和可分解的正缩放。三角面、剪切、镜像和自发光会收到诊断。
- lightmap alpha 数据旁路是默认关闭的实验构建选项，仍需 OpenGL 与 Vulkan 客户端验证。
- 新增模型及动画资源仍需要构建并加载资源包。
- 生产转换与 `/modelcore admin convert` 使用内置 Java 编译器，不再要求 Python、NumPy、Pillow 或客户端 JAR。Python 仍作为参考编译器和差分测试基线；当前迁移边界见 [Java 编译器](docs/JAVA_COMPILER.md)。
- `build-resource-pack.cmd` 默认调用 Java CLI。`build --profile native-only` 可生成不含 ModelCore 核心着色器的完整纯 Native 制品，旧 Python 命令仍保留为参考入口。
- 默认目标为 26.3。纯 Native 覆盖 1.21.5 至 26.4.1 的 14 个正式版，按实际版本分别生成资源。Ray、Mesh 和 Shader Composer 仍限定 26.3。详见[版本、构建和展示上下文](docs/JAVA_COMPILER.md#native-的目标版本)。
- 运行时参数受原版客户端可用数据通道限制。
- 服务端不能获得任意连续的鼠标坐标。Dialog 悬停提示留在客户端，交互状态由工作室图标命中推算。
- 低端 GPU 及不同硬件环境仍需进一步测试。

## Roadmap / 开发计划

- [ ] 完善真实服务器环境测试。
- [ ] 扩展 Minecraft 版本兼容。
- [ ] 完善第三方着色器及光影兼容。
- [ ] 优化普通文本及物品渲染路径。
- [ ] 完善运行时动画控制。
- [ ] 提供稳定的开发者 API。
- [ ] 完善模型编译工具及开发文档。

## Documentation / 文档

项目文档包含：

- 模型数据格式
- 渲染参数协议
- 世界空间渲染
- 着色器接入规范
- CraftEngine 集成
- 验证与性能测试记录
- [新增模型选项](MODEL_OPTIONS.md)
- [渲染后端与 Iris 支持边界](docs/RENDER_BACKENDS.md)
- [后端性能与资源记录](docs/PERFORMANCE.md)
- [外部插件 API](docs/PLUGIN_API.md)
- [Java 编译器、CLI 与迁移边界](docs/JAVA_COMPILER.md)
- [命令与插件模块](docs/COMMANDS.md)
- [Dialog 交互与字体渲染模型](docs/INTERACTION_MODEL.md)

## Contributing / 参与开发

欢迎提交 Issue、Pull Request、兼容性报告及性能测试结果。

提交渲染问题时，请尽可能提供 Minecraft 版本、GPU 型号、渲染后端、资源包配置及可复现的模型资源。

## 技术参考 / Technical References

以下项目为本分支的显示上下文、光栅代理几何、载体恢复和光照旁路研究提供了重要参考：

- [Godlander/objmc](https://github.com/Godlander/objmc)
- [JagerMeistars/obj-cubed](https://github.com/JagerMeistars/obj-cubed)
- [JNNGL/vanilla-shaders](https://github.com/JNNGL/vanilla-shaders)
- [DartCat25/CEM-S](https://github.com/DartCat25/CEM-S)

这些项目均采用 MIT 许可证。ModelCore 的实现保持独立数据格式和着色器架构。

## Contributors / 贡献者

Special thanks to [ChengZhiMeow](https://github.com/ChengZhiMeow) for contributing to the renderer architecture, optimization, shader compatibility, and testing.

特别感谢 [橙汁喵（ChengZhiMeow）](https://github.com/ChengZhiMeow) 对渲染器架构重构、性能优化、Shader 兼容及测试工作的贡献。
