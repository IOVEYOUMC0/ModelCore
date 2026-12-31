# ModelCore 文档

[English](../en/README.md) · [项目首页](../../README.md)

## 开始使用

- [接入自有机器](plugin-resources.md)从独立插件注册模型、打开只读菜单并创建世界展示。
- [在测试服预览松林邮差狐](getting-started.md)带你构建插件和资源包，打开工作室，再放置和清除模型。
- [版本选择](compatibility.md)列出插件所需的 Java、导出目标和客户端实测组合。
- [命令与权限](commands.md)介绍 `/mcore`、资源包命令和玩家与控制台的权限。

## 配置与模型

- [配置与发包](configuration.md)介绍自动转换、缓存、重载、语言文件和玩家加载确认。
- [功能开关与重载](modules.md)。核对哪些资源会释放，哪些 CE 注册项需要重启。
- [模型与动画](models.md)从一份蓝图生成两种输出，处理贴图、动作、附件和单面装饰。
- [运行时示例](runtime.md)用 Pilot 筛选动作、切换远近几何、转头和跟踪手部挂点。
- [动画配置](animation-config.md)用 Signal 配置分层动作、变量、状态转换和事件。
- [运行时接入](animation-runtime.md)演示多轨混合、事件挂点和[生物绑定](entity-bindings.md)，附[双版本验证与性能数据](reports/actor-2026-12-29.md)。
- [渲染后端](rendering.md)帮你选择 Ray、Native 或 Mesh，排查[光影下的盒子](rendering.md#shader-box)。
- [模型提示卡](templates.md)用 YAML 组合背景、模型和前景，再从插件显示卡片。

## 插件开发

- [插件 API](plugin-api.md)从获取服务开始，查询模型、打开预览、创建物品和采样骨骼。
- [角色映射与具名参数](model-roles.md)演示目录默认值、批量预检，以及三套角色和一台机器的接入方式。
- [部位交互](part-interaction.md)让右键区域跟随骨骼，检查玩家权限、距离与遮挡。
- [第三方箱子菜单预览](menu-preview.md)演示选皮肤、试穿、按钮控制和静态缩略图。
- [运行时扩展](runtime-extensions.md)串起[转盘同步](../../examples/sync/README.md)、挂点、附件、外观、弹簧和可选的 CE 家具。
- [世界展示](world-displays.md)演示绑定实体、播放动作、按玩家切换表示和回收。
- [Dialog 工作室](dialog.md)解释图标、点击、悬停和视角控制。
- [CraftEngine 接口桩](../../plugin/stubs/README.md)说明可选依赖如何参与编译和测试。

## 场景与示例

- [组件选择、预览效果与按人预算](scene-components.md)覆盖公开能力、限制、成本诊断和实测。
- [越野车检查器](scene-inspector.md)用[默认复杂模型](../../examples/rover/README.md)演示部件树、开门与双人独立选区。
- [冲压、烹饪与投影](scene-tutorial.md)演示时间轴、参数、相机和只读搭建检查。
- [单窗教学实验](../../tools/experiments/ponder/README.md)演示动态标注、翻译与占位符。需独立测试包，正式插件不加载。
- [连续预览与分屏](preview-controls.md)说明播放时钟、选区、相机和材质的组合限制。
- [编辑场景](scene-editor.md)从 Blockbench 导出两个模型的教学，校验后在箱子里播放。
- [方块结构](block-structures.md)直接引用原版或 CraftEngine 纹理，剔除不透明内部面。
- [动作重定向、骨骼约束与驾驶](scene-motion.md)说明例程、控制器与验证范围。
- [变体、CLI、缓存和远景](scene-assets.md)包含 Blockbench 离线工具。

## 开发与测试

- [构建与测试](building.md)包含 Gradle、CLI、[资源包格式](building.md#targets)、导入清单、缓存和回归命令。
- [Folia 调度与验证](folia-scheduling.md)说明独立测试包、跨区投递、受限入口和隔离服复现步骤。
- [共享测试服](qa.md)介绍部署、两名观察者、切换版本和只重置存档。
- [原版客户端测试台](../../tools/client/README.md)说明场景、截图、测量和失败排查。
- [性能测试](performance.md)分别比较帧时间、服务端开销、网络流量和资源大小。
- [Ray 优化与离屏验证](ray-patch.md)记录各通道的纹理读取次数、像素对比和复现步骤。
- [2026-12-27 实验](research.md)保留观察者扫描、切帧和光影对照摘要。

### 编译器历史报告

迭代号指编译器版本。各轮沿用当时的制品和测试条件。

- [第 6 轮 · 离屏像素差异、JFR 与外部模型](reports/compiler-rev-06.md)
- [第 7 轮 · Native 动画、光影与资源包重载](reports/compiler-rev-07.md)
- [第 8 轮 · 百模型负载、插值与展示生命周期](reports/compiler-rev-08.md)
