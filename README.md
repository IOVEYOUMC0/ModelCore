# ModelCore

[English](README_EN.md) · [使用文档](docs/zh-CN/README.md) · [首次运行](docs/zh-CN/getting-started.md) · [更新日志](CHANGELOG.md)

ModelCore 是面向 Paper 服务器的 Minecraft 模型引擎。它把 Blockbench、Bedrock 和 GeckoLib 模型编译为资源包，让玩家在菜单里查看动画、在物品提示中预览模型，或在世界里看模型跟随实体。玩家只需匹配版本的原版客户端和资源包。

服主可以用 [YAML 模板](docs/zh-CN/templates.md)叠加图片、设置视角和动作。插件开发者可以通过 [Java API](docs/zh-CN/plugin-api.md) 创建展示、控制骨骼、混合动作和管理实体绑定。两种入口共用编译结果。

## 试用四款模型

按[首次运行](docs/zh-CN/getting-started.md)构建并安装 **26.3 混合包**，在独立测试服逐条执行下表中的命令。关掉当前预览后再试下一项。

| 示例 | 游戏内命令 | 观察要点 |
|---|---|---|
| [松林邮差狐](blueprints/wayfarers/post_fox.bbmodel) | `/modelcore preview dialog post_fox walk` | 在工作室查看步行动作，转动视角 |
| [晴空邮艇](blueprints/wayfarers/brass_skiff.bbmodel) | `/modelcore preview chest brass_skiff cruise` | 在箱子界面观察螺旋桨 |
| [潮汐秘匣](blueprints/wayfarers/tide_coffer.bbmodel) | `/modelcore world place tide_coffer reveal` | 在世界里观察匣盖和宝物，随后执行 `/modelcore world clear` |
| [林野越野车](blueprints/wayfarers/trail_rover.bbmodel) | `/modelcore preview chest trail_rover door_left` | 观察驾驶侧车门，再试[部件检查器](docs/zh-CN/scene-inspector.md)或[驾驶示例](docs/zh-CN/scene-motion.md) |

每款模型都带有[同名配置文件](examples/README.md)。菜单使用基础 ID。部署[完整制品](docs/zh-CN/configuration.md)后，可用 `post_fox.native` 等独立 ID 在世界中播放 Native 动画。世界预览需要 `modelcore.world` 权限。

命令可简写为 `/mcore`。在[共享测试服](docs/zh-CN/qa.md)上用 `/mcore admin paths` 确认工程和发布路径，再用 `/mcore admin status rendering` 查看当前渲染设置。启用转换后用 `/mcore pack check` 试编译。

## 选择部署方式

- **菜单、Tooltip 和世界展示**。使用 JDK 25 构建默认插件，选择 Paper 或 Purpur 26.3 与匹配客户端。Ray 依赖核心着色器。
- **开启光影或使用其他目标版本**。先查[版本范围](docs/zh-CN/compatibility.md)和 [Native 导出](docs/zh-CN/building.md#targets)。Native 世界模型不依赖核心着色器，具体光影组合需要在客户端验证。
- **Folia**。仅提供[独立实验包](docs/zh-CN/folia-scheduling.md)，常规插件未声明 Folia 支持。

## 按任务查阅

| 目标 | 指南 |
|---|---|
| 开发自己的机器插件 | [独立 Workshop 工程](docs/zh-CN/plugin-resources.md) · [播放、分屏与高亮](docs/zh-CN/preview-controls.md) |
| 制作教学场景 | [冲压与烹饪](docs/zh-CN/scene-tutorial.md) · [Blockbench 时间轴](docs/zh-CN/scene-editor.md) · [原版和 CraftEngine 方块结构](docs/zh-CN/block-structures.md) |
| 研究单窗动态标注 | [26.3 教学实验](tools/experiments/ponder/README.md)支持随动引线、翻译和动态文字，需单独构建 |
| 导入自己的模型并上线 | [模型与动画](docs/zh-CN/models.md) · [配置和发包](docs/zh-CN/configuration.md) · [命令和权限](docs/zh-CN/commands.md) |
| 在世界中展示模型 | [后端选择与光影排查](docs/zh-CN/rendering.md) · [跟随与挂载](docs/zh-CN/world-displays.md) · [实体绑定](docs/zh-CN/entity-bindings.md) |
| 同步多个世界模型 | [插件 API 的多模型动画同步](docs/zh-CN/plugin-api.md#多模型动画同步) · [公开示例](examples/integration/AnimationSyncExamples.java) |
| 挂载、外观与家具 | [运行时扩展](docs/zh-CN/runtime-extensions.md) · [旋转挂点](examples/runtime-extension/README.md) · [三个转盘](examples/sync/README.md) |
| 控制模块或设置发光纹理 | [功能开关与重载](docs/zh-CN/modules.md) · [三灯示例](examples/native-light/README.md) |
| 控制动作和细节 | [筛选、LOD 和骨骼](docs/zh-CN/runtime.md) · [状态机与事件](docs/zh-CN/animation-config.md) · [多轨播放](docs/zh-CN/animation-runtime.md) |
| 验证改动和性能 | [构建与测试](docs/zh-CN/building.md) · [性能数据](docs/zh-CN/performance.md) · [运行时验证范围](docs/zh-CN/reports/actor-2026-12-29.md) |

## 开发与反馈

项目仍在实验阶段。反馈渲染问题时，请提供服务端与客户端版本、GPU、图形 API、渲染后端、资源包和光影设置，并附上可以公开的最小复现模型。欢迎提交 Issue 或 Pull Request。

## 署名与参考

Copyright (c) 2026 HuiDu_OwO · [MIT 许可证](LICENSE)

感谢[橙汁喵（ChengZhiMeow）](https://github.com/ChengZhiMeow)参与渲染器架构重构、性能优化、着色器兼容和测试。

以下 MIT 项目为显示上下文、光栅代理几何、载体恢复与光照旁路研究提供了参考。ModelCore 使用独立的数据格式和着色器架构。

[Godlander/objmc](https://github.com/Godlander/objmc) · [JagerMeistars/obj-cubed](https://github.com/JagerMeistars/obj-cubed) · [JNNGL/vanilla-shaders](https://github.com/JNNGL/vanilla-shaders) · [DartCat25/CEM-S](https://github.com/DartCat25/CEM-S)
