# 绑定生物模型并按玩家替换外观

[English](../en/entity-bindings.md) · [插件 API](plugin-api.md) · [世界展示](world-displays.md) · [调用示例](../../examples/integration/ManagedActor.java)

在 Paper 主线程调用。普通非玩家生物可使用 `bindEntity`。玩家、人形 NPC 接口、盔甲架和多部件生物会被拒绝。此功能要求已发布的 Native 动态部件，支持 packet 和 Bukkit 两种展示传输。实验性 Folia 制品不提供受管绑定。只想让物品跟随任意有效实体时，仍可用 [attach](world-displays.md)。它跨世界即结束，保留旧版资源包策略。

## 先选交互方式

| 选择 | 玩家所见 | 适用条件 |
| --- | --- | --- |
| `BindingOptions.follow("guide")` | 模型跟随生物，宿主可见性不变 | 需要普通客户端攻击或右键宿主时优先使用 |
| `Mode.REPLACE` | 确认资源、原始可见资格和展示建立后，为该玩家隐藏宿主 | 仅用于调用方能独立判断原始可见性的视觉展示 |

`REPLACE` 可能让客户端丢失攻击、右键和准星目标。当前没有实机证据证明这些交互能保留。ModelCore 不代理战斗，不更改宿主的 AI、装备、碰撞、生命、重力或全局隐身，也不会将模型设为宿主乘客。

## 接入调用插件

以 [actor 工程](../../examples/actor/pack/gallery.json) 为例。部署完整制品，确认调用插件依赖 ModelCore。将 [ModelCoreProbe](../../examples/integration/ModelCoreProbe.java) 和 [ManagedActor](../../examples/integration/ManagedActor.java) 编入调用插件。在接入类外先检查能力，再加载引用新类型的代码。

```java
var api = getServer().getServicesManager().load(lab.modelcore.api.ModelCoreService.class);
if (!example.ModelCoreProbe.supports(api, 2, "ENTITY_BINDING", "RUNTIME_ANIMATION")) return;
var binding = example.ManagedActor.follow(api, this, mob);
example.ManagedActor.animate(binding);
```

示例中的 `this` 是已启用的调用插件，`mob` 是当前有效的生物。旧运行时兼容场景应将最后两行放入独立适配器。每次攻击只从一个权威事件调用 `animate`。它设置 `offset`、`stride` 并触发 `attack`。默认不持久化，`binding.close()` 显式解绑。

使用 `ManagedActor.replace(api, this, mob, policy)` 前还要检查 `ENTITY_REPLACEMENT` 和 `PERSISTENT_BINDING`。这个示例选择 packet、跨世界迁移、保存声明以及 20 tick 的独立死亡动画。它在初次创建生物时调用。已有活跃绑定使用 `api.binding(this, mob)` 查询，重复绑定会失败。

`policy` 是 `BindingOptions.ViewerPolicy`，输入玩家与宿主，返回该玩家**原本是否有资格看到宿主**。它可能每 tick 调用多次，请使用无副作用的本地权限和隐身状态判断。首次展示还会检查服务端的跟踪关系和 `canSee`。本插件隐藏宿主后，两项检查都可能失效，此时需要调用方提供独立判断。无法确认第三方隐藏、分区、队伍或权限规则时使用 `FOLLOW`。缺少策略时拒绝替换，策略抛错时只撤回该玩家的展示。

## 参数与控制

| 参数 | 行为 |
| --- | --- |
| `key` | 调用方的绑定键，1–128 个英文字母、数字或 `_.:/-` 字符。每个实体同时最多一个绑定 |
| `mode` | `FOLLOW` 或 `REPLACE` |
| `attachment` | 沿用 `EntityAttachment` 的脚底偏移、偏航、俯仰和 0–59 tick 插值约定 |
| `scale` | 与 `placeNative` 相同，允许 0.1–16，默认 1 |
| `migrate` | 同一有效宿主跨世界时保留控制器、已播放时间和事件进度，仅 packet 支持。目标区块未加载时结束绑定 |
| `persistent` | 默认关闭。开启后把声明写到生物的 `modelcore:binding` PDC |
| `policy` | 替换时必填，跟随时可选。恢复时需重新提供原有策略 |
| `deathTicks` | 0 立即清理，1–100 为死亡视觉保留的最长 tick 数 |

