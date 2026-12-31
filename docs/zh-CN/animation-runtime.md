# 运行时动画与插件接入

[English](../en/animation-runtime.md) · [模型配置](animation-config.md) · [绑定与可见性](entity-bindings.md) · [区域调度](folia-scheduling.md) · [验证记录](reports/actor-2026-12-29.md) · [运行时扩展](runtime-extensions.md)

## 用现成示例跑一次攻击

在仓库根使用 JDK 25。示例只读取 [Signal 的公开素材](../../examples/actor/pack/gallery.json)。试验使用独立测试服和新的输出目录。先检查服务端版本，再选择一套产物。

```powershell
.\gradlew.bat --no-daemon check :modelcore-api:actorProbeJar :modelcore-plugin:foliaTestJar
.\gradlew.bat --no-daemon '-PpaperBaseline=1.21.11' :modelcore-plugin:check :modelcore-api:check :modelcore-api:actorProbeJar :modelcore-plugin:foliaTestJar --rerun-tasks
python -B tools/check_runtime_jars.py
python -B -X utf8 tools/verify_runtime_packs.py --output build/actor-demo
```

最后一项使用[开发环境的 Python 依赖](building.md)，临时复制公开画廊，分别冷建、热建、复核摘要，运行 Composer 和 Java/Python 对照。只需 26.3 模型时可直接使用[简短 CLI 流程](animation-config.md)。

| 服务端 | 插件与示例 JAR 相对目录 | 完整部署目录 | 转换器配置 |
| --- | --- | --- | --- |
| 26.3，Java 25 | `plugin/build/libs` 与 `api/build/examples` | `build/actor-demo/actor` | `target: '26.3'`，`profile: mixed` |
| 1.21.11，Java 21 | `plugin/build/paper-1.21.11/libs` 与 `api/build/paper-1.21.11/examples` | `build/actor-demo/legacy` | `target: '1.21.11'`，`profile: native-only` |

1. 停止隔离服务器，把对应的 `ModelCore.jar` 和 `ActorProbe.jar` 放入 `plugins/`。API JAR 只作编译依赖。复制部署目录内五个文件到 `plugins/ModelCore/generated/`。示例使用 `converter.enabled: true`、`converter.output-directory: generated` 和表中的目标及配置，`display-transport` 取 `packet` 或 `bukkit`。客户端发包另见[配置说明](configuration.md)。
2. 完整重启。在已加载区块中找一只普通生物，用实体 UUID 执行 `/actorprobe <UUID>`，需要 `actorprobe.use`。该测试插件只支持 Paper 主线程。若使用 [自动化探针](../../tools/runtime_probe.py)，脚本会独占[共享测试服](qa.md)，只重置测试存档，召唤牛并读取 UUID。停服后恢复原插件与部署文件。
3. 日志应按顺序出现 `ACTOR_START`、一次 `ACTOR_HIT count=1 seconds=0.4` 和 `ACTOR_PASS hits=1 faults=0 host=true`。示例跟随宿主，记录挂点，不造成伤害。16 个游戏刻后自动解绑，`/actorprobe stop` 可提前取消。缺少模型时检查是否部署了完整目录，缺少服务时检查版本线和插件加载顺序。出现 `ACTOR_FAIL` 时保留首个异常。

## 从公开服务接入

[ActorProbe.java](../../examples/integration/ActorProbe.java) 是可直接构建的调用方。将对应的 `ModelCore-API.jar` 设为 `compileOnly`，声明 `depend: [ModelCore]`。对旧运行时先用 [ModelCoreProbe](../../examples/integration/ModelCoreProbe.java) 协商 API 2 revision 2 和功能名，再加载引用新类型的适配类。在旧服务上保持原有调用路径。模型还需要实际编译的 `runtime_animation` 能力。混合包中可通过 `Renderer.NATIVE` 选择 Native 变体。

```java
var api = getServer().getServicesManager().load(ModelCoreService.class);
if (!example.ModelCoreProbe.supports(api, 2, "RUNTIME_ANIMATION", "ENTITY_BINDING")) return;
var binding = api.bindEntity(this, mob, "actor", BindingOptions.follow("guide"));
var c = binding.display().controller();
c.variables(Map.of("offset", 5d, "stride", 1d));
var subscription = c.marker("attack_hit", e -> {
    var tip = e.locator();
    if (tip != null) getLogger().info(e.world() + " " + tip.x() + " " + tip.y() + " " + tip.z());
});
c.trigger("attack");
```

保存绑定和订阅句柄。退出时依次调用 `subscription.close()` 和 `binding.close()`。每次攻击从一个权威输入触发，受伤可由调用方向已声明的 `hurt` 触发器传入。声音和粒子通过 `subscribe("sound", "", ...)`、`subscribe("particle", "", ...)` 订阅。调用方决定哪些已就绪且有权限的观察者接收效果。资源事件不能执行命令。

