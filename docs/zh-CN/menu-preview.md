# 在自己的箱子菜单里预览模型

[English](../en/menu-preview.md) · [插件 API](plugin-api.md) · [完整按钮和翻页示例](../../examples/integration/MenuPreviewExample.java)

使用 API 2 修订 4 的 `MENU_PREVIEW`。在 Paper 主线程调用，开启 `modules.api` 和 `modules.preview`。预览复用客户端的文字绘制路径，无须创建世界实体或订阅动画事件。Folia 暂不可用。

新项目可用修订 6 的 [ReadOnlyMenu](plugin-resources.md) 接管背包保护、按钮队列和关窗清理。自管菜单继续使用本页接口。相机、定位器、多个视口和连续播放见[参数与限制](preview-controls.md)。生产页面通过标题传递参数。固定标题可持续播放，改标题仍会重开。仓库中的[单槽实验](../../tools/experiments/live_gui/README.md)独立运行，没有接入默认菜单。

## 准备资源

在每个需要缩略图的 `.ui.json` 或 `pack/gallery.json` 条目中增补 `"menu_thumbnail": true`，重新构建并部署。例如把下面的设置合并到现有模型的配置中。

```json
{
  "menu_thumbnail": true
}
```

- 默认为关闭。开启后，编译器从绑定姿态、已显示的几何体和纹理首帧生成一张 72×72 PNG，使用固定正交相机、底边基准、两侧和顶部余量。取景包含帽子、头发和随模型一起导入的装备。透明表面保留最靠近相机的有效像素，不能还原多层玻璃和实时光照。
- `models-report.json` 的 `menu_preview` 记录动态能力、缩略图状态、未压缩资产字节数及限制。检查 `details(id).capabilities()` 中的 `menu_thumbnail` 和 `menu_phase`。纯 Native 资源包能用位图字体显示静态图。动态预览使用 26.3 混合包中的 Ray 条目和 Adventure 图像组件。
- 旧包可继续使用原有 Ray 预览。定格相位需要新的 `menu_phase` 标记。缺少动作、动作名重复、当前后端无动态能力或旧包无法定格时，优先显示已编译的缩略图。没有可用图片的区域标为 `UNAVAILABLE`。所有区域都不可用时返回空结果。

## 创建私有页面

```java
var page = new MenuPreview.Page("post_fox").play("walk")
    .gallery(MenuPreview.Layout.LEFT, MenuPreview.Strategy.SELECTED_DYNAMIC,
        List.of("post_fox", "brass_skiff", "tide_coffer"));
var handle = api.openMenuPreview(owner, viewer, page, access, render -> {
    var chest = owner.getServer().createInventory(null, 54, render.title());
    // 调用方布置按钮，保留 render.icons() 占用的槽位。
    return chest;
});
```

每次由调用方创建新的 54 槽私有箱子，工厂不可自行打开或重复使用库存。ModelCore 在确认连接、权限和资源包状态后打开页面。玩家需要 `modelcore.preview` 权限。`access` 按实际绘制的模型 ID 检查权限，包括覆盖外观和动作分页。使用非托管资源包时，调用方应在 `access` 中确认玩家已加载对应版本。

| 区域 | `LEFT` | `RIGHT` |
| --- | --- | --- |
| 默认大图 | 左侧 90×90 | 右侧 90×90 |
| 最多四张候选图 | 右侧第 5–8 列 | 左侧第 0–3 列 |
| 装备图标 | 第六行 45–53 槽 | 第六行 45–53 槽 |

列号从零开始，候选图按行依次填充，每张覆盖 2×2 槽。大图从标题基线附近开始，给标题和前五行留出空间。使用 `Camera.FRONT` 或 `Camera.PRODUCT`，也可指定偏航、俯仰、缩放与自动旋转。

调用方负责取消菜单点击和拖动事件，将按钮动作排到下一 tick。捕获当时的句柄，调用 `turn(22.5)`、`zoom(1.2)`、`play("idle")` 或 `update(nextPage)`，成功后保存新句柄。更换标题需要重新打开箱子。旧句柄不能更改或关闭新页。关闭、断线、调用插件停用、预览或 API 停用及资源重载会释放句柄和图标。

