# 越野车部件检查器

[English](../en/scene-inspector.md) · [示例源码](../../examples/integration/SceneInspector.java) · [箱子预览](menu-preview.md) · [部位交互](part-interaction.md)

这是独立的只读 Paper 示例。仓库根工程已包含[林野越野车](../../blueprints/wayfarers/trail_rover.bbmodel)和[组件分组及视口配置](../../blueprints/wayfarers/trail_rover.ui.json)。菜单用 `trail_rover` 的 Ray 主图显示模型、部件效果和动态箭头。使用 JDK 25 在仓库根目录执行以下命令。

```powershell
.\gradlew.bat :modelcore-api:sceneInspectorJar :modelcore-plugin:jar :modelcore-cli:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project . --output build/inspector-pack
```

将 `api/build/examples/SceneInspector.jar` 与同版 ModelCore 安装到测试服，按[完整部署指南](configuration.md)加载 `build/inspector-pack` 中的目录和资源包。启用 API、预览和组件选择，并确认客户端加载了匹配的 26.3 混合包。旧目录缺少 `fit` 时沿用普通主图，聚焦、旋转和箭头按钮会提示重建资源包。第三方插件可自行定义[具名视口及样式](menu-preview.md)。

- 权限为 `sceneinspector.use` 和 `modelcore.preview`。运行 `/inspectrover door` 检查驾驶侧车门，另一个玩家用 `/inspectrover wheels` 选中四轮。另有 `interior` 和 `all`。
- 左侧显示大图。右侧第一、二行按父子路径列出八个部件。悬停查看所属骨骼与路径，点击按精确键选中。第三行四个按钮选择车门、内饰、四轮或整车。第四行翻页、按标签筛选、恢复。第五行切换染色、变暗、隔离或描边。
- 用 `/inspectrover door inset` 查看带底色、内裁剪和向下偏移的视口，按一次 44 查看 3 像素橙色描边。启用组合效果或箭头会切换到对应的专用视口。

| 槽位（从 0 开始） | 操作 |
| --- | --- |
| 35 | 恢复到 292.5° 偏航、20° 俯仰、原始倍率和关门相位，同时取消聚焦、旋转、箭头和高亮。 |
| 41–44 | 染色、压暗其他组件、隔离、描边。再次按 44 切换组合效果，同时启用青色 2 像素描边、染色和压暗。 |
| 45–47 | 左转、右转、切换倍率。 |
| 48–49 | 48 将 `door_left` 依次切换到 0%、50%、100% 和播放。49 临时向右移开选区。 |
| 50 | 聚焦当前选区，再按返回整模取景。完整过渡分七步，每两刻推进一步，保留期间的手动相机变更。可先用 43 隔离再聚焦，也可在 35 恢复后单独聚焦。 |
| 51 | 切换连续旋转。悬停查看实际效果、限制和 LOD。菜单使用固定几何，从世界点击打开时还显示点击时的世界 LOD。 |
| 52–53 | 52 切换 `Locator Arrow` 前景箭头。53 关闭菜单。 |

箭头指向选区内索引最小的可见几何骨骼的旋转中心，随动画与视角更新。它不占用预览区的物品槽。多骨骼选区只标一个点，空节点没有可定位的几何。旋转中心可能位于几何外，箭头也会受视口裁剪。检查动态效果时，可先把门停在 50%，再切换组合描边、箭头、播放和连续旋转，移开鼠标以排除悬停提示的遮挡。

接入插件可在所属主线程调用 `SceneInspector.bind(host, display, regions)`，由 `partInteractions()` 检查权限、距离、遮挡和观察者。使用有名区域，保存返回句柄，在宿主替换或插件停用时关闭。已有区域注册的实例应直接复用原回调，避免重复注册。独立菜单不会自动操作世界载具或修改驾驶状态。

[SceneAnnotation](../../plugin/src/lab/modelcore/api/SceneAnnotation.java) 另行提供文字、箭头和矩形标注的投影计算。锚点可用挂点、模型局部坐标或视口像素。投影返回裁剪后的矩形和深度。前层始终显示，后层使用调用方传入的遮挡结果。此 API 由接入方负责绘制。检查器中的动态箭头直接由 Ray 视口绘制。
