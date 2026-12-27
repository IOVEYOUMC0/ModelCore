[简体中文](MODEL_OPTIONS.md) | [English](MODEL_OPTIONS_EN.md)

# 新增模型选项

这些设置可以写入 `pack/gallery.json` 的模型条目，或放在 `models/<模型名>.ui.json`。未设置的模型继续使用原有射线渲染和默认时钟。

## 光照

```json
{
  "lighting": "ambient"
}
```

- `directional` 是默认值，`flat` 是其兼容别名。GUI 使用预览灯的方向、边缘和工作室环境光，世界空间使用原版方向光与采样到的 lightmap。
- `ambient` 保留世界空间的光照贴图颜色和环境项，移除方向光对面部的分面效果。GUI 只保留工作室环境项。
- `emissive` 让整个模型绕过方向光。雾、物品叠加颜色和颜色调制仍然生效，单个面的发光标记继续有效。

射线后端没有连续顶点法线，因此暂不接受 `smooth`。平滑插值需要普通网格后端提供每顶点法线。

## 编译期 Molang 参数

```json
{
  "molang": {
    "query.health": 20,
    "ysm.head_pitch": 0,
    "variable.phase": 0.25
  }
}
```

`molang` 接受最多 256 个命名数值。数值在资源包构建期送入 Molang 求值器并烘焙到该模型的动作数据，运行期不会更新。需要不同状态时，应为每个参数组构建不同模型 ID 的变体，再由服务端选择相应模型。`tools/import_external.py --parameter QUERY=VALUE` 可自动写入此设置，裸名称会转换为 `query.<名称>`。

这与 BetterModel 的命名查询上下文采用相近的参数组织方式。区别在于 ModelCore 的 GPU 程序没有服务端逐帧函数求值或回读通道，因此当前传送的是编译期参数组和预编译动作变体。

## 外部 PNG 动画

让模型引用外部 `wing.png`，在同一目录放置 `wing.png.mcmeta`。例如，32×32 的 PNG 可按 16×16 的四格从左到右、从上到下编号。

```json
{"animation":{"width":16,"height":16,"frametime":4,"frames":[0,1,{"index":2,"time":8},3],"interpolate":true}}
```

- **Native** 支持静态模型和动态刚体组。编译器把网格或横条整理成竖条，保留帧序、每帧时长和插值设置。时间单位为游戏刻。客户端按图集精灵播放，同一纹理的多个实体共享时钟。暂停骨骼不会暂停材质。不要为 Native 设置 `texture_clock`。
- **Ray** 默认接受逐帧动画。若侧车开启插值，在模型的 `.ui.json` 加入 `"bake_texture_interpolation": true`，按每秒 20 刻烘焙 RGBA 帧。编译器按图块宽度自动分列。每本展开后最多 255 帧，每个模型最多三本，同一立方体的面必须使用同一翻页时钟。双后端模型仍由 Native 保留原版时序。
- `width` 和 `height` 都省略时，帧边长取图像短边。只省略一个维度时，该维度使用整图长度。图片尺寸必须能整除帧大小。源图和帧序各限 4096 帧，Native 单帧最大 4096×4096，重排后竖条最高 16384 像素。仍受内存和图集限制。
- 仅解析 `animation` 节。Blockbench 使用内嵌 PNG 时不会查找同名侧车，内嵌插值需先导出为外部 PNG。Mesh 和 Wardrobe 仅使用静态材质。

## Ray 独立纹理时钟

```json
{
  "texture_clock": {
    "speed": 0.5,
    "start": 0.25,
    "mode": "hold"
  }
}
```

纹理翻页不再直接跟随几何动画的世界时间。时间以秒计算，每本翻页贴图按自己的帧数及 V5 编码的帧率播放，帧率精度为 0.001 FPS。`speed` 是播放倍率，可为 0 至 31.875，步长 0.125。`start` 是 0 至 1 的整段动画相位，会乘以该贴图的帧数。`mode` 支持 `loop` 循环、`once` 播放一次后回到首帧、`hold` 播放一次后停在末帧。速度为 0 时使用 `start` 作为固定相位。几何动画仍由服务器携带的颜色标签控制，因此两者可以独立播放、暂停和停在不同相位。旧 v5 数据没有新特性标志时继续使用原来的 1 倍速循环和四分之一 FPS 精度。

