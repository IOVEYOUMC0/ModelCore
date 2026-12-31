# 世界展示

[English](../en/world-displays.md) · [文档目录](README.md) · [插件 API](plugin-api.md) · [运行时指南](runtime.md) · [运行时扩展](runtime-extensions.md) · [功能开关](modules.md)

在测试服加载 26.3 `mixed` 资源包，用持有 `modelcore.world` 权限的玩家依次运行以下命令。第一条在面前放置潮汐秘匣，第二条让松林邮差狐跟随玩家。走动、停下，确认动作切换后再清理预览。

```text
/modelcore world place tide_coffer.native reveal 1 1
/modelcore world follow post_fox.native idle walk 1
/modelcore world clear
```

跟随时在 `idle` 和 `walk` 之间切换。只想循环一个动作时可用 `/modelcore world follow post_fox.native idle - 1`。[命令](commands.md)中的 `world clear all` 另需 `modelcore.world.clearall`，清理范围也只限命令预览。插件自行创建的展示由调用方通过句柄或 `modelcore.clear(owner)` 释放。

[固定展示](#单个展示) · [绑定实体](#绑定宠物和装扮) · [双输出](#同一逻辑模型的两种资源) · [按玩家选择](#为同一展示选择不同画面) · [采样](#纯采样接口)

## 创建和回收

按[插件 API](plugin-api.md)取得 `modelcore`。下文的 Java 片段均在 Paper 主线程的事件处理方法中运行，导入 `lab.modelcore.api.*`。`owner` 是已启用的调用插件，`host` 是有效的 Bukkit 实体，`viewer` 和 `otherViewer` 是在线玩家。`at` 和 `destination` 是同一世界已加载区块内的 `Location`。实际接入时先检查玩家权限和资源包状态。

先用 `worldModel(id, renderer)` 查物理条目。`CATALOG` 沿用目录后端，`NATIVE`、`RAY`、`MESH` 要求相应资源存在。也可用 `modelForBackend(id, "native")` 查询。手动目录缺少编译报告时，显式后端查询可能为空。光影状态未知时优先使用已生成的 Native 资源，见[兼容性](compatibility.md)。

### 单个展示

以下示例用默认的 Ray 条目检查一次创建、改动和回收。需要保留展示时，把句柄存入调用插件的实例字段，在稍后的事件中再修改和移除。

```java
if (modelcore.model("post_fox").isEmpty()) return;
WorldDisplay display = modelcore.place(owner, at, "post_fox",
    new DisplayAnimation(0, DisplayAnimation.Speed.DOUBLE,
        DisplayAnimation.Playback.LOOP, 0), 1.5f);
try {
    display.play(DisplayAnimation.holding(0));
    display.scale(2f);
    display.visible(viewer, false);
    display.visible(viewer, true);
} finally {
    display.remove();
}
```

`place` 使用 `Location` 的位置与朝向。`play` 从世界当前游戏刻重新计时。`move`、`transform`、`brightness`、`switchModel`、`pause` 和 `resume` 可更新已有展示。固定位置或外部虚拟宿主也可以用 `modelcore.display(owner, at, id, renderer, animation, scale)`，返回的 `ModelDisplay` 会按编译结果使用单个物品或一组部件。缩放范围为 0.1 到 16。

`remove()` 可重复调用，`close()` 与它等效。`clear(owner)` 返回移除的展示数。世界卸载、Bukkit 实体被外部移除、所有者清理和插件停用都可能使句柄失效。重载会按模型 ID 和唯一动作名迁移单个展示，无法映射时会记录日志并移除。操作前检查 `isAlive()`，重载后重新取得 `playback()`。只有 `NativeDisplay` 提供 `onRetire(...)`。

`api.max-displays-per-plugin` 和 `api.max-displays-total` 默认分别为 256 和 1024。实体和虚拟部件都按部件计数，观察者人数不影响基础部件配额。自管物品不计入。模型、动作或缩放无效会触发 `IllegalArgumentException`。错误线程、失效句柄或配额不足会触发 `IllegalStateException`。先解决原因，确认上次创建的展示已回收，再重试。

## 展示传输与观察者

在插件 `config.yml` 顶层设置 `display-transport`，重启服务端后生效。世界预览与两个代管入口共用一次选择。

| 值 | 运行方式 |
| --- | --- |
| `auto`（默认） | 优先通过已启用的 CraftEngine 发送原版包，再尝试 Paper 连接。两种接口都无法初始化时创建 Bukkit 实体。 |
| `packet` | 沿用上述发包顺序。两种接口都无法初始化时启动失败，禁止回退到实体。 |
| `bukkit` | 创建非持久化的 Bukkit `ItemDisplay`，由服务端追踪。 |

在服务端主线程调用 `WorldDisplay.virtual()` 或 `NativeDisplay.virtual()` 判断当前句柄是否使用虚拟展示。返回 `true` 时，
`entityId()` 和 `entityIds()` 提供的 UUID 只标识客户端展示。Bukkit 的世界实体查询无法找到它们。
请通过句柄控制移动、可见性和移除，用 `isAlive()` 判断生命周期。依赖实体事件或持久数据容器的集成请选 `bukkit`。

发包模式要求放置和移动的目标区块已加载。ModelCore 按区块查询同世界的在线玩家，确认玩家已收到区块，
并检查资源包状态和 `visible(viewer, ...)` 的设置。启用资源包管理时需要 `LOADED`，未托管时允许 `UNMANAGED`。
`visible(viewer, true)` 只解除该句柄的隐藏设置。玩家进入可见范围时收到完整状态，离开后清除展示，
再次进入时重新同步。单个观察者退出不会移除其他玩家看到的部件。

CraftEngine 的发包接口与资源包合成工作流可以独立使用。CraftEngine 停用或尚未注册该玩家时，ModelCore
通过 Paper 连接发包。插件无需 ProtocolLib 或 PacketEvents。启动日志会显示已选择的传输方式。

## 绑定宠物和装扮

`attach` 自动跟随宿主。下面用 `CATALOG` 绑定 Ray 条目 `post_fox`。将 `renderer` 改为 `NATIVE` 即可通过同一个 ID 使用[成对生成的动态变体](#同一逻辑模型的两种资源)。

```java
String id = "post_fox";
var renderer = ModelDisplay.Renderer.CATALOG;
var entry = modelcore.worldModel(id, renderer);
if (entry.isEmpty()) return;
int idle = entry.get().animationIndex("idle");
if (idle < 0) return;
ModelDisplay display = modelcore.attach(owner, host, id, renderer,
    DisplayAnimation.looping(idle), 1f, EntityAttachment.FEET);
```

绑定脚部时跟随位置和偏航。请保存返回的 `display`，不要手动调用 `move`。以下片段展示后续事件中的控制和清理。`playAnimation` 忽略大小写。分页动作库先匹配完整名称，再尝试最后一个点后的短名，可自动切换物理页。未分页条目只匹配完整名称。名称不存在或有歧义时保留原动作。`play(DisplayAnimation)` 只接受当前页的槽号。

```java
if (display.isAlive()) {
    display.playAnimation("sniff");
    display.visible(viewer, false);
}
display.close();
```

- `new EntityAttachment(side, up, forward, followPitch, interpolationTicks)` 使用方块单位。
  偏航 0° 时正侧向为 +X，前向为 +Z。偏移只随偏航旋转，俯仰可独立跟随。插值为 0 至 59 tick。
  绑定复用主线程调度器，位置和朝向都没变化时跳过移动。调用方无需另建定时器。
- 绑定不会修改、隐藏或骑乘宿主。外部插件需要同步自己的隐身策略，可调用 `display.visible(viewer, false)`。
  宿主失效、切换世界或目标区块未加载时展示结束。跨世界请重新绑定。调用方可随时 `close()`。
- 旧服缺少界面 API 时仍可使用世界展示。需要发送 Adventure 图像前检查 `ModelImage.supported()`。
  纯 Native 资源没有 Dialog 预览。CraftEngine 标签和配置的文本生成仍可单独使用。

### 随宿主移动切换待机和行走

下面单独使用 `Locomotion` 重载，请先释放上例的展示。同一物理条目内的 `idle` 和 `walk` 必须各自唯一，匹配时忽略大小写。默认蓝图还提供单次动作 `sniff`。启用了 `runtime_animation` 的 Native 模型由[运行时控制器](animation-runtime.md)管理，不可同时使用这个重载。

```java
var motion = new Locomotion("idle", "walk");
var pet = modelcore.attach(owner, host, "post_fox", ModelDisplay.Renderer.NATIVE,
    motion, 1f, EntityAttachment.FEET);

// 在交互事件中播放一次嗅闻，结束后按当前移动状态继续播放。
int sniff = modelcore.model(pet.modelId()).orElseThrow().animationIndex("sniff");
if (sniff >= 0) pet.play(DisplayAnimation.once(sniff));
```

- 默认值等同于 `new Locomotion("idle", "walk", .03, .01, 3, 4)`。起步和停止阈值以宿主每个服务端 tick
  的水平位移计，单位为格。转身、附件偏移和纯垂直位移不触发行走。初始待机，位移达到 0.03 格时行走，
  连续 3 tick 不超过 0.01 格时恢复待机，单次达到 4 格视为瞬移，立即重置为待机。两段动作均为常速循环。
- `pet.animation()` 读取当前播放选项。`pet.finished()` 在单次或保持动作结束、或暂停在相位 1 时返回真。
  暂停期间不切换。手动播放有时长的 `ONCE`（包括默认模式为 `once` 的动作）结束后恢复自动控制。
  手动 `HOLD` 和其他循环会保留，调用 `pet.playAnimation("idle")` 或 `pet.playAnimation("walk")` 可交还控制。
- 重载时按名称重新查找两个动作。物理 ID 改变（包括跨页播放），或重载后任一动作缺失或重名时，自动切换停止。
  存活的绑定继续跟随宿主。需要重新开启时移除旧展示并重新绑定。

## 动态 Native

`modelsWith("vanilla_world")` 列出 Java 编译目录中可走原版物品管线的模型。
`modelsWith("translucent_texture")` 标记 Native 贴图裁剪区域内含半透明像素的模型。
这两项描述资源特征，服务端无法据此判断玩家当前使用的光影包或开关。
`/modelcore catalog info <id>` 展示动作时长、管线要求、更新预算和相关设置提示。
带报告的目录按 `gui` 能力筛选界面预览及补全，世界专用模型的 `openPreview` 返回 false。
旧手动目录没有能力表，保留原来的预览行为。

编译目录中带有 `native_motion` 能力的模型可以通过 `modelcore.nativeMotion(id)` 查询
分组数和距离更新预算，再用 `placeNative(owner, location, id, animation, scale)` 创建一个
由一个或多个 ItemDisplay 部件组成的 `NativeDisplay`。同一刚体组共享一个部件。实时骨骼覆盖也会
更新原本静止的相关部件。没有合格观察者或超出更新距离时会暂停姿态更新。`NativeDisplay` 支持
动作切换、暂停、恢复、缩放、单玩家可见性和整体移除。`NativeMotionInfo.updatesPerSecond(blocks)`
按原始动作估算活动部件的更新次数，实际流量还取决于骨骼覆盖、可见玩家、移动和协议封装。

Native 部件还受 `native-motion.max-entities-per-model`（默认 64）和 `native-motion.max-entities-total`（默认 256）限制。`interval(blocks)` 返回 0 时表示暂停更新。

配置 `geometry_lod` 后，发包模式可为每个连接选择不同的几何资源。`display.geometry(viewer)` 返回实际档位、面数和选择原因。发包模式下，未追踪或使用其他表示时档位为 −1。Bukkit 实体共享第 0 档。这里的几何档位与姿态更新频率分开计算。

### 同一逻辑模型的两种资源

默认 26.3 `mixed` 工程从 [blueprints/wayfarers/](../../blueprints/wayfarers/) 读取四对 `.bbmodel` 和同名 `.ui.json`。[pack/gallery.json](../../pack/gallery.json) 保持 `[]`。每份配置都用 `"native_variant": "motion"` 同时生成 Ray 主条目和分组 Native 变体。主条目支持图标、GUI 和世界载体。`.native` 变体用于世界展示，不支持 GUI、模板提示卡或单物品播放。

| 蓝图配置 | 动作，按导出顺序 | 可写骨骼 | 只读挂点 |
| --- | --- | --- | --- |
| [post_fox](../../blueprints/wayfarers/post_fox.ui.json) | `idle`、`walk`、`sniff` | `head`、`tail` | `muzzle_tip`、`mail_hook` |
| [brass_skiff](../../blueprints/wayfarers/brass_skiff.ui.json) | `idle`、`cruise`、`bank` | `rudder`、`prop_l`、`prop_r` | `cargo_hook`、`bow_light`、`mast_tip` |
| [tide_coffer](../../blueprints/wayfarers/tide_coffer.ui.json) | `idle`、`open`、`close`、`reveal` | `lid`、`relic` | `loot_anchor`、`lid_handle` |
| [trail_rover](../../blueprints/wayfarers/trail_rover.ui.json) | `idle`、`drive`、`wheel_left`、`wheel_right`、`door_left`、`door_right` | `door_l`、`door_r`、`steering_wheel`、四个车轮等 | `seat_driver`、`seat_passenger`、`seat_rear_left`、`seat_rear_right` |

修改蓝图后，按 `mixed` 和 `26.3` [构建](building.md)，再[发布完整目录并让玩家加载资源包](configuration.md)。只复制 `models.tsv` 无法加载分组轨迹。用 `/modelcore catalog info post_fox.native` 核对 `native_motion`，再运行 `/modelcore world place post_fox.native idle`。另做静态模型时，可将 `"animation":"static"` 与 `"native_variant":"static"` 配套使用。

```java
if (modelcore.nativeMotion("post_fox").isEmpty()) return;
NativeDisplay display = modelcore.placeNative(owner, at, "post_fox",
    DisplayAnimation.looping(0), 1f);
display.onRetire(reason -> owner.getLogger().info("post_fox " + reason));
display.interpolate(true);
if (!display.move(destination, 3)) {
    display.remove();
    return;
}
display.transform(new org.joml.Vector3f(0, .25f, 0),
    new org.joml.Quaternionf().rotateY(.5f), 1.2f, 3);
display.visible(viewer, true);
```

`placeNative`、`nativeMotion` 和 `nativeSampler` 可以接收逻辑 ID 或分组资源 ID。静态 Native 使用 `place` 加物理 ID。双输出的 `place` 和 `playback` 默认使用主 ID 对应的 Ray。组内全部实体必须一起移动，仅支持同一世界已加载区块，移动和整体变换的插值为 0 到 59 tick。部分传送失败会回收整组，避免遗留分散的部件。整体变换按模型局部空间应用统一缩放、四元数旋转和平移。插值期间客户端混合各部件目标，逻辑时钟继续走。

相同资源重载保留外部句柄、部件 UUID、暂停状态、观察者设置和播放时钟。目录元数据、轨迹、动作、绑定部件或贴图不匹配时触发 `RESOURCE_CHANGED`。世界或所在区块卸载、Bukkit 模式下部件被外部移除会触发 `PART_LOST`。另外还有 `REMOVED`、`OWNER_DISABLED`、`SHUTDOWN` 和 `FAILURE`。`onRetire` 在主线程清理后回调一次，重复注册会替换监听器。命令预览仍按预览会话清理。

### 为同一展示选择不同画面

使用发包模式时，在 [post_fox.ui.json](../../blueprints/wayfarers/post_fox.ui.json) 顶层添加 `"native_frames": 10` 或 `20`，重新编译并发布，便可为适用动作选择单实体帧。默认 `PARTS` 使用多部件插值。以下片段沿用上例的 `NativeDisplay display`，另需导入 `lab.modelcore.api.NativeDisplay.Representation`。

```java
if (display.supports(Representation.FRAMES))
    display.representation(viewer, Representation.FRAMES);
if (display.supports(Representation.RAY))
    display.representation(otherViewer, Representation.RAY);
var effective = display.representation(viewer);
var ids = display.entityIds(viewer);
display.representation(viewer, Representation.PARTS);
```

同一表示的玩家共享一套虚拟实体、父变换和动作时钟。基础分组保留原 UUID 和配额。每种额外表示首次使用时占一个额外配额，最后一个选择者断开或改选时释放。配额不足会抛异常并保留原选择。`visible` 独立控制显隐，包确认和区块跟踪仍然生效。选择只对该次连接生效。

`FRAMES` 在每个时间段的中点预烘焙单实体帧，只适用于常速、闭合且帧数为整数的循环。它减少移动和姿态同步的子包，客户端仍需绘制全部几何层，姿态之间没有骨骼插值。暂停、变速和不支持的动作自动回到原分组，兼容动作恢复后再切回。近景优先选用 `PARTS`。`RAY` 需要 26.3 的核心着色器和双输出资源，原版发光描边不能接收它的自定义动作时钟。

有骨骼覆盖时，全部观察者暂用 `PARTS`。`preferredRepresentation(viewer)` 保留个人偏好，`representation(viewer)` 返回实际表示。清除最后一个覆盖后，满足播放条件的表示按当前时钟恢复。

`entityIds()` 始终返回基础部件列表。`entityIds(viewer)` 按当前有效表示返回 UUID，无法据此判断玩家是否正在看见展示。最后一行清除该连接的特别选择。

### 纯采样接口

```java
var snapshot = modelcore.nativeSampler("post_fox");
if (snapshot.isEmpty()) return;
var sampler = snapshot.get();
String context = sampler.itemDisplayContext();
var pose = new float[10];
for (int i = 0; i < sampler.parts().size(); ++i) {
    var part = sampler.parts().get(i);
    sampler.sample(0, i, .25, pose);
    // 使用 part.itemModel() 和 pose。保存此姿态时复制数组。
}
```

`sample(clip, part, phase, destination)` 的动作和部件从 0 开始，`changes(clip, part)` 表示该部件是否随动作变化。`itemDisplayContext()` 给出原版 `item_display` 需要的小写上下文。快照可离线采样，无需创建实体或安装发包库。每个线程使用独立的结果数组，前三项是局部位移（格），接着四项为 xyzw 四元数，最后三项为 xyz 正缩放。相位范围为 0 到 1。重载后重新查询，按 `sampler.version()` 检查轨迹与部件，按 `resourceVersion()` 和 `packState` 检查玩家是否就绪。自行发包时调用方负责跟踪、权限和回收。

### 预算与边界

同版 26.3 客户端与服务端使用 Paper 发包时，可在插件配置中开启 `native-motion.shared-movement`，重启生效。默认关闭。多部件 Native 模型复用首件 ItemDisplay 挂载其余部件。启用位置插值的直线平移只需同步首件，部件数量、姿态插值和观察者分档保持不变。每次开始追踪会多发一个挂载包。

转向、长距离跳跃和无插值移动仍会同步全部部件。位置和角度共用客户端插值时钟，使用两刻或更长的插值转向后，会持续逐件同步，直到一次 0 或 1 tick 的移动，或所有观察者退出再开始追踪。CraftEngine 发包、Bukkit 实体、单部件和其他服务端版本走原路径。服务端只检查自身版本，使用跨版本代理时请保持关闭。

`native-motion.hysteresis` 默认 2 格，近远档按 26/22 格切换，外档在超过 50 格休眠、回到 48 格内唤醒。发包模式按连接分档，休眠时仍同步移动，进入或重新接近时唤醒。Bukkit 模式按最近观察者分档，休眠后每 10 tick 复查。短动作与密集转折可以提前更新，周期短于两刻时服务端无法完整采样。默认额外限频关闭。将 `adaptive-error-mrad` 设为大于 0 且不超过 50 的值后，允许按整段动作的速度上界、缩放、几何半径和距离增大间隔，受 `max-interval` 限制。该参数控制额外限频的估算视角误差，无法保证网络延迟或低 TPS 下的最终像素误差。

模型选项 `native_group_error` 默认为 0，即严格矩阵比较。显式设为正数时以作者像素为单位，最高 0.05，按绑定包围盒八角的最大欧氏位移核验每个探针。普通轨迹允许正交且绑定时为单位缩放的骨骼使用正等比或非等比缩放。导出的运行时骨骼和挂点所需的骨骼链只接受正等比缩放。保留外部 PNG 翻页动画的 Native 模型会报告 `animated_textures`，其原版材质时钟不受 `pause()` 控制。骨骼动作侧车本身不会启用该能力。[发光纹理](models.md#native-light)保留原版亮度下限。仍拒绝三角网格、独立隐藏、突变、镜像、奇异矩阵和剪切。Mesh 仍为实验后端。

## 验证范围

[客户端试验](reports/compiler-rev-07.md)和[网络与插值测量](reports/compiler-rev-08.md)分别记录了当时的 Purpur 26.3 构建。部署前请按实际版本、传输方式和 CraftEngine 配置复测。[Folia 测试包](folia-scheduling.md)已在 26.3-31 验证两条区域线程和重连。正式插件仍不支持 Folia。
