# Native 运行时扩展和可选家具接入

[English](../en/runtime-extensions.md) · [插件 API](plugin-api.md) · [动画同步](plugin-api.md#多模型动画同步) · [示例工程](../../examples/runtime-extension/README.md) · [验证与性能](reports/runtime-extensions-2026-12-29.md) · [功能开关](modules.md)

本文使用 API 2 修订 3。先构建 [demo_rotor 和 demo_base](../../examples/runtime-extension/pack/gallery.json)，安装同一基线的插件与资源包。普通 Java 版客户端加载资源包即可。A 到 E 可以在没有 CraftEngine 的 Paper 服使用，下面的完整演示需要可用的 packet 传输。

## 从调用插件开始

在 `plugin.yml` 声明 `depend: [ModelCore]`，按[依赖与查找](plugin-api.md#依赖与查找)使用 `compileOnly`。不要打包 API 类。若兼容早期 API 2，先用 `ModelCoreProbe.supports(api, 3, "BONE_POINTS", "CHANNEL_MASKS", "BONE_SPRINGS", "DYNAMIC_ATTACHMENTS", "VIEWER_APPEARANCE")` 再加载适配器。示例引入 `lab.modelcore.api.*`、`java.util.List` 和 Bukkit 的类型。`owner` 是已启用的调用插件，`at` 位于已加载区块，`a` 和 `b` 对应当前连接。

```java
var api = owner.getServer().getServicesManager().load(ModelCoreService.class);
if (api == null) throw new IllegalStateException("ModelCore unavailable");
var check = api.runtimeSupport("demo_rotor", ModelDisplay.Renderer.NATIVE,
    ModelCoreService.Feature.DYNAMIC_ATTACHMENTS);
if (!check.supported()) throw new IllegalStateException(check.status() + " " + check.detail());
var rotor = api.placeNative(owner, at, "demo_rotor", DisplayAnimation.looping(0), 1);
try {
    var tip = rotor.point("tip");
    var slot = rotor.attachItem("badge", "tip", stack, ModelAttachment.Placement.IDENTITY);
    var onlyB = rotor.appearance(owner, b, 10, ViewerAppearance.attachment("badge", false));
    double[] out = new double[12];
    tip.matrix(BonePoint.Space.WORLD, out, 0);
    // 保存 rotor、slot、onlyB 和 tip，在后续逻辑步中使用。
} catch (RuntimeException | Error failure) {
    rotor.close();
    throw failure;
}
```

完整的可编译生命周期见 [RuntimeExtensions.java](../../examples/integration/RuntimeExtensions.java)。`onlyB.close()` 恢复 B 的当前基础外观，`slot.close()` 解绑物品，`rotor.close()` 释放整组自有资源。旧句柄可重复关闭。外部插件只管理自己持有的覆盖句柄。实例清理保留调用方的 `onRetire` 通知。

实时句柄、服务发现、创建、可见性、物品复制和修改都在 Paper 主线程操作。工作线程可生成数据，通过 `api.submit(display, command)` 交给持有线程，并处理拒绝或已退役的结果。不要阻塞等待调度。`nativeSampler` 获取的不可变资源快照可跨线程传递，每个线程单独持有游标和输出数组。Folia 实验包沿用[区域调度边界](folia-scheduling.md)，未开放同步组、动态挂载、观察者层和家具接入。

## 可用性和资源

`features()` 表示入口存在。用 `api.runtimeSupport(id, renderer, feature)` 检查目录，再用 `display.runtimeSupport(feature, representation)` 检查实时表示。`SUPPORTED` 才使 `supported()` 为真。`APPROXIMATE` 需要调用方接受离散或逻辑近似，`REQUIRES_NATIVE` 提示显式选择实时表示。`MISSING_RESOURCE` 检查导出字段与可用资源，`NOT_READY` 等待目录校验，`RETIRED` 重新取得句柄，`UNSUPPORTED` 查看传输及平台限制。这些检查不预留配额，也不替代玩家资源包确认。

| 路径 | 挂点 | 混合、弹簧 | 动态附件与个人外观 | 同步 |
| --- | --- | --- | --- | --- |
| Native PARTS，Paper 或 CE 发包 | 已导出节点 | 需相应运行时数据 | 支持私有受众 | 精确逻辑相位 |
| Native PARTS，Bukkit 实体 | 同上 | 同上 | 缺少私有发包能力 | 精确逻辑相位 |
| Native FRAMES | 逻辑骨架，画面量化 | 需 PARTS | 动态差异需 PARTS | 合格闭环按帧号量化 |
| Native 的 Ray 视图 | 逻辑骨架，客户端插值独立 | 需 PARTS | 动态差异需 PARTS | 无法表达任意组相位 |
| 独立 Ray、Mesh、GUI 和物品 | 另查匹配的 Native 资源或 `prepareBones` | 无实时骨架 | 无 | 不可直接绑定 |

显式指定不支持的后端会失败。`representation(player, kind)` 是连接偏好。已分配的替代表示可能在控制期间暂退 PARTS，释放控制后按当前动作恢复。`preferredRepresentation` 与 `representation` 分别读偏好和实际目标。不要根据客户端光影或模组猜测可用性。

原有模型无需加字段。缺少骨架时，在已有 `native_motion` 或运动型 `native_variant` 上导出 `runtime_bones` 和 `runtime_locators`。混合另需 `runtime_animation.enabled`。重建后部署配套的服务端目录和资源包。弹簧参数进入服务端报告和缓存版本。单纯修改倍率、偏移、附件物品、外观句柄或弹簧输入不生成新纹理或动画副本。只有客户端资源或投递设置改变才需要重新投递。

## A　查询骨骼和挂点

`boneNodes()` 列出已导出的骨、祖先与 locator。使用 `point(name)` 缓存句柄，也可以传规范键、稳定 ID 或完整路径。歧义和不存在均抛出 `IllegalArgumentException`。`valid()` 区分退役和未采样。`visible()` 表示逻辑可见性，追踪范围、连接许可、客户端资源与绘制距离仍会限制显示。`geometry()` 区分 `EMPTY`、`MERGED` 和 `INDEPENDENT`。空定位骨可以作为目标，查询本身不分配展示 ID。

`bonePose("tip")` 读取逻辑姿态。`bonePose(a, "tip")` 读取 A 的视觉目标。以行为主序的 3×4 仿射矩阵保留完整线性部分，平移在偏移 3、7、11。`LOCAL` 和 `MODEL` 用作者像素，`WORLD` 用方块。旋转四元数顺序为 xyzw。世界变换依次应用实例锚点、负 yaw 绕 Y、pitch 绕 X、实例局部变换、单位与原点换算、骨链和局部挂点。非均匀根缩放下应使用矩阵保留剪切。查询结果不包含客户端插值。

```java
var cursor = api.nativeSampler("demo_rotor").orElseThrow().bones();
var tip = cursor.point("tip");
double[] root = {1,0,0,10, 0,1,0,64, 0,0,1,20};
double[] out = new double[12];
cursor.sample(0, .25, root);
tip.matrix(BonePoint.Space.WORLD, out, 0);
```

`sample` 接受当前物理页片段索引、归一化相位 0 到 1 和从展示局部方块到世界方块的根矩阵。显式传单位阵可在无世界锚点时取模型数据。游标只使用给定输入，不修改活动会话，不推断历史弹簧或触发事件。既有 `prepareBones` 和 `sampleBones` 适合批量读取来源节点。

## B　物品与子模型

`attachItem` 复制调用方的 `ItemStack`，包括第三方创建的普通物品。同名槽预检后整体替换，失败保留旧槽。`attachments()` 按槽查询。`placement(...)` 更新局部位置、四元数、统一缩放和继承开关，`visible(false)` 隐藏整条分支。位移每轴最多 64 方块，缩放为 1/64 到 16。关闭旋转继承后保留实例锚点坐标系。`status(player)` 返回 `VISIBLE`、`HIDDEN`、`MISSING_POINT` 或 `RETIRED`。换装后缺挂点只隐藏对应附件。

```java
var child = api.placeNative(owner, at, "demo_base", DisplayAnimation.looping(0), 1);
var part = rotor.attachModel("detail", "tip", child, ModelAttachment.Ownership.BORROW,
    new ModelAttachment.Placement(0, .25, 0, new BoneOverride.Rotation(0,0,0,1), .5, true, true));
part.close();
child.close();
```

子模型需要同服务、同插件、同世界、未挂载且独立的 Native 虚拟显示。子模型可独立播放或另行同步。`BORROW` 解绑后在最后的父锚点恢复原局部变换，`TRANSFER` 随槽位回收。挂载最多八层，禁止环。树部件数、替换时短暂共存的副本、物品与外观镜像都受预算限制。默认 `native-motion.max-entities-per-model` 为 64、`max-entities-total` 为 256，`api.max-displays-per-plugin` 为 256、`max-displays-total` 为 1024。以部署配置中的可用余额为准。

## C　通道混合与连续打断

```java
var mask = List.of(AnimationController.Channels.rotation("hinge", false));
var tilt = new AnimationController.Track("tilt", "lift", AnimationController.Loop.HOLD,
    AnimationController.Blend.OVERRIDE, 10, "", 1, 1, .5, false);
rotor.controller().play(tilt, AnimationController.Replay.RESTART, mask);
```

四个 tick 后用同一键播放 `lower` 可在半秒过渡的 40% 处打断。`Channels` 对节点或子树的 `POSITION`、`ROTATION`、`SCALE` 规则取并集，再与命名遮罩和实际写入通道取交集。显式零值有效。显隐独立用覆盖规则控制。同键同片段的 `CONTINUE` 和 `IGNORE` 保留原句柄与遮罩，重设参数用 `RESTART`。

覆盖层以权重从下层插值。加法层相对绑定姿态，位移加 `w × (t - tBind)`，旋转右乘 `slerp(I, inverse(qBind) × q, w)`，统一缩放乘 `(s / sBind)^w`。同优先级的连续加权轨按通道归一，余量保留下层。采用单位四元数短弧。中断捕获受影响通道的混合出口，跨优先级时在两者较高处混合中间层，避免叠加两次。每轨最多保留一份过渡状态，退出的轨道不再派发标记。`stop(key, fadeSeconds)` 淡回继续运行的下层。程序化覆盖、弹簧与父链在混合后生效。

## D　按连接覆盖

```java
var hideB = rotor.appearance(owner, b, 10, ViewerAppearance.attachment("badge", false));
var liftA = rotor.appearance(owner, a, 10, ViewerAppearance.action("lift"));
// 分别保留句柄，在之后的操作中撤销。
liftA.close();
hideB.close();
```

`ViewerAppearance` 可组合模型、动作、表示、`Visibility(node, subtree, visible)` 和附件槽开关。`handle.update(value, priority)` 原位更新。按属性取高优先级，同级后写生效。撤销后从当前基础和其他层重算。每连接每实例最多 32 层，每实例最多 32 组不同的视觉姿态。同一视觉姿态共用部件与时钟。新动作按基础相位取样，不派发额外逻辑事件。基础模型、宿主、碰撞、AI 和真实装备保持不变。

`appearance(player)` 返回有效目标。无法拆开的合并几何需要在编译时保留可分离的 `runtime_bones`。缺失或歧义会在切换前报错。切换资源代时只撤销受影响的替换层。玩家退出后旧连接的覆盖失效，同 UUID 重连需重新申请。覆盖不能扩展父模型或 CE 允许的受众。

## E　局部旋转弹簧

```json
{
  "runtime_springs": {
    "tab": {
      "frequency": 3, "damping": 0.75, "weight": 1, "threshold": 0.01,
      "influence": [1, 1, 1], "min": [-20, -20, -20], "max": [20, 20, 20],
      "drive": [0, 0, 4]
    }
  }
}
```

`rotor.springs()` 包含配置生成的句柄。`rotor.spring("tab", BoneSpring.Settings.defaults())` 安装或替换可写骨骼上的弹簧。用 `drive(new BoneSpring.Axes(0, 0, 10))` 输入局部角度，`configure`、`enabled`、`state`、`reset` 和 `close` 调参、启停、检查、复位与移除。默认每轴影响 1、限位 ±30°、频率 3 Hz、阻尼比 0.75、权重 1、静止阈值 0.01° 和 0.01°/秒。频率 0.05 到 15 Hz，阻尼比 0.05 到 4，权重 0 到 1，阈值 0.000001 到 1，逐轴限位在 ±180° 内并包含零。

在混合与程序化局部旋转后追加 Z × Y × X 偏移。每逻辑 tick 用八个 1/160 秒的后向欧拉子步，最多补五 tick。暂停冻结，变速和倒放不倒推积分。输入变化唤醒，长间隔、长时间无受众与查询、传送或同步跳转会复位。重复查询与增加观察者不推进积分。挂点和附件消费同一最终姿态。持续运动仍会产生变换包。

## 可选 CraftEngine 接入

`plugin.yml` 保留 `softdepend`。无需在依赖 ModelCore API 的插件中导入 CE 类。桥接按 Maven 的 CE 26.12 接口编译，核对过 26.12.2 源码，实服验证版本见[测试报告](reports/runtime-extensions-2026-12-29.md)。仅安装 ModelCore 时服务仍独立启动。有 CE 时，启动前在 ModelCore 的 `config.yml` 中选择组件。默认设置如下。

```yaml
display-transport: auto
craftengine:
  shader-workflow: true
  model-provider: true
  furniture-elements: true
  packets: true
  max-pending: 1024
  checks-per-tick: 32
```

`model-provider` 和 `furniture-elements` 分别控制两种接入，与着色器工作流、发包适配独立。重启后生效。`onLoad` 注册 CE 启用前任务，在家具配置解析之前安装提供方和元素工厂。名称冲突、缺少接口或版本不兼容会按组件报告，不覆盖其他提供方。CE 没有公开的对称注销接口。停用会使旧委托失效，替换插件 JAR 或更改注册选项时须完整重启服务端。

`max-pending` 取 1 到 16384，限制新目标排队数。`checks-per-tick` 取 1 到 1024，分别限制每步已挂载更新、新建处理和存活核验。相同目标合并请求，已挂载目标有独立更新槽。目录校验期间保留有界意图，注册中的宿主最多重试 40 次。资源缺失、超限或无私有传输时看日志中的路径。修正配置与资源后重载并重新激活对应变体。

### F　整件家具的 blueprint

```yaml
furniture:
  demo:rotor:
    variants:
      ground:
        blueprint: modelcore/demo_rotor
```

仅剥离一次 `modelcore/`。其他 ID 继续交给 CE 的提供方。桥接复用 CE 基础实体和 ModelCore 的宿主跟随逻辑，保留实体 ID、碰撞、交互和存储。重复绑定幂等。CE 缺少配对的解绑回调，变体退出通过宿主事件和有界轮询确认。大量家具下允许数个 tick 的核验延迟。

### G　独立的可见元素

```yaml
furniture:
  demo:assembly:
    variants:
      ground:
        elements:
          - type: modelcore:model
            id: base
            model: demo_base
            animation: pulse
          - type: modelcore:model
            id: rotor
            model: demo_rotor
            animation: spin
            position: 0,0.5,0
            yaw: 0
            pitch: 0
            rotation: 0,0,0,1
            scale: 1.0
            speed: 0.75
            backend: native
```

这两个 YAML 片段可分别使用。同一文件内合并到同一个 `furniture` 下，完整工程见[已解析的配置](../../examples/runtime-extension/craftengine/configuration/furniture.yml)。每个元素有自己的时钟。省略 `id` 时按元素在配置中的顺序分配标识，建议显式填写。`blueprint` 为保留键。`model` 使用目录 ID，`animation` 省略时选首个片段。位置为 CE 家具局部方块，逐轴 ±64。`yaw` 和 `pitch` 用度，旋转再应用归一化 xyzw 四元数。`scale` 取 0.1 到 16，速度档为 0、0.25、0.5、0.75、1、1.5、2 和 3。`backend` 支持 `auto`、`native`、`parts`，都需要能隔离观察者的 Native motion。

`gated` 示例使用 CE 原生 `conditions` 和 `modelcore.example.view` 权限。追踪回调只记录连接意图，主线程在首次生成前按 CE 条件和当前连接建立私有受众。可见范围还受世界、模型可见性和资源就绪状态限制。移除连接、`hide`、停用和切换变体都会清理旧展示。无安全发包传输时跳过该元素并报告原因。普通 Bukkit 实体无法承载此私有元素。

### 控制已挂载实例

```java
var displays = api.hostedModels(hostUuid);
var hosted = displays.get("rotor");
if (hosted != null && hosted.isAlive() && hosted.modelId().equals("demo_rotor"))
    hosted.controller().play(AnimationController.Track.loop("accent", "lift"));
```

按 CE 家具基础宿主的 UUID 查询。整件模型键为 `blueprint`，独立元素使用各自的 ID。`HOSTED_MODELS` 表示具备查询入口。没有适配器、绑定尚未完成或宿主已退出时返回空映射。切换变体、卸载区块或资源换代后重新查询。关闭显示不会删除 CE 家具。
