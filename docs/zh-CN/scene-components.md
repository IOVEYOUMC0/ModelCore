# 组件选择、预览效果与按人预算

[English](../en/scene-components.md) · [公开调用示例](../../examples/integration/SceneControls.java) · [检查器](scene-inspector.md) · [默认越野车](../../examples/rover/README.md)

## 从资源到画面

API 2 修订 6 复用 `ModelRole`、`PartRegion`、`MenuPreview`、`ModelParameters` 和动画驱动器。旧配置无需迁移。为需要检查的 Ray 条目在同名 `.ui.json` 启用 `"component_selection": true`，可选 `"component_groups": [["root"], ["door"], ["wheel_l", "wheel_r"]]`。组内填骨骼路径或无歧义名称。一根骨骼归最近的已声明祖先或自身。显式分组需覆盖所有有几何的骨骼。编译成功后才分发更新的资源包和目录。

1. Blueprints 导入资产，PackBuilder 调用 RayTile。在 BVH 排序后写入每个图元的骨骼和分组，版本 5 的头部第 51 号字段指向表。纹理合并后仍能区分骨骼。未开启的工程不生成此表和组件宏。既有 Ray 延迟法线及透明合色保留。
2. ArtifactStore 验证目录并构建 `ModelDetails.components()`。`Index` 按资源版本缓存最多 128 个查询结果和 128 个掩码。精确路径、子树、标签、区域、并集、排除分别用 `exact/tree/tag/region/union/without`。短名冲突返回候选，调用方应保存完整路径。更换资源或外观模型后重新解析，丢弃失效绑定。标签来自调用方映射。
3. MenuRenderer 用标题 RGB 的 21 位与已有字距的 10 位编码选区和视角。传送上限为 11 个完整分组的组合或一个几何骨骼（最多 2,047 根）。未指定分组时，第 11 根及其后共用末组。跨组切割无法精确编码则返回限制。动作索引 0 至 15，32 档偏航，4 档俯仰与倍率。支持客户端播放或定格到 0%、50%、100%。未指定视口时可用金、青两色，选中时停止自动转镜，清空后恢复通常精度。[具名视口](menu-preview.md)允许独立聚焦、继续旋转，颜色由所选视口控制。
4. `gui_vertex.glsl` 解码，`trace.glsl` 先做可见性和透明裁剪。`gui_fragment.glsl` 在可见面上混入 45% 颜色，DIM 同时将非选区亮度降至 45%。ISOLATE 跳过非成员继续搜索。已有世界实体轮廓通道只判任意命中，没有 GUI 的邻像素掩码。实验内描边在选中像素查询两向或四向最近可见表面，默认宽一个帧缓冲像素。具名视口支持 1 至 4 像素，可与染色和压暗组合。EXPLODE 将选区向镜头右侧临时移开 12 个视图单位，受视口裁剪，尚无自定义装配轴。
5. NativeRig 和 NativeDisplays 沿用物理分组、动画相位与真实几何 LOD。NativeLooks 先合成整组最终显隐再核验合并部件。`Components.isolate` 返回个人外观句柄，关闭后恢复当前基础外观。共享实体发光可能穿墙，禁止将它按可见轮廓使用。

| 后端 | 世界 | 箱子主图 | 文本 |
| --- | --- | --- | --- |
| Ray | 原世界路径可用，未加组件效果 | 26.3 动态资源可用以上效果，见离屏记录与 MenuPreviewsTest | 保留原图像与相机，组件效果未支持，见 TooltipRendererTest |
| Native | Paper 虚拟 PARTS 可按人隔离可分组部件，见 RuntimePipelineTest | 有缩略图时静态显示 | 保留静态回退 |
| Mesh | 26.3 实机在 OpenGL 和 Vulkan 均出现空白，见[渲染限制](rendering.md) | 无动态组件通道 | 无组件通道 |

## 插件用法和释放

在 Paper 主线程持有 `ModelCoreService api`、`Player player`、`Plugin owner` 和创建专用 54 格箱子的 `MenuPreview.Factory factory`。仅在已完成访问检查时使用以下例子的 `access` 策略。完整交互见 [SceneInspector](../../examples/integration/SceneInspector.java)。

```java
String id = "trail_rover";
var decision = api.sceneCapabilities(id, SceneCapabilities.Target.MENU,
    api.packState(player), false, Components.Style.OUTLINE);
decision.requireExact();
var door = Components.Query.tree("rover_root/chassis/body/door_l");
var page = new MenuPreview.Page(id).play("door_left")
    .highlight(new Components.Highlight(door, Components.Style.OUTLINE, Components.Color.GOLD, true));
var menu = api.openMenuPreview(owner, player, page, access, factory).orElseThrow();
var actual = menu.render().actualStyle();
// 在后续按钮回调中替换当前句柄，退出时关闭最新句柄。
menu = menu.update(menu.page().highlight(null)).orElseThrow();
menu.close();
```

