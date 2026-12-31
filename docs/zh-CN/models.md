# 模型与动画

[English](../en/models.md) · [文档目录](README.md) · [渲染后端](rendering.md) · [动作分页、骨骼与几何 LOD](runtime.md) · [运行时扩展](runtime-extensions.md)

要让模型出现在菜单和三维 Tooltip 中，在 26.3 混合包里选 Ray。要在开光影时展示世界模型，可以为同一份源文件另导出 Native 版本。先用下面的松林邮差狐试一遍。已有模型只剩一个盒子时，先看[光影排查](rendering.md#shader-box)。

## 从一份蓝图生成两个模型 ID

准备一个空的 26.3 测试工程，按[插件配置](configuration.md)开启转换器，选择 `mixed` 并设置发包方式。把仓库的 [post_fox.bbmodel](../../blueprints/wayfarers/post_fox.bbmodel) 复制到工程的 `blueprints/pets/post_fox.bbmodel`，在同一目录新建 `post_fox.ui.json`。完整文件如下。

```json
{"import_clips":["idle"],"native_variant":"motion"}
```

重启后，使用有 `modelcore.reload` 权限的账号逐条执行以下命令。每条都要等上一步结束。只在本地编译时，可改用 [Java CLI 查询与构建](building.md#queries)。

```text
/modelcore admin scan
/modelcore admin clips post_fox
/modelcore admin nodes post_fox
/modelcore admin pose post_fox idle 0.5 bone:body
/modelcore admin check post_fox
```

扫描结果应有 `post_fox` 和 `post_fox.native`。前者用 Ray，后者用 Native 刚体动画。源动作应有 `idle`，骨骼应有 `bone:body`，0.5 秒处该骨骼可见。试编译会同时检查这两个 ID。

要发布时，先确认工程包含所有需要保留的模型。运行 `/modelcore admin import` 会重新发布**整个工程**。默认输出在 `plugins/ModelCore/generated/`。用 `/modelcore admin inspect post_fox.native 1 idle` 查看已发布的动作。示例中两个 ID 的 `idle` 均为 3 秒循环。

等同版本客户端成功加载本次 `ModelCore.zip`，再以具有 `modelcore.preview` 和 `modelcore.world` 权限的玩家执行下面的命令。在对话框中确认模型会动，再关闭界面，到世界中观察邮差狐的尾巴。最后一条会清除你放置和跟随的全部个人预览。

```text
/modelcore catalog info post_fox
/modelcore preview dialog post_fox idle
/modelcore preview stop
/modelcore world place post_fox.native idle 1 1
/modelcore world clear
```

## 调整预览角度和世界大小

以下是另一份完整的 `post_fox.ui.json`，只导出 Ray。若要保留上面的双输出，在原文件中合并 `yaw` 到 `world` 的字段即可，保留原来的 `import_clips` 和 `native_variant`，不要再写 `animation`。修改后重新试编译、发布并更新客户端资源包。

```json
{
  "animation": "idle",
  "yaw": 22, "pitch": 29, "spin": 0,
  "scale": 1, "offset": [0, 0],
  "views": {"dialog": {"scale": 0.85, "offset": [0, 2]}},
  "world": {"scale": 0.75, "origin": [0, 0, 0]}
}
```

- `yaw` 是预览起始朝向，默认 24°。`pitch` 默认 16°，范围 −70° 到 70°。`spin` 默认 12 秒转一圈，可选 1–25 秒，设为 0 停止自动旋转。模型仍会播放 `idle`。
- `scale` 默认 1，`offset` 默认 `[0,0]`。`views.chest` 和 `views.dialog` 可单独覆盖它们。上例只把对话框中的模型缩小到 85%。要调整 Tooltip 画布、模型位置和前后景，请改[模板](templates.md)。
- `world.scale` 默认为 1，允许 0.01–64。`world.origin` 指定模型原点，默认 `[0,0,0]`。计算世界边界时，先减去原点，再乘缩放并除以 16 换算成格。最终的摆放朝向由展示调用方决定。

下面的 JSON 示例各自介绍一组选项。合并时把字段放进同一份 `.ui.json` 顶层，先替换示例文件名、动作和骨骼。标有 `.mcmeta` 的贴图示例单独存放。

<a id="import"></a>

## 导入与动作筛选

推荐把源文件放在工程的 `blueprints/` 下。新装默认工程为 `plugins/ModelCore/project/`，`converter.project-root` 留空时使用 `plugins/ModelCore/`。开启 `converter.enabled` 后执行 `/mcore admin modules reload`，用 `/mcore admin paths` 核对路径。目录扫描、试编译和发布见[构建指南](building.md#queries)。

| 来源 | 配置与默认行为 |
|---|---|
| `blueprints/` | 递归扫描 `.bbmodel`、`.geo.json`，使用同目录的 `<名称>.ui.json`。默认导出全部动作。混合包默认 Ray，纯 Native 包默认 Native |
| `models/` | 只扫描第一层，使用同名 `.ui.json`。默认导出主动作，默认后端 Ray |
| `pack/gallery.json` | 数组条目直接写入选项和工程相对路径 `file`。同样默认导出主动作，默认后端 Ray |

三处合计最多 512 个逻辑模型。展开动作分页和 `.native` 变体后，整个工程最多有 4096 个物理模型条目。子目录不参与 ID 命名。蓝图通常使用小写文件名去掉扩展名作 ID，中文等名称会生成 `bb_` 加摘要。用 `id` 指定稳定且唯一的标识，限 1–64 个小写英文字母、数字、点、下划线或短横线。点不能连续或出现在末尾。`name` 是显示名，最多 24 个字符。蓝图的 `file` 由扫描决定。请先把 `.ajmodel` 导出为 `.bbmodel`，并避免使用符号链接。蓝图扩展名必须小写。扫描深度上限为 16，目录与文件合计不超过 16,384 项，最多 512 个模型源文件。同名配置单份不超过 2 MiB，蓝图配置合计不超过 8 MiB。

Blockbench 蓝图优先使用内嵌 PNG。外部 PNG 依次查找 `relative_path`、`name`、`path`、`source`，只允许在模型所在目录及其子目录读取。早于 4.10 的项目可以去掉一个旧式 `../` 前缀后在本地查找，始终不会读取上级目录。原有 `models/` 和画廊保留 `path` 优先于 `name` 的顺序。缺失的候选文件也会参与缓存失效判断。

以 `blueprints/water/fish.geo.json` 为例，同目录默认读取 `fish.png`、`fish.ui.json` 和可选的 `fish.animation.json`。蓝图还识别 `fish.animations.json`。两种动画文件同时存在时，用 `animation_file` 指明其一，或用 `animation_files` 显式列出要合并的文件。Blockbench 若有动画侧车，会优先使用侧车，只有未指定且未发现侧车时才读取内嵌动作。

```json
{
  "id": "fish",
  "animation_file": "fish.animations.json",
  "import_clips": ["swim", "idle"],
  "backend": "native",
  "native_motion": true
}
```

- 共享动作库用 `import_clips` 在解析骨骼轨迹与表达式前按完整名称筛选。关闭分页时写入 1–16 个互不重复、大小写完全匹配的源动作，首个有效项为主动作，导出顺序与列表一致。遗漏的动作计入诊断，选中的动作仍完整校验。不能同时设置 `animation` 或 `animations`。
- `animation` 指定主动作，`animations` 列出附加动作或设为 `"all"`。默认 `animation_import` 为 `strict`，只导出主动作时通常也会解析其他源动作。改用 `"animation_import":"selected"` 可只解析选中动作及 `layers`、`blend` 和 `visibility` 的依赖。仍会检查源文件结构和动作名称，`missing_bones`、`invalid_tracks` 和 `invalid_clips` 都须保持 `error`。
- 未指定主动作时，依次尝试 `idle`、以 `.idle` 结尾的动作、首个动作、绑定姿态。`static` 表示绑定姿态，请给同名源动作改名。Blockbench 仅选 `static` 且没有附加动作、叠加层或显隐配置时会跳过内嵌动作。
- 动态 Native 需至少一个有时长的动作。蓝图选择 Native 且使用 `import_clips` 时，默认开启 `native_motion`。其他动态 Native 配置请显式开启。要导出静态姿态，写 `{"backend":"native","animation":"static"}`。

### 叠加动作和设置播放时间

假设 Ray 模型有 `swim` 和 `wave` 两个动作。下面把 `wave` 以半速叠加在 `swim` 上，权重为 0.25。在这一轮主动作里，附加动作播完后停在末帧。

```json
{
  "animation": "swim",
  "loop_mode": "loop",
  "blend": [
    {"animation": "wave", "mode": "add", "weight": 0.25, "speed": 0.5, "offset": 0, "loop_mode": "hold"}
  ]
}
```

主动作的 `loop_mode` 接受 `loop`、`once` 和 `hold`。`duration` 可把有时长的动作周期设为 0.1–60 秒。`layers` 可列出最多 32 个直接叠加的动作名。要控制每层的时间和权重，改用 `blend`，最多 32 项。每项可设 `mode` 为 `add` 或 `override`，`loop_mode` 为 `loop` 或 `hold`，`speed` 为 0.01–16，`offset` 为非负秒数，`weight` 为 −10 到 10。筛选时会自动解析层引用的源动作。只作为依赖的动作不占导出槽位。展示时的播放倍速另由[世界命令](commands.md)或[插件 API](world-displays.md)设置。

Gecko 的 `particle_effects`、`sound_effects` 和 `timeline` 会按时间保留为事件，调用方可查询并自行触发。Blockbench 的非骨骼效果只会产生警告。

### 几何兼容、绑定与动作分页

`geometry_mode` 默认 `strict`，仅将浮点舍入范围内的极小负轴归零。显式选用 `compatible` 会反射真正反向的轴，连同面方向、UV 与绕序一起处理。零厚度面保留在源数据里，Ray 和试衣间按薄片烘焙，量化前最小半厚度为 0.003 个作者像素。Native 需要双面装饰时可设 `native_double_sided_planes: true`。查看报告中的 `geometry_roundoff_axes`、`geometry_reflected_axes` 与 `geometry_thin_cubes` 核对转换。

```json
{
  "animation_files": ["common.json", "extra.json"],
  "clip_conflict": "last",
  "bone_aliases": {"hand": "/body/left/hand"},
  "retain_hidden": true,
  "initially_hidden": ["/body/left/hand"],
  "clip_page_size": 12,
  "animations": "all"
}
```

- `animation_files` 按顺序合并 1–32 个同目录或子目录文件，与 `animation_file` 互斥。重名默认报错，设置 `clip_conflict` 为 `first` 或 `last` 选择整个动作并记录诊断。别名目标可以是唯一名称、UUID 或以根开头的完整路径。
- `retain_hidden` 保留隐藏组供 Ray 可见性轨迹或 CPU 采样。提供 `initially_hidden` 会替换初始隐藏列表。局部显示仍受父层级控制，`export=false` 永久排除。无法表示这种显隐的后端会拒绝编译。
- Gecko 的 `missing_bones`、`invalid_tracks`、`invalid_clips` 各自默认为 `error`。只有显式设置为 `skip` 才允许对应损失。报告的 `import.actions` 列出每个动作的缺失骨骼和问题，`binding_rate` 统计选中源动作的通道，零通道时为空。全空页或无法编码的姿态仍会失败。
- `clip_page_size` 取 1–16，搭配 `animations: "all"` 或有序的 `import_clips` 使用。分页时省略 `animation`，动作名忽略大小写后仍须唯一。每个物理载体最多 16 个槽位，筛选后连同依赖最多解析 256 个源动作。物理 ID 依次为 `fish`、`fish.p2` 等，双输出另有 `fish.native`、`fish.p2.native` 等。各页独立编码，动态 Native 的轨迹和采样预算按整个动作库合计。
- Ray 的 `sample_budget` 为每个动作的初始验证探针上限，范围 3–300000。自适应细化还受总采样、活动骨骼、内存和时间预算限制。超过预算会报错。

### 挂载附件

假设鱼身有名为 `socket` 的挂点或骨骼，可在 `fish.ui.json` 的顶层加入以下字段。

```json
{
  "attach": [
    {"name":"lamp","file":"light.bbmodel","to":"socket","animation":"static","position":[0,1,0],"scale":0.5}
  ]
}
```

若 `light.bbmodel` 仅用作附件，蓝图目录内的 `light.ui.json` 只写 `{"standalone":false}`。挂载时由父模型的 `attach` 条目指定子模型选项。要筛选附件动作，可把条目中的 `"animation":"static"` 换成 `"import_clips":["gesture"]`，仅允许一个动作。子动作周期与父动作不对齐时随父动作重启。

附件、外部纹理和侧车路径相对当前模型目录，只能指向该目录或下级目录。挂载支持 `position`、`rotation` 和正等比 `scale`，不允许挂到 `neverRender` 层级。每个父模型最多 16 个直接附件，嵌套最多 4 层，含根模型共 64 个文件。可用 `nodes` 查找挂载后的节点，如 `bone:lamp/bracket`。

## Ray 与 Mesh 光照

```json
{
  "lighting": "ambient"
}
```

- `directional` 是默认值，`flat` 是其兼容别名。GUI 使用预览灯的方向、边缘和工作室环境光，世界空间使用原版方向光与采样到的 lightmap。
- `ambient` 保留世界空间的光照贴图颜色和环境项，移除方向光对面部的分面效果。GUI 只保留工作室环境项。
- `emissive` 让整个模型绕过方向光。雾、物品叠加颜色和颜色调制仍然生效，单个面的发光标记继续有效。

`smooth` 需要连续的逐顶点法线，Ray 没有这种数据。Native 接受 `directional` 和 `emissive`，不使用 Ray 的别名 `flat`。

<a id="molang"></a>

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

`molang` 接受最多 256 个命名数值。对依赖实体状态的查询，可在配置中显式绑定已知值，如 `"molang":{"query.yaw_speed":0}`。资源包动作使用这些固定值。可为少量离散状态预编译多个模型 ID，在服务端按需切换。连续参数可传给服务端骨骼采样器，无需重建资源包，但不会自动写入 Ray、Mesh 或 Native 的客户端姿态。

独立工具用 `Molang.inspect(expression)` 查看输入及诊断。插件通过 `BoneSampler.inputs(clip)` 查询动作依赖，使用 `BoneSampler.Mix` 传入 `Queries`。提供器读取调用方准备的快照，同一次采样可能多次调用。返回 `OptionalDouble.empty()` 沿用烘焙基线。采样可在后台执行，避免在回调内操作游戏实体。

| 分类 | 处理方式 |
|---|---|
| `CONSTANT` | 不依赖外部输入的字面量或计算 |
| `TIME` | `query.anim_time` 始终为动作局部秒数。默认 `life_time` 为层时钟、`delta_time` 为 0.05 秒、`time_stamp` 按 20 Hz 计数。提供器可覆盖后三项 |
| `SERVER` | 数值输入如 `query.health`、`query.ground_speed`、`ysm.head_pitch`，需显式基线和调用方的实时值。别名 `q.` 与 `v.` 分别展开为 `query.` 与 `variable.` |
| `CLIENT` | 第一人称、镜头距离等需要客户端信息的输入。原版数据通道没有把这些值交给服务端，需自行提供或固定 |
| `COMPLEX` | 自定义函数或无法解析的表达式。检查 `diagnostic`。随机族会报错，不推断随机结果 |

自定义函数需绑定完整函数名。例如 `mod.read('LeftHand', q.health).x` 需要 `"mod.read().x": 0` 和 `"query.health": 20`。查询回调收到 `mod.read().x` 及最多 16 个参数，数值为 `Double`，字符串保留大小写。烘焙时函数使用固定返回值。可用 `v.size ?? 1` 为直接变量指定回退，零值仍有效。二元条件 `v.enabled ? 5` 为假时取零。未绑定输入继续报错。

<a id="png"></a>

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

纹理翻页与骨骼动作使用独立时钟。时间以秒计算，每本翻页贴图按自己的帧数及 V5 编码的帧率播放，帧率精度为 0.001 FPS。`speed` 是播放倍率，可为 0 至 31.875，步长 0.125。`start` 是 0 至 1 的整段动画相位，会乘以该贴图的帧数。`mode` 支持 `loop` 循环、`once` 播放一次后回到首帧、`hold` 播放一次后停在末帧。速度为 0 时使用 `start` 作为固定相位。几何动画仍由服务器携带的颜色标签控制，因此两者可以独立播放、暂停和停在不同相位。旧 v5 数据没有新特性标志时继续使用原来的 1 倍速循环和四分之一 FPS 精度。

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

可覆盖的原版上下文为 `gui`、`fixed`、`ground`、`head`、`thirdperson_righthand`、`thirdperson_lefthand`、`firstperson_righthand` 和 `firstperson_lefthand`。每个上下文可只写 `rotation`、`translation`、`scale` 中需要调整的项。缩放可用一个数或三轴数组。在 1.21.x 中，`fixed` 由编译器用于世界展示，请勿覆盖。这里的 `gui` 控制原版物品在 GUI 中的变换。ModelCore 预览使用前面的 `views`。

## 静态网格后端

```json
{
  "backend": "mesh",
  "animation": "static"
}
```

混合包默认用 `ray`。`mesh` 为世界物品载体的每个面生成一个代理四边形。载体 UV 明确选择 2×2 描述符中的角标，描述符再定位对应的 2×2 顶点记录，记录中有物品模型空间的原始位置、纹理坐标差值和法线。主载体面与东侧基准面共八个顶点，着色器从 Minecraft 已经烘焙到顶点坐标中的 ItemModel、ItemDisplay、旋转、平移和非等比缩放恢复仿射矩阵，再变换位置和法线。之后交给原版光栅化、插值和深度路径。

在真实客户端使用实验性的 Mesh 前，请留意下列限制。

- 只支持静态贴图和绑定姿态。
- Mesh 只用于世界物品。完整构建的能力报告不会为 Mesh 标记 `gui`。需要菜单预览或三维 Tooltip 时，请另用 Ray 模型。
- 支持 directional、ambient、emissive 和逐面发光。
- 原版轮廓路径使用同一批真实顶点。
- 暂不支持 `world.stretch`。
- Mesh 顶点阶段需要图形设备支持 subgroup ballot/broadcast，载体元素占连续的八个 subgroup lane。扩展使用可选 `enable`，Composer 会去重并拒绝覆盖目标的显式 `disable`。没有扩展时资源包仍可加载，但签名 Mesh 载体被裁到屏幕外，不会回退显示小代理盒。
- 每个模型面增加一个代理四边形。性能、阴影和第三方资源包兼容性仍需客户端基准验证。
- `mesh` 不提供 Iris 或任意光影兼容。光影替换核心程序时仍需要专门的接入工作。

<a id="native"></a>

## Native 后端

```json
{
  "backend": "native",
  "animation": "static"
}
```

Native 将模型转换为原版物品元素，支持长方体、平面、欧拉角旋转、多材质和以 90° 为步长的 UV 旋转。一个轴可以为零厚度，退化成线或点的元素无法显示。导出会拒绝三角面、剪切、负行列式的镜像变换、初始隐藏的骨骼、`world.stretch`、`texture_clock` 和 `directional`、`emissive` 以外的光照。动态刚体还要求各组轨迹能分解，不允许阶跃或显隐切换。

<a id="native-light"></a>
### Native 发光纹理

在 Blockbench 纹理记录里设置 `"render_mode":"emissive"`，引用该纹理的面会得到原版 `"light_emission":15`。普通面继承盒子的整数 `light_emission`，范围为 0 到 15，省略时为 0。模型选项 `"lighting":"emissive"` 将整个模型设为 15。默认的 `directional` 可以保留局部发光。无需添加特殊文件名后缀、额外描边层或客户端 Mod。

纯 Native 允许同一盒子混合普通面与发光面。原版每个元素只有一个亮度下限，编译器会按需将不同亮度的面拆成两个元素，保留骨骼、枢轴、UV、材质动画和 LOD 归属。每个有面积的面只输出一次，不增加展示实体或姿态更新。拆分结果计入 5000 盒子的场景上限。报告 `capabilities.emissive_faces` 标记发光能力，有拆分时 `source_cubes` 是拆分前有效盒数，`material_splits` 是额外元素数，`input_cubes` 是进入几何处理的盒数。

双输出 `native_variant` 与 Ray 共用源场景。请把不同亮度的面分成不同的源盒子，或将整盒设为 15。Ray 保留原有的整盒发光语义。Native 的数值是方块光和天空光的下限，较强的环境光会覆盖较低的值。原版方向明暗、雾和染色仍然有效，不会照亮周边方块，也不会设置实体发光描边。见[三灯示例与 API](../../examples/native-light/README.md)。

### 目标版本与部署

纯 Native 的 `build` 和 `native` 允许用 `--target` 指定 [正式版本](building.md#targets)，默认 26.3。1.21.x 的展示实体使用 `item_display: "fixed"`，保留 `world.display.fixed` 给编译器。1.21.5 至 1.21.10 将超出单轴限制的旋转合并为同一实体的复合物品层。每个物品最多 256 层，旋转层要求等比显示缩放。共享方块图集的这六个版本要求动画单帧宽高都是 16 的倍数。

GUI 预览使用双输出中的 Ray ID。需要完整服务端制品且只展示 Native 时，可在仓库根目录运行下列命令。

```powershell
java -jar cli/build/libs/ModelCore-CLI.jar build --project native-project --output build/native-only --profile native-only
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/native-only
```

先按[静态秘匣示例](building.md#targets)准备只含 Native 模型的独立 `native-project/`。仓库默认工程含 Ray 模型，直接使用会失败。输出目录保留 `ModelCore.zip`、`ModelCore-module.zip`、`models.tsv`、`models-report.json` 和 `build.json`。客户端 ZIP 省略核心着色器、Ray 数据纹理、Mesh 描述符、常规预览和时装资源。若工程包含[模板](templates.md)，仍会打包模板图片。服务端可继续加载动态轨迹，用 [`placeNative`](world-displays.md) 管理展示实体。

Native 可用 `cull` 剔除确认被遮挡的内面，用 `geometry_lod` 生成远距简化资源。动态 Native 还可用 `runtime_bones` 导出可控骨骼，用 `runtime_locators` 导出只读挂点。这些选项默认关闭，完整示例见[运行时指南](runtime.md)。

### 单面贴图的装饰

如果光环、飘带等装饰从一个方向可见，换个角度就消失，先检查该元素是否只有一面有贴图。原版物品会剔除背面。需要双面显示时，可在 `backend: "native"` 或带有 `native_variant` 的模型上设置 `"native_double_sided_planes": true`。

默认关闭时，编译器会提示单面元素数量。开启后，只有一个贴图面的长方体会沿法线压到原贴图面，在原位补反向面并校正 UV。零厚度平面只检查正反两面，边缘贴图不算背面。编译器保留旋转中心、刚体分组和已有多面立体元素。该选项只影响整个模型的 Native 输出。若刻意使用单向可见的面，请保持关闭。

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

## 按现象排查

| 现象 | 检查与处理 |
|---|---|
| `scan` 能看到，菜单里没有 | `scan` 显示的是源工程。发布后执行 `/modelcore catalog info post_fox`，核对 ID、`gui` 能力和已加载的资源包。手动 TSV 不含能力报告 |
| 模型在世界里变成盒子 | 暂时关掉光影复查。在混合包里确认 `.native` 已发布，显式放置它。详见[光影排查](rendering.md#shader-box) |
| `invalid or duplicate id` | 检查同名文件、已有画廊和分页后缀。给每个源模型单独指定 `id`，连同 `.p2`、`.native` 等后缀一起控制在 64 个字符以内 |
| `import_clips` 报错 | 去掉同一层的 `animation`、`animations`。用 `clips` 复制完整名称，确认大小写，超过 16 个时加 `clip_page_size` |
| `Native requires a static pose or native_motion=true` | 带动作的蓝图只写 `backend` 会默认选中全部动作。单独导出 Native 时选 `animation: "static"` 或启用 `native_motion`。双输出继承主模型的动作选择，主模型保留 `idle` 时用 `native_variant: "motion"` |
| 图片丢失或不动 | 按日志里的文件名检查大小写和目录。内嵌 PNG 会优先使用。要读 `.png.mcmeta`，先让模型引用外部 PNG，再按[贴图说明](#png)检查帧尺寸与插值 |
| 飘带从背后消失，或透明层互相遮住 | 先用不透明测试贴图区分背面剔除和透明混合。前者检查单面装饰，后者逐层隐藏重叠面，检查重合平面、贴图 alpha 和光影设置。Ray 的 GUI 透明路径每条射线最多检查 5 层 |
| 朝向或大小不对 | 先用 `spin: 0` 固定预览，再核对 `yaw`、`pitch` 和 `views`。世界模型另查 `world.origin`、`world.scale`、物品上下文和放置时的缩放 |

## 实验性的 Lightmap 数据旁路

此原型仅供 Python 参考编译器研究。Java CLI 和插件没有对应的生产构建开关。若要复算，先准备[Python 参考环境](building.md#tests)，将 `MODELCORE_CLIENT_JAR` 指向 26.3 的客户端 JAR。在仓库根目录执行，选一个新的专用输出目录，避免覆盖现有制品。

```powershell
python -B -X utf8 pack/make_pack.py --lightmap-telemetry --output build/lightmap-experiment
```

启用后，`core/lightmap.fsh` 把 18 个光照字段的字节写入 lightmap 的 alpha。ModelCore 的传送着色器使用 RGB，完整状态可通过 `telemetry.glsl` 的 `labTelemetry` 和 `labTelemetryVector` 读取。下表按顺序列出各字段。

| 字段 | 内容 |
|---|---|
| 0–5 | `SkyFactor`、`BlockFactor`、`NightVisionFactor`、`DarknessScale`、`BossOverlayWorldDarkeningFactor`、`BrightnessFactor` |
| 6–8 | `BlockLightTint` |
| 9–11 | `SkyLightColor` |
| 12–14 | `AmbientColor` |
| 15–17 | `NightVisionColor` |

该选项默认关闭，因为原版和其他核心着色器可能把 lightmap alpha 当作颜色透明度。启用构建后需要在原版 OpenGL 与 Vulkan 客户端上重新验证画面和第三方资源包，再决定是否默认发布。

旁路原型目前不能与 `mesh` 后端同时启用，因为普通光栅分支仍由原版物品片段着色器完成，无法像射线分支一样只读取 lightmap RGB。独立资源包与供 Composer 或 CraftEngine 使用的模块携带相同的 lightmap 补丁和启用定义。