## 世界显示上下文

```json
{
  "world": {
    "display": {
      "gui": {"scale": 0.75, "translation": [0, 1, 0]},
      "firstperson_righthand": {"rotation": [0, -20, 0]}
    }
  }
}
```

可覆盖的原版上下文为 `gui`、`fixed`、`ground`、`head`、`thirdperson_righthand`、`thirdperson_lefthand`、`firstperson_righthand` 和 `firstperson_lefthand`。每个上下文可只写 `rotation`、`translation`、`scale` 中需要调整的项。缩放可用一个数或三轴数组。

## 静态网格后端

```json
{
  "backend": "mesh"
}
```

`ray` 是默认后端。`mesh` 为世界物品载体的每个面生成一个代理四边形。载体 UV 明确选择 2×2 描述符中的角标，描述符再定位对应的 2×2 顶点记录。主载体面与东侧基准面共八个顶点，着色器从 Minecraft 已经烘焙到顶点坐标中的 ItemModel、ItemDisplay、旋转、平移和非等比缩放恢复仿射矩阵，再变换位置和法线。之后交给原版光栅化、插值和深度路径。

该后端仍标记为实验性，有以下明确限制：

- 只支持没有周期动画的静态模型。
- 只替换世界物品载体，GUI 仍使用共享射线核心。
- 支持 directional、ambient、emissive 和逐面发光。
- 原版轮廓路径使用同一批真实顶点，不再追踪代理盒形状。
- 暂不支持 `world.stretch`。
- Mesh 顶点阶段需要图形设备支持 subgroup ballot/broadcast，载体元素占连续的八个 subgroup lane。扩展使用可选 `enable`，Composer 会去重并拒绝覆盖目标的显式 `disable`。没有扩展时资源包仍可加载，但签名 Mesh 载体被裁到屏幕外，不会回退显示小代理盒。
- 每个模型面增加一个代理四边形。性能、阴影和第三方资源包兼容性仍需客户端基准验证。
- `mesh` 不提供 Iris 或任意光影兼容。光影替换核心程序时仍需要专门的接入工作。

## Native 后端

```json
{
  "backend": "native"
}
```

Native 把统一 IR 折回原版物品模型元素，不需要 ModelCore 世界顶点着色器恢复几何。它接受静止盒子、Euler 旋转、UV 四分之一转和多材质。三角面、剪切、镜像负行列式、零厚度、发光面、`world.stretch` 和非 directional 光照会得到明确诊断。

