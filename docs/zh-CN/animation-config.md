# 配置分层动画和事件

[English](../en/animation-config.md) · [动作分页、LOD 和骨骼](runtime.md) · [插件 API](plugin-api.md) · [运行时扩展](runtime-extensions.md)

## 用 Signal 验证配置

打开[完整配置](../../examples/actor/pack/gallery.json)、[骨架](../../examples/actor/pack/actor.geo.json)和[动作](../../examples/actor/pack/actor.animation.json)。Signal 有十个动作。菜单使用 Ray 模型 `actor`，世界展示或实体绑定使用 `actor.native`。让宿主走动时触发 `attack`，右臂应挥动，双腿保持原步态。动作正常推进到 0.40 秒时，订阅者会收到带 `weapon_tip` 世界姿态的 `attack_hit`。示例不造成伤害。

用 JDK 25 在仓库根目录运行。选一个空的输出目录，避开正在运行的服务器。

```powershell
.\gradlew.bat :modelcore-cli:jar
$cli = "cli/build/libs/ModelCore-CLI.jar"
java -jar $cli diagnose --animations --project examples/actor --model actor
java -jar $cli build --project examples/actor --output build/actor-check --jobs 2
java -jar $cli check --output build/actor-check
```

`diagnose` 会尝试绑定所有源动作，包括明确排除的动作。查看 `selection_issues`、`failed` 和每个动作的 `via`。正式构建和制品校验还会检查状态机、挂点及 Native 限制。在 `models-report.json` 中找到 `actor.native`，确认 `capabilities.runtime_animation` 为 `true`。按[配置与发包](configuration.md)部署同一次构建的完整制品。

## 选择后端和动作

把配置写在 `pack/gallery.json` 的模型条目里，或与源文件同名的 `models/<名称>.ui.json` 中。蓝图也支持同目录的 `.ui.json`。以下对象可用于已有 `idle` 和 `attack` 的 Native 模型，仅开放控制器，由插件安排播放。

```json
{
  "backend": "native",
  "native_motion": true,
  "animation_import": "selected",
  "animation": "idle",
  "animations": ["attack"],
  "runtime_animation": {"enabled": true}
}
```

- 默认关闭。双后端用 `"backend":"ray","native_variant":"motion"` 代替上例的前两个字段。Ray、物品和菜单使用构建时基准姿态。动态表达式、分层和骨骼覆盖由 Native 实例在服务端计算，需要时切到 PARTS。
- `animation_import` 默认为 `strict`。使用 `selected` 时，状态和标记引用的动作会自动加入播放列表。请填写源文件中的完整动作名，区分大小写。未设置 `animation` 且配置了运行时引用时，选择模式以首个引用作为首槽。需要固定顺序就显式指定首槽。
- `import_clips` 是明确的允许列表，替代 `animation` 和 `animations`。所有状态和标记引用都必须在列表内。超过 16 个动作时加入 `"clip_page_size":16`，每页 1–16 个动作，全库上限 256。一个状态层可跨页使用动作。显式分页却省略 `import_clips` 会选择全库。运行时动作时长必须大于 0 秒且不超过 3600 秒，`missing_bones`、`invalid_tracks` 和 `invalid_clips` 均要求 `error`。
- 启用后导出完整骨架和挂点，合计最多 128 个节点。保留 `runtime_bones` 指定 API 可写骨骼。显式 `runtime_bones`、`runtime_locators` 及其祖先还受几何 LOD 保护。只支持正、均匀的局部缩放，单骨上限 64，整条父链缩放积为 1/4096 到 4096。动态显隐和镜像缩放不受支持。

## 配置输入

`runtime_animation.variables` 最多声明 64 个变量。名称只用小写字母、数字和下划线，首字符不能是数字，最长 64 个字符。每个实例独立保存变量，插件用短名批量更新，表达式用 `v.offset` 或 `variable.offset` 读取。

```json
{
  "offset": {"type": "number", "min": -60, "max": 60, "default": 0, "persistent": true},
  "armed": {"type": "boolean", "default": false}
}
```

数值默认范围为 −65536 到 65536，默认值为 0。自定义上下限的绝对值须小于 1000000。布尔值在表达式和 API 中是 0 或 1。`persistent` 默认关闭，开启后该值可进入持久绑定的变量清单。还需绑定方开启持久化。它不会保存播放位置、订阅或历史命中事件。

| 输入 | 单位及无宿主时的值 |
| --- | --- |
| `q.anim_time`、`q.life_time`、`q.delta_time` | 当前动作时间、实例存活时间和本步时长，单位为秒。正常速度下每步 0.05 秒 |
| `q.ground_speed`、`q.vertical_speed` | 方块/秒，默认 0，传送时重置 |
| `q.health`、`q.max_health` | 生命值和上限，默认均为 20 |
| `q.is_on_ground`、`q.is_sneaking`、`q.is_sprinting`、`q.is_swimming`、`q.is_riding` | 默认仅着地为 1 |
| `q.head_y_rotation`、`q.head_x_rotation` | 头部偏航和俯仰，单位为度，默认 0 |

`q.` 与 `query.` 等价。动作关键帧、源动作 `blend_weight`、状态 `weight` 和转换 `when` 都可使用受限 Molang。Signal 以 `query.health / query.max_health * 40 + variable.offset` 控制头部。生命值分别为 10/20 和 20/20，偏移分别为 5 和 0 时，结果是 25° 和 40°。

