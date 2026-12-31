# 在工作室里转动模型

[English](../en/dialog.md) · [文档目录](README.md)

使用已加载 26.3 `mixed` 资源包、拥有 `modelcore.preview` 权限的玩家，在测试服执行 `/modelcore preview camera post_fox`。工作室使用支持 GUI 的 Ray 主条目 `post_fox`。动态 Native 变体 `post_fox.native` 只用于世界展示。初次安装见[预览松林邮差狐](getting-started.md)。

- 点一下左箭头或右箭头，模型就朝相应方向转 15°。转满一圈后可以继续转。
- 点放大镜或缩小镜，缩放每次改变 10 个百分点。缩放范围是 60% 到 220%，到头后再点同一按钮，大小不会变。
- 看标题核对角度和百分比。重置视角后，松林邮差狐回到 0°、100%。返回预览后可再选动作。按 Esc 关闭窗口。`/modelcore preview stop` 会停止交互，仍留在屏幕上的对话框要按 Esc 关闭。

## 点击、悬停和过期页面

图标用原版文字边界接收点击。客户端用 `HoverEvent.showText` 显示提示，悬停时不会把鼠标坐标、停留状态或拖动轨迹发回服务端。需要切换模型或试衣时，让玩家点明确的按钮。

每次打开页面，[PreviewViews](../../plugin/src/lab/modelcore/PreviewViews.java) 都给自定义点击 ID 加上新的随机前缀。[PreviewSessions](../../plugin/src/lab/modelcore/PreviewSessions.java) 将事件交到玩家所属线程，检查在线状态、当前页面、资源包和预览权限。切换页面后再到达的旧点击会被忽略。`pause(false)` 和 `afterAction(NONE)` 让服务端按动作替换页面，减少光标跳动。缩放已经到底时，继续点同一方向不会重建页面。

## 图标和画面怎么对齐

`space` 字体提供正负像素位移，`controls` 提供透明命中字形和四个可见图标，`wardrobe` 绘制装扮。文字组件把模型精灵送入原版 `items` 图集。服务端写入颜色标记，客户端核心着色器识别标记并绘制模型。只见文字或方块时，先核对包版本和[核心着色器冲突](compatibility.md)。

[PreviewCamera](../../plugin/src/lab/modelcore/PreviewCamera.java) 用 `angle` 表示 24 个朝向，`zoomPhase` 兼容旧相位，新点击限制在 0–16 档。工作室的大模型、玩家皮肤和时装都用红色通道标签 44，绿色通道为 128 加朝向编号。蓝色通道低 5 位是缩放档，第 5、6 位表示玩家姿势，第 7 位标记细臂。普通试衣间用标签 41。皮肤只识别原版 64×64 贴图中横纵坐标均为 8 到 16 像素的脸部 UV，保留原版帽子图块。

## 从数据纹理到屏幕

1. 编译器写入几何、贴图、骨骼、动作窗口、采样姿态、可见性、材质和空间索引。[gui_vertex.glsl](../../pack/shaders/gui_vertex.glsl) 根据颜色和纹理角标识别载体。
2. [scene.glsl](../../pack/shaders/scene.glsl) 和 [pose.glsl](../../pack/shaders/pose.glsl) 读取当前动作与时间窗口。刚体旋转用四元数插值，位置与缩放连续变化。
3. [trace.glsl](../../pack/shaders/trace.glsl) 求出可见表面，GUI 路径输出颜色和深度。世界里的物品另走[世界渲染路径](rendering.md)。

[原版客户端测试台](../../tools/client/README.md) 能回放预设画面，旧场景可能使用另一套控件。验证点击要在加载插件的服务端上检查标题、模型、返回与关闭后的状态。