### 不配置状态机

保留 Signal 的变量、遮罩、marker 和动作选择，只删除 `runtime_animation.layers` 后重建。默认 `base` 轨道使用创建展示时的动作。以下代码在同一 `NativeDisplay d` 上叠加攻击，使用完毕后调用 `hit.stop(.1)`。完整写法见 `ActorProbe.manualTrack`。

```java
var c = d.controller();
var hit = c.play(new AnimationController.Track("upper_action", "attack",
    AnimationController.Loop.ONCE, AnimationController.Blend.OVERRIDE,
    40, "arms", 1, 1, .05, true), AnimationController.Replay.RESTART);
```

轨道键区分并行播放，动作名从整个分页库解析。物理页的每个槽位仍是 4 位。多页动作在同一局部骨架上混合。状态机层名保留给配置。相同键和动作可选 `RESTART`、`CONTINUE` 或 `IGNORE`，后两者复用原句柄，续播还会解除该轨道的暂停。被替换的句柄不能停止新代次。手动骨骼覆盖在混合之后应用。清除覆盖会恢复当前时刻的局部姿态。

## 运行契约

- 每个有效游戏刻推进一次，按 20 刻一秒计。卡顿不按墙钟追发。控制器变速影响动作时钟，存活时间仍按游戏刻走。暂停保留资源管理和宿主跟随，可改变量。`snapshot()` 提供时间、状态、权重、代次、累计计数和最近诊断。控制器 `reset()` 重启状态和轨道并保留变量，恢复声明默认值另用 `resetVariables()`。
- `pause`、`resume`、`progress` 和 `finished` 接入同一控制器，后两者看优先级最低的首条非淡出轨道。原 `animation()` 仍描述创建时的载体选项。启用控制器后，旧 `play`、`playAnimation` 和旧 `Locomotion` 入口拒绝抢占时钟。未启用的模型保留单轨路径。纯 Ray、Mesh 和旧模型的 `controller()` 会明确拒绝。
- 按 `(上一时刻, 当前时刻]` 扫描。初播包含零点，跨圈先结算旧圈终点。直接跳转不补发，普通轨道速度为正数。[同步基础轨](plugin-api.md#多模型动画同步)支持反向采样和按方向派发标记。`ONCE` 结算末尾后移除，完成条件可等待最短保持时间或变量变化。`HOLD` 保持末帧。淡出、打断或零轨道权重、零状态权重、零源权重都会取消该次未来投递。遮罩仅限制视觉通道，全遮蔽时仍按轨道的 `events` 选项投递。
- 挂点按事件子步混合，再应用手动覆盖和父链。在相邻宿主快照间线性插值位置、按短弧插值朝向。传送使用目标快照。世界坐标属于服务端逻辑姿态，误差来源包括宿主两次采样之间的运动和客户端插值。`world()` 矩阵的第三列包含缩放，取单位方向时需归一化。
- 回调与实例同一所有者。回调内的结构修改在下一步处理，取消订阅和销毁立即生效。Paper 用主线程，其他线程通过 `api.submit(display, task)` 提交，不要等待区域线程。Folia 仅限[实验路径](folia-scheduling.md)。同一控制器的订阅随展示退役，跨插件消费者应在自己停用前主动取消。
- 每实例至多 16 条轨道（含淡出）、64 个订阅、64 个延后操作、32 个未消费触发器。每步至多 32 个时间段、128 次事件穿越，表达式估算预算 131072。单次扫描限制跨圈数 256。每段先准备所有事件，再逐个通知。超预算或事件采样失败会暂停并记录原因，已结算段不会重放。普通姿态求值失败保留上次有效姿态。回调异常记入故障计数。一次性保证仅覆盖当前进程内的有效播放代次。
- 纯数值、无屏蔽的普通单轨在无人观察时可延迟骨骼采样。动态表达式仍按输入依赖更新，每实例最多缓存 512 个独立、无时间依赖的程序结果。逻辑时钟和事件始终独立于观察者人数、距离和重发。
- 需要混合、动态通道或手动覆盖时使用 PARTS。可用的 RAY 或 FRAMES 偏好保留，重新兼容后按当时相位恢复。几何 LOD 与发送频率分别决定。Bukkit 展示共享实体和几何。菜单和物品使用可烘焙的预览默认值。原生客户端没有通用的光影检测或渲染成功回执。
- `/modelcore admin status animation` 在 Paper 按需显示前八个控制器的状态、权重、覆盖数、事件、表示、回退依据和异常。玩家看到自己连接的有效表示，控制台显示基础 PARTS。重载相同制品保留实例。修改动作、骨架或服务端定义会使受影响实例安全退役，调用方需重新绑定和订阅。客户端 ZIP 哈希和投递设置均不变时无需重新下载。