## 在自定义纹理菜单中嵌入 Ray 主图

在 Ray 条目的 `.ui.json` 或 `pack/gallery.json` 中合并以下选项。重新构建后将模型目录和资源包一起部署。只需要整模取景时可省略 `component_selection`。聚焦、箭头和组件效果需要[组件导出](scene-components.md)。[检查器](scene-inspector.md)演示了如何按玩家独立切换视口。

```json
{
  "component_selection": true,
  "menu_viewports": [
    {"id":"fit","padding":5},
    {"id":"detail","x":2,"y":3,"width":86,"height":84,
     "clip":[2,4,2,4],"padding":4,"offset_y":2,"auto_fit":true,
     "background":"#142232","opacity":235,"color":"#31E7FF",
     "outline_width":2,"tint":true,"dim":true,"locator":true}
  ]
}
```

每个模型可预编译 1 至 16 个视口，启用后最多支持 256 根含几何的骨骼。省略 `menu_viewports` 即沿用默认绘制。运行时通过 `api.details(id).orElseThrow().menuViewports()` 取得有序 ID 列表。旧目录返回空列表。检查实际绘制的外观模型和动作所在分包。未找到 ID 或无法使用动态 Ray 主图时，显式视口请求会被拒绝。需要兼容旧包或静态缩略图时，由插件改用未设置视口的页面。

| 字段 | 含义和默认值 |
| --- | --- |
| `id` | 必填且唯一，匹配 `[a-z0-9_.-]{1,48}`。 |
| `x`、`y` | 原点在标准 54 格箱子左上角向右 7、向下 17 个 GUI 像素处。向右、向下为正。各为 −128 至 127 的整数，默认 0。 |
| `width`、`height` | 各为 8 至 255 的整数，默认 90。 |
| `clip`、`padding` | 先按 `[左,上,右,下]` 向内裁剪，默认全 0，再在剩余区域内居中取景。留白默认 4，小视口自动减小。均为非负整数，两侧留白后须有正宽高。 |
| `auto_fit`、`offset_x`、`offset_y` | 默认按当前姿态下可见骨骼的投影包围盒适配，透明纹理或空隙会影响视觉留白。关闭后整模保留原始取景，仍可单独聚焦组件。偏移各为 −128 至 127 的整数，默认 0。手动放大或偏移可能裁掉边缘。 |
| `background`、`opacity` | 背景为 `transparent`（默认）或 `#RRGGBB`。不透明度为 0 至 255，透明背景默认 0，彩色背景默认 255。 |
| `color`、`outline_width` | 视口指定染色和描边的 `#RRGGBB` 颜色，默认 `#FFD54A`。描边宽 1 至 4 个帧缓冲像素，默认 1。其他尺寸和位置均为 GUI 像素。 |
| `ping_pong` | 仅在客户端自动播放时往返循环，适合单向开合动作。默认关闭，不改变定格或世界播放。 |
| `tint`、`dim`、`locator` | 默认均关闭。描边时可同时染色、压暗其他组件。箭头跟随目标中索引最小的可见几何骨骼的旋转中心。 |

视口独立定位主图。`Layout` 仍控制候选图，调用方单独安排按钮，避开预览区和 `render.icons()`。仅支持标准 54 格箱子的标题原点。自定义纹理可在 `render.title()` 后追加调用方提供的净宽为零的字形组件 `frameArt`，给模型留透明窗口。不要前置占宽文字。请在目标资源包和客户端上核对叠放顺序、不同 GUI 缩放和窗口调整后的边缘。

以下示例沿用上面的服务、权限与玩家参数，`id` 为已部署的模型，`key` 为几何骨骼的唯一键。