纯 Native 的 `build` 和 `native` 允许用 `--target` 指定 [正式版本](docs/JAVA_COMPILER.md#native-的目标版本)，默认 26.3。1.21.x 的展示实体使用 `item_display: "fixed"`，保留 `world.display.fixed` 给编译器。1.21.5 至 1.21.10 将超出单轴限制的旋转合并为同一实体的复合物品层。每个物品最多 256 层，旋转层要求等比显示缩放。共享方块图集的这六个版本要求动画单帧宽高都是 16 的倍数。

GUI 预览需要 Ray 模型，双后端配置使用 Ray ID 打开预览。需要完整服务端制品但不希望携带核心着色器时，使用显式纯 Native profile：

```powershell
java -jar cli/build/libs/ModelCore-CLI.jar build --project . --output build/native-only --profile native-only
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/native-only
```

该 profile 只接受 `backend=native` 模型，输出目录仍包含 `ModelCore.zip`、`ModelCore-module.zip`、目录、报告和回执。客户端 ZIP 不包含任何核心着色器覆盖、Ray 数据纹理、Mesh 描述符、GUI 或 Wardrobe 资源。服务端仍可加载动态 Native 轨迹并通过 `placeNative` 管理 ItemDisplay。旧的 Python `--native-only` 工具仍作为参考实现保留，但生产构建入口使用 Java CLI。

### 单面贴图的装饰

如果光环、飘带等装饰从一个方向可见，换个角度就消失，先检查该元素是否只有一面有贴图。原版物品会剔除背面。需要双面显示时，可在 `backend: "native"` 或带有 `native_variant` 的模型上设置 `"native_double_sided_planes": true`。

默认关闭，编译器会提示单面元素数量。开启后，仅将恰好一面有贴图的元素沿法线压到原贴图面，在同一位置补反向面并校正 UV。保留旋转中心、刚体分组和原有多面元素。该选项作用于整个模型的 Native 输出，不影响 Ray。若模型刻意使用单向可见的面，请保持关闭。

### 可选的单实体姿态切帧

在 26.x 的模型配置中加入 `native_frames`，可为持续循环的动作额外生成一个原版物品。普通 Native 模型使用以下配置。

```json
{"backend":"native","native_motion":true,"animation":"idle","native_frames":10}
```

在 26.3 混合包中，可用同一份输入同时生成 Ray 和动态 Native。假设模型 ID 为 `fish`，GUI 使用 `fish`，动态世界模型使用 `fish.native`。

```json
{"backend":"ray","native_variant":"motion","animation":"idle","native_frames":20}
```

- 省略该字段时不生成额外姿态。数值仅支持 `10` 或 `20`。20 TPS 下每 2 刻或每刻选一次姿态。每帧采样区间中点，保持到下一帧，可能提前半帧显示动作。位置和父变换仍可独立插值。近景、快速动作和需要与事件精确同步的动作建议保留默认的多部件显示。
- 插件默认仍使用 `PARTS`。在发包模式下，调用 `display.supports(NativeDisplay.Representation.FRAMES)` 检查当前动作，再用 `display.representation(viewer, NativeDisplay.Representation.FRAMES)` 为单个观察者选择。只支持正常速度的闭合循环。暂停、变速和不适用的动作会暂时使用多部件，恢复后重新切帧。双后端模型还可显式选择 `RAY`。插件不会自动检测光影。
- 编译要求动作默认循环、起止姿态闭合，且编译后播放秒数乘帧率为至少 2 的整数。静态或不符合条件的动作保留完整轨迹并在报告中注明。没有可用动作、采样令运动组完全静止或超出资源预算时，构建会报错。每模型最多 1,024 帧、4,096 个物品层（各动作帧数乘组数之和）、4 MiB 未压缩切帧 JSON。1.21.x 的 `fixed` 导出不支持该选项。
- 所有原始组、几何和轨迹仍在。额外的 `modelcore:native_frames/<模型ID>/<动作序号>` 复用子模型，通过 `minecraft:custom_model_data.floats[0]` 从零选帧。每个活动姿态仍包含多个物品层，资源包与客户端模型烘焙开销会增加。`.png.mcmeta` 材质仍按原版图集时钟播放。

## Lightmap 数据旁路

lightmap 旁路是构建开关，不属于单个模型：

```powershell
python -X utf8 pack/make_pack.py --lightmap-telemetry
```

启用后，`core/lightmap.fsh` 把 18 个光照字段的字节写入 lightmap 的 alpha。ModelCore 的传送着色器使用 RGB，完整状态可通过 `telemetry.glsl` 的 `labTelemetry` 和 `labTelemetryVector` 读取。字段顺序为：

| 字段 | 内容 |
|---|---|
| 0–5 | `SkyFactor`、`BlockFactor`、`NightVisionFactor`、`DarknessScale`、`BossOverlayWorldDarkeningFactor`、`BrightnessFactor` |
| 6–8 | `BlockLightTint` |
| 9–11 | `SkyLightColor` |
| 12–14 | `AmbientColor` |
| 15–17 | `NightVisionColor` |

该选项默认关闭，因为原版和其他核心着色器可能把 lightmap alpha 当作颜色透明度。启用构建后需要在原版 OpenGL 与 Vulkan 客户端上重新验证画面和第三方资源包，再决定是否默认发布。

旁路原型目前不能与 `mesh` 后端同时启用，因为普通光栅分支仍由原版物品片段着色器完成，无法像射线分支一样只读取 lightmap RGB。standalone 与 Composer/CraftEngine 模块现在都会携带相同的 lightmap 补丁和启用定义。