- `pause()` 和 `resume()` 控制动画，位置跟随仍工作。`binding.display().controller()` 要求模型启用 `runtime_animation`。动态模型使用自己的状态机，不能再附加旧式 `Locomotion`。
- `binding.replace("another")` 会先申请新组所需的完整配额并校验模型、宿主与声明。配额不足或新模型缺失时，旧组继续工作。成功后从新模型初态开始，重新取得 `display()` 和控制器并注册订阅。旧显示句柄已失效。
- 绑定拥有展示位置，直接 `move` 会失败。表示固定为 `PARTS`，packet 仍可按玩家切换几何 LOD。Bukkit 所有玩家共享实体几何。`visible(player, false)` 可额外隐藏，传入 `true` 只解除该限制。
- 采样原始脚底位置，速度用方块/秒，角度用度。传送、跨世界或单步位移达到 4 格时归零。最大生命取有效上限。普通生物没有玩家冲刺标记，冲刺查询为 0。无生命值的旧跟随源使用 20/20。
- 有 `death` 触发器时，独立死亡视觉只保留死亡前已经看到模型的连接。旧动作、监听器和攻击回调随旧组回收。死亡视觉不再访问宿主。配额、区块或触发器不可用时立即清理。

## 从异步任务提交变更

先在 Paper 主线程取得 `var display = binding.display();`。工作线程可以把计算好的值交给 `api.submit`。下面的回调在展示所属线程运行。

```java
var result = api.submit(display, current ->
    current.controller().variables(java.util.Map.of("offset", 12d)));
result.whenComplete((ignored, error) -> {
    if (error != null) logger.warning(error.toString());
});
```

`logger` 是事先取得的日志对象。完成回调可能运行在提交线程，请勿在其中直接读写实体。任务开始前可调用 `result.toCompletableFuture().cancel(false)`，已开始的操作无法回滚。替换模型、退役、停用或调度失败会使尚未执行的任务异常完成。不要在游戏线程等待结果，也不要自动重试攻击事件。替换后重新取得当前展示再提交。

## 资源包与恢复

两种受管模式都要求当前连接在当前资源版本上达到 `LOADED`。`UNMANAGED`、等待、拒绝和失败均不能替换宿主。外部合包管理器只能在对应连接实际加载完成后调用 `api.confirmPack(player, version)`。断线重连要重新确认。packet 根据发送调用成功判断展示已建立，Bukkit 要求所有部件都可见且已跟踪。二者都无法证明屏幕已渲染出正确像素。

只恢复 ModelCore 对该连接取得的隐藏。资源失效、发送失败、超距、手动隐藏和退役都会释放记录。服务端拒绝恢复时会重试并记录警告。相同制品热重载保留控制器，骨架、轨道或资源不兼容时安全回收。可通过 `display().onRetire(...)` 区分死亡、卸载、永久移除、禁止迁移、资源变更及停用。

PDC 记录格式版本、宿主 UUID、调用插件名、绑定键、实际模型 ID、选项及声明为 `persistent` 的变量。变量每 20 tick 检查一次，正常卸载、停用或变更资源前会在宿主仍有效时补存。突然崩溃可能丢失最近的修改。卸载后运行态释放。调用插件在模型目录发布且生物已加载后，用 `ManagedActor.reclaim(api, this, mob, policy)` 重新认领并从安全初态开始。模型缺失、声明损坏或变量不再允许时会报错并保留声明。任务、事件进度、回调、连接、网络 ID 和旧攻击不会写入 PDC。显式解绑用 `binding.close()` 或 `api.clearBinding(this, mob)`，后者也能清除自己的休眠声明。`api.clear(this)` 清理当前插件的活动展示。

## 验证

在仓库根运行 `./gradlew :modelcore-api:actorProbeJar`，默认构建产出 `api/build/examples/ActorProbe.jar`。把它和同版本的 ModelCore 装进独占测试服，部署 actor 的完整制品并重启。用有 `actorprobe.use` 权限的账号执行 `/actorprobe <已加载生物的 UUID>`。这个[示例插件](../../examples/integration/ActorProbe.java)使用 `FOLLOW`，只记录事件，不结算伤害。预期日志依次出现 `ACTOR_START`、一次 `ACTOR_HIT count=1` 和 `ACTOR_PASS hits=1 faults=0 host=true`。标记设在攻击动作的 0.40 秒，日志包含挂点坐标和世界矩阵的第三列，后者可能包含缩放。16 tick 后检查并解绑，也可用 `/actorprobe stop` 提前停止。若出现 `ACTOR_FAIL`，先查看同一条日志中的模型、宿主或事件计数错误。通过该检查只证明服务端事件与清理完成。

运行 `./gradlew :modelcore-plugin:test --tests "*BoundEntitiesTest"`。测试使用真实编译器、目录校验和展示刷新逻辑，生物、跟踪关系、连接及发包由代理模拟。实服请在独占测试世界使用同版客户端，分别核对接受和拒绝资源包、原有隐身、越界、重连及卸载时的宿主与模型。另行验证攻击、右键和光影效果。