```java
var query = Components.Query.exact(key);
var base = new MenuPreview.Page(id).viewport("fit")
    .camera(new MenuPreview.Camera(22.5, 20, 1, false));
var selected = base.highlight(query, Components.Style.OUTLINE);
var focused = base.focus(query, 1.0);
var combined = selected.viewport("detail").focus(query, 1.0);
var menu = api.openMenuPreview(owner, viewer, combined, access, render ->
    owner.getServer().createInventory(null, 54, render.title().append(frameArt))
).orElseThrow();
```

`selected` 只高亮，`focused` 只聚焦。把 `combined` 换成 `base.highlight(query, Components.Style.ISOLATE).focus(query, 1.0)` 可在隔离时聚焦。聚焦和高亮共用一个组件掩码，同时指定时必须解析为同一选区。`focus(null, amount)` 跟随当前高亮。`amount` 取 0 到 1，四舍五入到 8 档。过渡可在后续刻依次传入 `i / 7.0`，每次更新都需要更换标题。关闭菜单或用户中断时停止调度。

在延迟到下一刻的按钮回调中，使用最新句柄调用 `menu.update(menu.page().unfocus())`，成功后保存返回的新句柄。这样可保留期间手动调整过的相机和当前高亮。`highlight(null)` 单独清除高亮，仍需聚焦时请明确提供目标。退出时关闭最新句柄。

具名视口支持自动旋转。手动偏航为 32 档，俯仰为 −20°、0°、20°、40°，倍率约为 0.707、1、1.414、2。动作索引为 0 至 15，可播放或定格于 0%、50%、100%。以下 1024 档相位说明适用于未使用组件效果及具名视口的普通动态主图。

## 试穿和机器状态

`page.tryOn(appearance, equipment)` 接受世界展示共用的 `ViewerAppearance` 和按挂点命名的物品快照。模型、动作和装备显隐仅对这一页有效。按名称排序展示最多九个可见物品图标。部件显隐和骨骼上的三维挂载受菜单绘制路径限制，可检查 `render.limitations()`。使用这些外观和物品分别需要启用 `modules.viewer-appearance` 和 `modules.attachments`。

通过 `new MenuPreview.Page(id).frame(parameters.frame())` 打开机器页面，数值变化后用 `handle.update(parameters.frame())` 读入新快照。菜单读取一个已解析动作、物品和限制。相位包含 0 与 1 两个端点，普通 Ray 主图分成 1024 档，空动作停在首帧。无世界状态写入、收获事件或掉落事件。需要同时混合多个独立动作时，在世界展示中使用 Native PARTS。

## 三种策略的测量

使用公开的 `blueprints/wayfarers` 三份示例，`post_fox` 大图加三张候选图。三份模型各含 Ray 主条目和 Native 变体。包增量比较开启和关闭缩略图的 ZIP。服务器数据来自 [MenuPreviewsTest](../../plugin/test/MenuPreviewsTest.java)，使用真实服务和目录，模拟玩家与箱子，交替预热各 100 次、采样各 500 次。GPU 数据来自 [menu_gpu.py](../../tools/bench/menu_gpu.py)，Intel RaptorLake-S Mobile，OpenGL 4.5.0 32.0.101.7085，3 倍 GUI、486×270，固定时间，各预热 10 次、采样 100 次。

| 策略 | 动态数量 | ZIP 增量 | 服务端组页中位数 / P95 | GPU 绘制中位数 / P95 |
| --- | ---: | ---: | ---: | ---: |
| `ALL_DYNAMIC` | 4 | 0 B | 21.40 / 34.50 µs | 439.82 / 480.19 µs |
| `THUMBNAILS` | 0 | 8,317 B | 14.80 / 23.90 µs | 38.92 / 44.31 µs |
| `SELECTED_DYNAMIC` | 1 | 8,317 B | 16.60 / 26.20 µs | 179.92 / 186.75 µs |

混合页面的大图区与全动态页面逐像素相同，候选图区与静态页面逐像素相同。这些数值只覆盖上述组页和离屏绘制，不含网络、客户端界面布局、其他游戏渲染或实际打开菜单的端到端时延。