`sceneCapabilities` 预检物理模型和目标，世界变体先用 `modelForBackend(id,"native")` 查实际 ID。`actual/limits/alternatives` 表示能提供的效果、限制与备选。最终以 `Render.actualStyle()` 和 `limitations()` 为准。严格请求拒绝不可表达的组合。未加载资源时退回无效果。外部包由服主确认。手动兼容模式禁用动态请求，光影状态始终未知。Folia 实验服务不提供个人菜单、隔离或预算。

`Components.Layers` 由每个会话持有，传 null 表示该会话的公共层。优先级高者优先，同级后写优先。更新时从当前页面重新合成，删除覆盖不回滚装备。离开调用 `leave`，结束调用 `close`。句柄可重复关闭。预览换页时保留新句柄，退出、停服和资源替换时清理，旧回调不能关闭新页。重复选中相同页面会复核权限并复用句柄。菜单关闭至零会撤销监听。复用 `modules.api`、`modules.preview`、`modules.world-displays`、`modules.viewer-appearance`。独立插件自主管理命令和任务。

## 诊断与预算

```text
/modelcore admin diagnose cost start 200
/modelcore admin diagnose cost top bytes
/modelcore admin diagnose cost clear
```

仅管理员，需开启世界展示。窗口 1 至 1,200 刻，默认关闭。按插件、模型、后端、目标汇总，最多显示 30 行。可排序 `instances observers entities bones updates dirty hits packets bytes`。前三项是每刻峰值，其余是窗口计数。共享资源按后端和模型 ID 去重。未知归属显示 unknown。菜单统计活动主图与更新，真实 Bukkit 实体的观察人数和未接管的传输无法计量，零值不证明没有成本。虚拟路径以逻辑消息计数，按生成 64 B、更新 32 B 粗估，未计压缩、重传与协议开销。

`viewerBudget(player, policy)` 用于 Paper 包展示。一个连接共用一套策略，插件间需协调。先用 OBSERVE，再按需要改为 APPLY，完成后恢复 ViewerBudget.OFF。阈值按部件数计算，交互保护和业务优先级使用 `display.entityIds(player).getFirst()`，展示替换时刷新。先核对可见资格，再按保护、优先级、距离、等待补偿、以部件数估算的覆盖和稳定序号排序。自动姿态依次降频、选用已有远级、保持静帧、隐藏。交互、显式同步、清理和撤权优先。移动、显隐与玩法不随姿态节流。最短驻留和切换上限可能令新预算渐进生效。`Report` 返回本刻候选部件、实际展示部件、各档组数、切换数和策略生效以来的估算提交。观察模式的档位为预测。没有客户端 FPS 或 GPU 反馈。

## 可复现的测量

下列描边数据来自默认单像素路径。自适应取景、加粗描边与组合效果的成本需另行测量。

使用[默认越野车](../../examples/rover/README.md)所在的根工程。26.3 包格式 97.1。RTX 5070 Laptop、OpenGL 4.5 NVIDIA 610.62。驾驶侧关门、偏航 292.5°、俯仰 20°、白色光照采样、90×90 主图、3 倍 GUI。离屏查询每轮预热 10 次，取 30 次，共三轮。各分位取三轮中位，峰值取全部最大。时间单位 µs。两种深度范围各 37 组 ShaderC 编译和原版接口反射通过。

| 效果 | P50 / P95 / P99 / 峰值 | 纹理读取 | 追踪调用 |
| --- | --- | --- | --- |
| 关闭 | 226.02 / 261.76 / 266.28 / 272.00 | 4,600,028 | 23,336 |
| 染色 | 225.57 / 254.85 / 263.89 / 270.72 | 4,644,508 | 23,336 |
| 两向 | 287.84 / 321.48 / 338.91 / 361.38 | 5,438,746 | 28,414 |
| 四向 | 340.21 / 383.64 / 418.08 / 449.31 | 6,186,266 | 33,282 |

开门 225° 与关门 292.5°、GUI 缩放 1 至 4 倍均有对照。染色和描边保持原 Alpha。以上只计本次离屏绘制。未实测游戏内双客户端、Vulkan 设备管线、Iris 或完整帧率。

JDK 25，PacketDisplaysTest 的 100 个移动单部件、两个模拟观察者。每档三轮，各预热 50 刻、测 200 刻。每人全量/可见上限为 20/50、50/80，驻留 6 刻、每刻最多 10 次切换。初次生成不计入窗口。模拟消息含切换成本，非实网字节。

| 策略 | P50 / P95 / P99 / 峰值（µs） | 每轮甲 / 乙消息数 |
| --- | --- | --- |
| 关闭 | 209.7 / 293.5 / 441.0 / 1766.9 | 20,000 / 20,000 |
| 仅成本采样 | 175.4 / 427.6 / 505.5 / 2599.7 | 20,000 / 20,000 |
| 观察 | 350.1 / 498.0 / 783.0 / 1406.0 | 20,000 / 20,000 |
| 执行 | 434.6 / 570.8 / 683.3 / 5298.1 | 9,390 至 9,500 / 16,000 |

采样首轮 P50 达 988.9 µs，三轮差异大，无法据此断定采样提升速度。执行预算增加服务端排序成本，保留默认关闭。未采集分配字节、压缩后实网流量和真实客户端 FPS。