源动作中的固定 `molang` 参数继续使用构建时的值。编辑器占位符或固定参数与实例变量同名时，请删除固定值或改名。表达式可以使用 `t.` 临时量和源动作内的局部赋值，不能写入声明的外部变量。未知查询、脚本、外部函数和随机函数会被拒绝。单个表达式最多 1024 个字符，展开成本最多 512，单动作成本最多 65536。遇到求值异常可从 `controller.snapshot().faults()` 和 `diagnostic()` 排查。

## 组合动作层

`runtime_animation` 下的 `masks`、`layers`、`markers` 都可省略。未配置层时，实例从单个 `base` 轨道开始。插件可以用 `controller().play(...)` 替换它或另加轨道。配置层后，控制器从各层的 `initial` 开始，层 ID 保留给状态机。启用控制器的实例请使用控制器切换动作。

| 配置位置 | 用法 |
| --- | --- |
| `masks.<名称>` | 用 `include`、`include_subtrees` 选择骨骼或子树，再应用 `exclude`、`exclude_subtrees`。省略两项包含规则时从全骨架开始。可用唯一名称、稳定 ID、节点键或 `/root/body/right_arm` 这样的完整路径。歧义、未命中和空遮罩会报错 |
| `layers[]` | 每层需有唯一 `id`、`initial` 和 `states`。可设置 `mask` 及整数 `priority`，默认 0，范围 −32768 到 32767 |
| `states.<名称>` | `{}` 是空状态。`clip` 指定动作，`loop` 支持 `true` 或 `"loop"`、`false` 或 `"once"`、`"hold"`。默认循环。`speed` 为 0.001–16，`weight` 为 0–1，两者默认 1 |
| `transitions[]` | 指定 `from` 和 `to`。`from:"*"` 匹配任意可转换状态。条件可用 `trigger`、`when` 和 `"on":"finished"`。完成规则需明确指定带非循环动作的起点 |
| 转换时序 | 状态和规则都可设置 `min_hold`，取较大者。规则的 `cooldown` 控制再次使用同一规则的间隔。两者均为 0–3600 秒。`fade` 为 0–60 秒，三者默认 0 |

规则按层优先级、规则优先级从高到低判断，同级按声明顺序。触发器在下一次未暂停的逻辑步参与判定，同名输入合并，消费一次，未命中则过期。默认状态允许打断。`interruptible:false` 会阻止普通转换，`interrupt:true` 可越过此限制和最短保持时间。`exclusive:true` 会停止其他轨道并锁定其他层。`terminal:true` 禁止自动离开。插件用 `force` 锁定某层状态，`release` 让该层返回初始状态，`reset` 重启整个控制器。

Signal 从静止进入行走需要速度大于 0.15，回到静止需要低于 0.08，避免临界值附近频繁切换。`breathing` 层向上身叠加呼吸。`action` 层收到 `attack` 后只控制右臂，收到 `hurt` 后可提前打断攻击。`life` 层收到 `death` 后独占展示并保持末帧。简单模型可以省去不需要的状态及相应转换。

姿态从低到高按优先级混合，只改动遮罩中实际有关键帧的通道。默认 `blend:"weighted"` 对同优先级连续加权轨道逐通道归一，总权重不足 1 时保留底层贡献。`override` 按权重向目标插值。`additive` 叠加相对绑定姿态的位移差、局部旋转差和正缩放比，旋转增量右乘当前局部旋转。随后应用手动骨骼覆盖并计算父链。最多 64 个遮罩、8 层，每层最多 64 个状态和 256 条规则。

## 事件和资源更新

`runtime_animation.markers` 按完整动作名列出事件。例如可在 `attack` 中加入一次命中通知。

```json
{
  "attack": [
    {"time": 0.40, "id": "attack_hit", "locator": "weapon_tip", "payload": {"hand": "right"}}
  ]
}
```

- `time` 是动作内秒数，包含 0 和末尾。`kind` 默认为 `marker`，也支持 `sound` 和 `particle`。可选的 `locator` 必须指向挂点。`payload` 是紧凑编码后不超过 1024 字节的 JSON 对象。
- Gecko 动作可使用 `timeline`、`sound_effects` 和 `particle_effects`。Blockbench 使用 `animators.effects.keyframes` 中的 `timeline`、`sound` 和 `particle` 通道。时间线只接受标识符。声音和粒子使用 `effect` 标识符。监听器自行决定如何呈现这些数据。文件路径、网络地址和可执行脚本不能当作效果。
- 同刻保留各条记录，源动作事件先于配置记录。不同记录即使 ID 相同也会分别通知。不要同时在源文件和配置里定义同一次命中。编译期用作混合素材的附加动作不会单独派发事件。每库最多 4096 条配置事件和 4096 条源事件，单动作合计最多 4096 条。
- 淡出的旧轨道停止投递后续事件。暂停、只读采样、观察者变化和直接跳转不会补发错过的通知。回调中的结构修改延至下一个安全边界。一次有效穿越的保证限于当前进程和播放代次。
- 编译器把局部关键帧、变量、事件和状态机写入服务端报告。每页最多 2 MiB，分页库合计最多 4 MiB。修改后重新构建并校验。只改现有动作的标记时间时，缓存会失效，报告会更新，客户端 ZIP 可保持相同。改骨架、动作选择、贴图或基准姿态时需核对新包哈希并据此更新客户端。重载前后重新确认实例和订阅是否有效。

回归入口为 `RuntimeAnimationTest` 和 `MolangRuntimeTest`。前者覆盖两种源格式、分页、错误状态图、关键帧跳变、缓存和损坏制品，后者覆盖表达式边界与只读快照。
