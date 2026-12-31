# 选择动作、切换几何精度和控制骨骼

[English](../en/runtime.md) · [模型选项](models.md) · [插件 API](plugin-api.md) · [验证记录](reports/runtime-2026-12-29.md) · [运行时扩展](runtime-extensions.md)

需要动态表达式、状态机或攻击事件时，请继续阅读 [Signal 接入示例](animation-runtime.md)和[动画配置](animation-config.md)。

## 用 Pilot 验证安装

[示例工程](../../examples/runtime/pack/gallery.json)自带模型、贴图和三个源动作。它用 Ray 提供菜单预览，用 `pilot.native` 展示可动的原版物品。故意留坏的 `attack` 用于复现筛选行为。它不会出现在生成的播放列表里。

在仓库根目录用 JDK 25 运行以下命令。请用新的输出目录，重复试验可复用缓存。其他系统将 `.\gradlew.bat` 换成 `./gradlew`。

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-plugin:check :modelcore-api:check
$cli = "cli/build/libs/ModelCore-CLI.jar"
java -jar $cli diagnose --animations --project examples/runtime --model pilot
java -jar $cli build --project examples/runtime --output build/pilot --jobs 2
java -jar $cli check --output build/pilot
```

在独占的 26.3 测试服安装 `plugin/build/libs/ModelCore.jar`。按[完整工程部署](configuration.md)开启转换器，选择 `mixed`、目标 `26.3` 和 `display-transport: packet`。将示例的 `pack/` 放到空测试工程根目录，停服后把 `build/pilot/` 的五个文件一并放到 `plugins/ModelCore/generated/`。让下载地址实际提供这次的 `ModelCore.zip`，完整重启并确认两名同版玩家状态均为 `LOADED`。合包时由外部管理器确认当前资源版本。只复制 TSV 无法加载动作轨道。

用有 `modelcore.world` 权限的玩家执行 `/modelcore world place pilot.native walk 1 1`。让两名玩家分别距离模型 4 格和 35 格，对换位置。应能看见远处的饰片和背包消失，身体动作保持连续。用 `/modelcore world clear` 清除自己放置的预览。要验证转头和手部跟随，可运行下方示例，或先在无游戏环境执行 `.\gradlew.bat :modelcore-plugin:test --tests "*RuntimePipelineTest"`。

## 只绑定需要的动作

新键写在 `pack/gallery.json` 的模型对象或对应的 `.ui.json`，与 Tooltip 模板 YAML 分开。`animation_import` 默认 `strict`，保持既有校验和静态捷径。选择模式仍读取全文件、检查 JSON、路径、标识及预算，随后只绑定命中的动作和它们的依赖。候选列表先取首个存在的动作，已命中但损坏会报错。叠加、混合和显隐引用也会参与解析，附件按各自来源解析。合成专用依赖不占播放槽。

```json
{"animation_import":"selected","animation":["idle","stand","static"],"animations":["walk"]}
```

在示例副本中删掉 `animations`、保留 `"animation":"idle"` 即可只选 idle。`models-report.json` 的 `import` 中，`discovered_count` 为 3，`parsed_count`、`bound` 和 `packed_slots` 都为 1，`skipped` 为 `walk` 和 `attack`。后者的 `bones.missing_wrist.rotation` 无法绑定。选它或将它作为依赖会报错。`diagnose --animations` 独立尝试所有源动作，按动作输出来源、依赖、缺骨、表达式输入和后端冲突。`stage=source_binding` 和 `backend_compiled=false` 表明仍须正式构建。诊断成功运行时也应检查 `failed` 和 `selection_issues`。

## 超过 16 个动作

将 `animation`、`animations` 换成 `"import_clips":["idle","walk"],"clip_page_size":1`，可用同一模型演示两页。对完整、有效的库可配置 `"animations":"all","clip_page_size":16` 并省略 `animation`。每页 1–16 个动作，全库最多 256 个，完整名称忽略大小写后必须唯一。未启用分页时保留原上限。一个工程最多 512 个逻辑输入、4096 个物理条目，几何层不新增目录条目。

- `api.actions("pilot.native")` 查完整 Native 库，`api.actions("pilot.p2.native")` 只查指定页。`display.playAnimation("walk")` 在库内先匹配全名，再匹配唯一的点号后缀，忽略大小写。歧义或不存在时保留原动作。`play(DisplayAnimation.looping(0))` 仍指当前页槽 0。每次显式播放都重新起播。`Locomotion` 的两个自动动作应放在同一页，手动切换物理模型后需重新绑定才恢复自动切换。
- 不改 24 位载体及 4 位动作号。第 120 个动作在每页 16 个时使用第 8 页、槽 7。Native 各页共享绑定基准和部件划分，切换时保留实体与骨骼覆盖。Ray 改用目标页物品。跨页后按实际模型 ID 重新取得采样帧。重新发布时单物品按同页动作名重映射，缺失或歧义则回收。[同步的普通 PARTS](plugin-api.md) 可保留未变化的具名片段并更新所在槽。动态组与新资源不兼容时整体回收并通知监听器。

## 几何和更新频率

`cull` 和 `geometry_lod.enabled` 默认关闭，可独立使用。示例的 Native 部分采用以下设置。

```json
{
  "cull": true,
  "geometry_lod": {
    "enabled": true, "hysteresis": 2,
    "protect": ["body","head","arm"],
    "levels": [
      {"distance":12,"auto":["trim"],"max_size":1.1},
      {"distance":28,"exclude":["pack"]}
    ]
  },
  "runtime_bones":["head","arm"],
  "runtime_locators":["hand_tip"]
}
```

`cull` 按导出浮点坐标检查同一源骨骼上轴向一致、不透明、六面封闭的盒子。只去掉被完整覆盖的接触面或完全内嵌的盒子。薄片、缺面、旋转、透明或动态纹理等保守保留。有几何反射记录时整个场景关闭剔除。每层最多比较 400 万对，达到限制时保留余面并警告。每层从完整几何重新判断遮挡。Native 保守保留[发光元素](models.md#native-light)和按亮度拆分的材质面，不把它们当成完整遮挡盒。Ray 和 Mesh 保留求交与三角形，报告 `backend_preserves_intersections`。

`geometry_lod` 是有损简化。LOD0 保留完整外观，此后可增加 1–4 档，按距离累积删除，最远阈值 256 格。`exclude` 选择指定骨骼上的方块，`auto` 遍历指定子树，按绑定空间包围盒最长边不超过 `max_size` 作者像素筛选。两者取并集。`protect` 和导出的控制骨骼、挂点所在骨骼及所需祖先优先保护，冲突写入警告。请把轮廓、手持物等关键几何显式列入保护名单。未命中时复用前一档资源。不会自动识别饰品。

首次观察按 12、28 格分档。滞回 2 格时，外移到 14、30 格才降档，内移到小于 26、10 格才升档。首个阈值须大于滞回值，后续间距须大于两倍滞回值。`geometry_lod.levels` 报告剩余方块 `cubes`、实际写出的非空方块 `exported_cubes`、面数 `faces`、部件槽 `parts`、可见部件 `visible_parts` 和新增未压缩字节 `extra_bytes`。面数可用来比较几何负担，不能推算帧率。

单物品 Native 和动态 PARTS 的 packet 路径按连接选择资源。`geometry(viewer)` 返回档位、面数、切换次数和原因，尚未观察或使用其他表示时档位为 −1。`geometryLevel(0/1/2)` 表示分别传入一个整数固定整个实例，`geometryLevel(-1)` 恢复按距离选择。Bukkit 共享实体固定 LOD0，拒绝强制切档。FRAMES 和 RAY 是独立表示。`native-motion.distance` 仍控制动画采样节拍。切几何不重置动作，也不减少已分配的部件实体。

## 第三方插件

按[依赖说明](plugin-api.md)使用匹配版 Paper、ModelCore API 和涉及公开模块类型时的 Composer。主版本 2，修订 1。将 [ModelCoreProbe](../../examples/integration/ModelCoreProbe.java) 和 [RuntimePilot](../../examples/integration/RuntimePilot.java) 加到调用方，在 Paper 主线程调用。探针先检查旧接口，再按需加载适配器。服务能力、模型导出节点和观察者实际表示需分别检查。

```java
var session = example.RuntimePilot.start(owner, viewer).orElseThrow();
// 在后续命令或事件中操作保存的 session
session.geometryLevel(1);
session.geometryLevel(-1);
session.restorePose();
session.pose();
session.close();
```

`start` 给玩家侧边挂一个模型，转头 30°、抬臂 90°，仅向该玩家发送手部挂点粒子。每位玩家保留自己的会话并在退出或停用时关闭。直接操作已有 `NativeDisplay` 时可用以下调用。

```java
display.playAnimation("walk");
display.setBoneOverride("bone:head", BoneOverride.rotate(0, 1, 0, 1));
BonePose tip = display.bonePose("locator:hand_tip");
display.clearBoneOverride("bone:head");
```

- `runtime_bones` 和 `runtime_locators` 要求 `native_motion: true` 或 `native_variant: "motion"`。用 `boneNodes()` 取得稳定键与写权限，祖先和挂点默认只读。最多保留 128 个节点、64 个部件。库内轨道总计上限 1 MiB，骨骼和方块采样预算分别为 100 万和 400 万。独立控制会阻止不同控制链合并。
- `setBoneOverrides(Map)` 整批校验。ADD 在父轴上加平移、右乘旋转、乘统一缩放。REPLACE 只替换给定通道。平移每轴 ±256 作者像素，四元数顺序 xyzw，非零后归一化，缩放 1/16–16，沿控制链的合成缩放比须在 1/256–256。控制链要求正等比缩放，拒绝无法表示的全局旋转、剪切、奇异和非有限值。活动覆盖关闭不安全的展示宽高裁剪。纯 Ray 和 Mesh 没有此写接口。
- 活动覆盖使同一实例的所有观察者暂时使用 PARTS。`preferredRepresentation` 保留偏好，`representation` 表示实际使用。清除后按当前逻辑时刻恢复兼容表示。`bonePose` 是不可变快照，`local`、`model` 为作者像素，`world` 为格，均为行主序 3×4 矩阵，最后一列是枢轴或挂点。客户端插值可能滞后。`NativeSampler` 保留未叠加的离线语义。
- 展示、宿主和玩家操作留在所属线程，后台只用不可变快照。本示例使用 Paper 主线程，不声明完整 Folia 支持。旧配置可沿用。开启新功能需重建并重新分发包，使用同一代插件与制品。回退时恢复上一套插件、配置和完整五件套，重新确认每个连接的资源版本。
