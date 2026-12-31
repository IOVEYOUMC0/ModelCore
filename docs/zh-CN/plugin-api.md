# 插件 API

[English](../en/plugin-api.md) · [文档目录](README.md) · [世界展示](world-displays.md) · [运行时指南](runtime.md) · [多轨控制器](animation-runtime.md) · [功能开关](modules.md)

从 Bukkit 的 [ModelCoreService](../../plugin/src/lab/modelcore/api/ModelCoreService.java) 读取已发布的模型目录。下面用 26.3 `mixed` 包中 Ray 主条目 `post_fox` 的 `idle` 打开预览。动态 GUI 预览和模型提示卡需要 Ray。Native 变体 `post_fox.native` 可用于世界展示，启用 `menu_thumbnail` 后也可在箱子菜单中显示静态缩略图。要给实体绑定模型，可直接看[绑定和移除示例](world-displays.md#绑定宠物和装扮)。

API 2 修订 6 新增[第三方资源与只读菜单](plugin-resources.md)，可用独立的 Workshop 工程快速接入。

同一修订还提供 [MenuClock、分屏和 ParameterBindings](preview-controls.md)、[SceneProgram](scene-editor.md) 和 [BlockStructure.nativeGeometry](block-structures.md)。本机 Maven 仓库中的 API 版本为 `2.6.0`，Java 21 版为 `2.6.0-java21`。直接引用 JAR 并读取场景文档时请一并加入同一版本的 Composer。

在玩家所属线程用 `renderPlan(viewer, id, SceneCapabilities.Target.WORLD, Components.Style.NONE)` 读取当前选择。检查 `actual()`、`reasons()` 和 `recovery()`。`previewPrivately(owner, viewer, id, action)` 创建连接私有的世界预览，调用方持有句柄并在结束时关闭。资源包更新后重新查询。发包展示可用 `display.renderProfile("vehicle")` 指定[距离策略](configuration.md)，`display.delivery()` 返回来源和实际值，空字符串恢复继承。

API 2 修订 5 新增[组件选择与按人预算](scene-components.md)、[结构和时间轴](scene-tutorial.md)、[重定向与约束](scene-motion.md)。先检查修订号和所需模块，再对当前物理资源查询有效能力。

API 2 修订 4 新增[角色映射与具名参数](model-roles.md)（`MODEL_ROLES`）、[部位交互](part-interaction.md)（`PART_INTERACTIONS`）和[箱子菜单预览](menu-preview.md)（`MENU_PREVIEW`）。调用前用 `features()` 检查所需能力，再检查目标模型的支持情况。

[资源包确认](#确认资源包) · [受控预览](#受控单模型预览和箱子槽位) · [物品](#带动作的物品) · [悬停提示](#物品聊天与按钮的三维悬停预览) · [模板](#声明式模板) · [骨骼采样](#骨骼挂点与局部命中盒)

## 依赖与查找

将下列片段加到调用插件的 `plugin.yml`。

```yaml
depend: [ModelCore]
```

1. 用 `compileOnly` 引入 `api/build/libs/ModelCore-API.jar` 或 `plugin/build/libs/ModelCore.jar`。单独引用 API 并使用 `shaderModule()` 的模块类型时，另加 `composer/build/libs/ModelCore-Composer.jar`。运行时由服务端的 `ModelCore.jar` 提供这些类，避免把它们打进调用插件。
2. [默认构建](building.md)使用 Java 25 和 Paper 26.3。1.21.5 至 1.21.11 的 Java 21 制品用 `-PpaperBaseline=1.21.11` 生成，API 与插件分别在各模块的 `build/paper-1.21.11/libs/` 下。按[版本说明](compatibility.md)选同一次构建的制品。旧 API 2 可能缺少 `ModelDisplay`、`inspect`、`Locomotion` 或 `prepareBones`。
3. 可选依赖改用 `softdepend: [ModelCore]`。把引用 API 的代码单独放在接入类，先检查 `Bukkit.getPluginManager().isPluginEnabled("ModelCore")` 再加载该类。

**接入早期 API 2**。将 [ModelCoreProbe.java](../../examples/integration/ModelCoreProbe.java) 编入调用插件。主版本仍是 2，当前修订号为 6。[受管绑定和运行时控制器](entity-bindings.md)需要修订 2，下面的轻量跟随示例只需要修订 1。早期运行时可能没有 `apiRevision()` 和 `features()`，探针通过旧接口和按名查找读取这两项。新接口上的旧服务实现默认返回修订号 0。把所有引用新版类的字段和方法放在单独的适配器中，仅在下列检查通过后加载它。

```java
var service = org.bukkit.Bukkit.getServicesManager().load(lab.modelcore.api.ModelCoreService.class);
if (!example.ModelCoreProbe.supports(service, 1, "MODEL_DISPLAY", "ENTITY_ATTACHMENT"))
    throw new IllegalStateException("Requires ModelCore API 2 revision 1 with entity attachments");
```

`NATIVE_BONE_CONTROL` 和 `GEOMETRY_LOD` 表示服务具备对应功能。先解析 Native 物理 ID，再查 `details(id)` 的 `supportsBoneControl()` 和 `capabilities().contains("geometry_lod")`。`nativeSampler(id)` 的 `boneNodes()` 列出导出的节点和写入权限。主线程调用示例见 [RuntimePilot.java](../../examples/integration/RuntimePilot.java)。

在已启用的调用插件中加入以下方法。玩家加载资源包后，在 Paper 主线程从自己的命令或事件调用 `preview(viewer)`。

```java
private boolean preview(org.bukkit.entity.Player viewer) {
    var modelcore = org.bukkit.Bukkit.getServicesManager()
        .load(lab.modelcore.api.ModelCoreService.class);
    if (modelcore == null ||
            modelcore.apiVersion() != lab.modelcore.api.ModelCoreService.API_VERSION)
        return false;
    var entry = modelcore.model("post_fox");
    if (entry.isEmpty()) return false;
    int idle = entry.get().animationIndex("idle");
    return idle >= 0 && modelcore.openPreview(viewer, entry.get().id(), idle);
}
```

这会打开与 `/modelcore preview dialog post_fox idle` 相同的对话框。玩家离线、缺少 `modelcore.preview`、托管包未就绪、服务端缺少 Dialog 或该模型仅支持世界展示时，`openPreview` 返回 `false`。未知 ID 或越界动作可能直接抛出 `IllegalArgumentException`，所以示例先查模型和动作。服务注册后，启动校验可能仍在进行。等目录发布后再查，插件停用时释放旧服务引用。

下文的 Java 片段分别放在调用方的方法中。`modelcore` 是上述服务，`owner` 是已启用的调用插件，`viewer` 是在线玩家，`world` 是所在世界，`item` 为调用方持有的物品。示例省略 `lab.modelcore.api.*`、`java.util.*`、`net.kyori.adventure.text.Component`、`org.bukkit.Material` 和 `org.bukkit.inventory.ItemStack` 的导入。

## 服务操作

| 调用时机 | 接口 |
| --- | --- |
| 任意线程查目录快照 | `models()`、`model(id)`、`modelsWith(capability)`、`details(id)`、`inspect(id)`、`actions(id)`、`image(id)` |
| 任意线程查后端和资源 | `worldModel`、`modelForBackend`、`nativeMotion`、`nativeSampler`、`resourceVersion`、`shaderModule` |
| 任意线程生成纯组件 | `templateIds`、`template`、不传玩家的 `tooltip` 和 `renderTemplate` |
| 主线程提交，后台准备 | `prepareBones(id, nodes)` |
| Paper 主线程检查玩家、操作界面 | `packState`、`confirmPack`、`openPreview`、`supportsStandalonePreview`、`guiComponent`、`setGuiSlot`、传入玩家的重载 |
| Paper 主线程操作物品与展示 | `createItem`、`renderItem`、`playback`、`display`、`attach`、`place`、`placeNative`、`clear`、操作已有句柄 |

错误线程调用受限方法会抛出 `IllegalStateException`。`apiVersion()` 只标识大版本 2。兼容早期版本时先用上面的探针，确认支持修订号 1 后再直接调用 `features()`。当前 `supportsFolia()` 返回 `false`。

`ModelInfo` 提供目录 ID、展示名、带命名空间的物品模型 ID、按编码序号排列的动作名称、编译得到的模型
高度，以及逐动作的编译时长。`animationInfo(index)` 返回时长秒数和默认播放方式。API 2 之前生成的目录在
重新构建前会返回零秒和 `DEFAULT`。

## 多模型动画同步

接口位于 [AnimationSync](../../plugin/src/lab/modelcore/api/AnimationSync.java)。接入时检查 API 2 修订 3、`ANIMATION_SYNC` 和 `animationSync()`。所有组操作和实时显示操作都在 Paper 主线程执行。示例工程 [三个转盘](../../examples/sync/README.md) 由 [AnimationSyncExamples.java](../../examples/integration/AnimationSyncExamples.java) 直接驱动。更多控制见[运行时扩展](runtime-extensions.md)。

### 绑定和释放

为每个所有者和场景分配一个组 ID，同名的不同插件互不影响。一个有状态驱动器只归一个组所有。下例假设 `first`、`second` 是本插件在同一世界用 `placeNative` 创建的两个 `dial` 实例。

```java
var sync = modelcore.animationSync().orElseThrow();
var mapping = Binding.loop("spin3").ratio(-.5);
var plan = sync.inspect(second, mapping, NativeDisplay.Representation.PARTS);
if (!plan.supported()) throw new IllegalArgumentException(plan.reason());
var group = sync.create(owner, "demo", Drivers.timeCyclesPerSecond(1));
try {
    var members = group.bindAll(List.of(
        new BindingRequest(first, Binding.loop("spin2")),
        new BindingRequest(second, mapping)));
    var b = members.get(1);
    // 保存 group 和 b。后续 tick 的命令可分别调用下列方法。
    group.setRate(.5);
    b.setRatio(-.25, Rebind.KEEP_POSE);
    group.pause();
    group.seekCycles(2.375);
    group.setRate(-1);
    group.resume();
    var frame = group.snapshot();
} catch (RuntimeException | Error failure) {
    group.close();
    throw failure;
}
```

`bindAll` 先验证服务、所有者、世界、冲突、当前物理页、片段和正时长，再原子安装。失败时回滚本批。一个显示只有一个同步写入方。先切到目标页，再绑定。可用 `binding.moveTo(otherGroup, mapping)` 原子迁移到同一服务、同一所有者的组，成功才使原句柄和订阅失效。解绑用 `binding.close()`，整组结束用 `group.close()`。显示停在精确相位，可用 `display.play(...)` 开始独立动作。普通时钟的 `resume()` 受整数 tick 分辨率约束。最后由调用方关闭自己创建的显示。空组保留时钟，直到关闭、所有者停用或服务停止。

### 来源与时钟

20 个逻辑 tick 为 1 动画秒，低 TPS 会延长墙上时间。用世界游戏时间相对初次接入的时刻推进，跨过 24000 tick 保持连续。每组每步发布一份不可变快照。宿主先更新位置，组随后求值，再处理控制器、弹簧、挂点和发包。命令作用于最新已发布位置。`snapshot()` 不推进时钟。直接修改 `group.driver()` 时，下一次快照或逻辑步才把修改同步给成员，多次写入可合并。需要逐段派发事件时使用组方法。回调内提交的组控制按提交顺序延至下一逻辑步，最多排队 256 条。

| 构造与输入 | 行为 |
| --- | --- |
| `Drivers.timeCyclesPerSecond(initial, rate)` | 单位为圈和圈/秒。可用 `setRate` 连续变速、停在零速、反转。`predict(tick)` 仅在控制不变且恒速时可外推 |
| `Drivers.manual()` | `setPosition` 为有符号绝对连续输入，`advanceBy` 为连续增量。`seekCycles` 静默定位 |
| `Drivers.progress()` | `setProgress` 输入 0 到 1，静默拖动，越界或非有限值被拒绝。搭配 `Binding.progress` 保留末帧 |
| `Drivers.distance(4)` | `setDistance(-1)` 表示 -0.25 圈。由调用方提供累计有符号位移。传送后用 `seekCycles` 重设基准 |
| `Drivers.custom(in -> in.data().getOrDefault("angle", 0d) / 360)` | 调用 `group.setData(Map.of("angle", 90d))`。只读输入包含逻辑 tick、增量秒数和上一快照。每步最多执行一次，禁止阻塞、I/O 和递归推进 |

`driver.supports(AnimationDriver.Control.RATE)` 等可检查专用控制。内置来源中只有自定义来源支持 `setData` 和 `replace`，其他来源收到这些调用会抛出 `UnsupportedOperationException`。暂停时连续增量被忽略，绝对输入更新基准，自定义来源恢复后用首个输入重新锚定。暂停中仍可显式定位。异常和非有限输出会冻结最后有效位置，检查 `snapshot().driver().failure()`、`faults()` 与 `diagnostic()`。`recover()` 恢复求值，`replace(source, Rebind.ALIGN)` 采纳新值，`KEEP_POSE` 保留当前位置。恢复和替换后的首个自定义样本静默对齐，预测不会再次调用来源。

### 映射、事件与后端

周期映射为 `x = u × ratio + offsetCycles`，时间映射为 `x = u × ratio × secondsPerCycle / clipSeconds + offsetCycles`。`u` 始终保留未折叠的有符号圈数。`Binding.time("spin3", 2)` 在 `u=0.5` 时取 3 秒片段的 1/3。边界最后处理，`LOOP` 取 `x - floor(x)`，`CLAMP` 保持端点，`PING_PONG` 每两圈往返一次。`finished()` 在钳制末端为真，向回拖动后恢复，整组继续运行。

默认加入立即对齐，`keepPose()` 或 `setRatio(r)` 保留当前局部位置，用 `x0 + (u - u0) × slope` 继续。后续定位仍沿用此锚点。`setOffsetCycles(b, Rebind.ALIGN)` 回到绝对映射，偏移单位为目标片段的圈数。`Binding.phaseAt` 可离线计算绝对相位，已锚定的成员直接读 `phase()`。`checkpoint()` 返回含有效偏移的脱离实例记录。调用方自行保存，用相同资源重建显示、来源、暂停状态和绑定。自定义函数、输入数据、监听器和世界引用需自行重新提供。

- `onMarkers(markers, callback)` 使用片段内秒数。连续运动正向取 `(a,b]`，反向取 `[b,a)`，按经过顺序派发，往返端点去重。加入、定位、补帧和观察者切换不重放。每成员最多 16 个订阅，每订阅每区间最多 256 次，每组队列最多 4096 次。用 `truncated()` 查询截断区间。控制器还受每步 128 次事件预算限制。
- Native PARTS 支持虚拟和普通 Bukkit 实体。绑定期间拒绝单独 `play`、`playAnimation`、`pause` 和 `resume`。启用 `runtime_animation` 时仅接管已选的同名 base 轨，自动状态层会阻止绑定。其他轨道、程序化修改和弹簧继续工作。
- `inspect(display, mapping, representation)` 只预检。具备合格闭环资源的 FRAMES 以 `1 / frameCount` 量化，连续落入同一帧不会重复换物品。组快照报告的是逻辑 PARTS 路径。Ray、Mesh、物品和 GUI 的着色器时钟无法直接接受任意组相位。显式选择这些路径时应处理拒绝结果。已有的每人表示偏好在动态控制期间可暂退 PARTS，解除后按当前资源恢复。
- 兼容目录发布保留相位。同步的普通 PARTS 可以在同一物理页按唯一动作名称更新槽号。要求客户端资源包、几何 LOD、骨架、所用轨道及其时长和播放模式不变。迁移保留原实体、挂点和订阅，不重播事件。配置了运行时控制器、使用外观层或已保留其他表示的展示仍需整套对应资源兼容。物理模型、骨架或片段资源不兼容时，相应显示以 `RESOURCE_CHANGED` 退出并解绑。失败的目录准备保留原代。服务和旧代句柄失效后，请重新查询。

## 确认资源包

在主线程用 `packState(viewer)` 检查玩家，再发送依赖模型的物品或虚拟展示包。详见[分发设置](configuration.md)。

Paper 上的管理员可以用[可见性诊断](commands.md#排查模型可见性)联查资源包回执和指定实例。默认显示首个阻塞原因和下一步。用 `details` 区分服务端记录、推断和未知。只有选中实例才报告现场展示状态。命令仅读取已有证据，实例、资源包和观察者路由保持原样，也不会执行第三方观察者策略。输出省略签名 URL、绝对路径、原始 UUID 和玩家私有数据。

开发者可用 `worldModel(id, Renderer.NATIVE)` 查询已发布的 Native 世界资源，再用 `NativeDisplay.supports(kind)` 检查指定实例的表示支持，用 `representation(viewer)` 查询该观察者当前的表示。`runtimeSupport` 的结果只适用于所查询的功能。例如，缺少 `RUNTIME_ANIMATION` 时仍可按各自的能力检查基础 Ray、Mesh 或静态 Native 展示。资源包回执和发包记录都无法验证客户端画面或判断 Iris 状态。[临时兼容试显](commands.md#临时兼容试显)由管理员邀请、目标玩家操作，要求当前包已确认且传输能隔离目标连接。试显不会修改第三方插件的展示句柄。

- `converter.resource-pack.url` 指向本次构建的 `ModelCore.zip` 时，ModelCore 用请求 UUID 和 ZIP 的 SHA-1 管理分发。只有本次请求收到 `SUCCESSFULLY_LOADED` 才标为 `LOADED`。`DOWNLOADED` 仍需等待，`DECLINED` 或 `FAILED` 时提供替代内容。
- URL 留空且有已发布版本时，状态从 `WAITING` 开始。外部管理器发包前保存 `modelcore.resourceVersion()` 的值、当前连接和本次请求 UUID。成功回执抵达后，核对请求和连接，再在主线程调用下面的方法。重试前废弃上次请求，防止过期成功回执覆盖新状态。
- 手动预装的启动目录可以返回 `UNMANAGED` 和空版本。请自行确认玩家已装包。修改手动 TSV 后重新加载，若出现 `catalog-` 前缀的新令牌，需按外部分发流程重新确认。

```java
private boolean confirmLoaded(ModelCoreService modelcore, org.bukkit.entity.Player viewer,
                              String requestedVersion) {
    return viewer.isOnline() && requestedVersion != null
        && modelcore.confirmPack(viewer, requestedVersion)
        && modelcore.packState(viewer) == PackState.LOADED;
}
```

版本失效、玩家已离线、由 ModelCore 托管请求或没有活动版本时，`confirmPack` 会返回 `false`。不要在回执里重新读取当前版本来证明之前的请求成功。`shaderModule()` 将校验过的混合包模块与版本一起返回。纯 Native 包和没有模块的手动目录返回空。

## 受控单模型预览和箱子槽位

需要限制可选模型时，用 `supportsStandalonePreview()` 检查服务端和当前目录，再给每名玩家打开一个独立会话。页面没有其他目录入口。下例用调用方自己的 `pets.post_fox` 权限过滤模型。

```java
ModelAccessProvider allowed = (player, id) ->
    id.equals("post_fox") && player.hasPermission("pets.post_fox");
var options = new PreviewOptions("post_fox", 0)
    .camera(45, 10, 1, false)
    .buttons("选用", "取消", "返回");

if (modelcore.features().contains(ModelCoreService.Feature.ISOLATED_PREVIEW)
        && modelcore.supportsStandalonePreview()) {
    var opened = modelcore.openPreview(owner, viewer, options, allowed, result -> {
        if (result.reason() == PreviewResult.Reason.CONFIRMED) {
            owner.getLogger().info("已选用 " + result.options().modelId());
        }
    });
    opened.ifPresent(session -> {
        // 在调用方后续的操作中更新该会话
        session.update(session.options().camera(90, 20, 1.25, false));
    });
}
```

- `openPreview` 返回空值时没有开启会话。检查玩家是否在线、是否有 `modelcore.preview` 权限、当前资源包是否已确认、模型是否支持 GUI，以及是否已有独立会话。托管包需要加载完成，手动安装的 `UNMANAGED` 包需要调用方自行确认。
- 访问检查接收规范化的物理模型 ID，在打开、更新和确认时执行。使用 `session.update(options.select(id, clip))` 选择其他获准模型和动作。更新被拒后保留原页，成功后旧按钮失效。动作索引属于当前物理模型。GUI 载体按自己的时钟循环，不能同步世界载体的一次播放进度。
- `camera(yaw, pitch, scale, spin)` 的水平角步长为 5.625°，俯仰角为 −70° 到 70°，步长 10°。缩放按 2 的四分之一次幂分档，从 0.25 到约 3.36。
- 只有 `CONFIRMED` 表示同意。返回对应 `BACK`，取消和 Esc 对应 `CANCELLED`，主动 `session.close()` 对应 `CLOSED`。按钮请求客户端回到上一屏。调用方可在回调里按需要恢复自己的界面。替换会话、失去权限、资源包不可用、断线和目录退役会产生相应结束原因。回调至多一次，调用插件停用或调度拒绝时可能没有回调。即使收到 `REPLACED`、`ACCESS_DENIED`、`PACK_UNAVAILABLE`、`DISCONNECTED` 或 `RELOADED`，也不要执行确认操作。调用插件停用时自行清理待处理的业务状态。

已有私人箱子可以预留一个槽位。下例假定玩家已经打开 `chest`，且该箱子有第 10 号槽位。

```java
if (modelcore.features().contains(ModelCoreService.Feature.GUI_SLOT)) {
    var status = modelcore.setGuiSlot(viewer, chest, 10, "post_fox",
        DisplayAnimation.looping(0), allowed, ItemStack.of(Material.BARRIER));
    // MODEL 对应模型，FALLBACK 对应替代物品，STALE 表示未写入
}
```

只更新当前私人箱子的目标槽位。共享箱子、已关闭或已更换的箱子返回 `STALE`。托管包未就绪、模型不支持 GUI 或过滤器拒绝时写入替代物品，传入 `null` 可清空。显示区和点击区都只有一个槽位。调用方负责保留并保护该槽位，处理点击和拖拽。不会注册全局库存拦截器，也不依赖 `oversized_in_gui`。需要较大画面时，可在支持图像组件的界面中使用 `modelcore.guiComponent(viewer, options, allowed, fallback)`，并自行预留 90 × 90 个 GUI 像素。该组件没有附带点击区域。

这里的 `allowed` 和 `options` 沿用上例。`setGuiSlot` 会复查当前箱子和目录。槽位越界抛出 `IndexOutOfBoundsException`。

## 带动作的物品

`createItem` 返回一个纸物品载体，其中写入已编译模型的命名空间 `item_model` 和自定义模型数据标签。
返回的 `ItemStack` 可继续放到 `ItemDisplay`、展示框、手持栏、物品栏或其他原版物品渲染上下文中，不限于
ModelCore 自带的世界样例。

需要同时转发协议数据或在聊天中给用户一个可复制入口时使用 `renderItem`。`RenderItem.component()`
只用于说明和复制载体字段，实际模型渲染需要把 `itemStack()` 放入物品栏、`ItemDisplay` 或自己的发包实现。
`craftEngineDefinition()` 只生成稳定的 `item_model` 定义。CraftEngine 公开的整数
`custom_model_data` 处理器无法代替 ModelCore 的动画颜色载体。

```java
var animation = DisplayAnimation.looping(0);
ItemStack stack = modelcore.createItem("post_fox", animation, world);
ItemStack pose = modelcore.createItem("post_fox", DisplayAnimation.paused(0, .25), world);
RenderItem snapshot = modelcore.renderItem("post_fox", animation, world);
```

以上三种调用可单独使用。运动动作从传入世界的当前游戏刻开始，重新创建会重新计时。暂停相位不依赖世界时间。`DisplayAnimation` 接受以下参数。

- 当前物理页的动作序号，范围为 0 到 15。
- `QUARTER`、`HALF`、`THREE_QUARTERS`、`NORMAL`、`ONE_AND_HALF`、`DOUBLE`、`TRIPLE` 或 `PAUSED`
  速度。
- `DEFAULT`、`LOOP`、`ONCE` 或 `HOLD` 播放方式。
- 仅用于暂停状态的相位。

`DEFAULT` 使用所选动作编译时记录的默认方式。速度表及限制与当前模型协议一致。`standard`、`looping`、
`once`、`holding` 和 `paused` 是便捷工厂方法。

通过 `createItem` 创建的物品由外部插件自行管理，包括它所在的实体或物品栏。ModelCore 不会追踪或移除该实体。

## 播放进度与发包展示

自管物品或虚拟展示需要播放进度时保留会话。

```java
AnimationPlayback playback = modelcore.playback(
    "post_fox",
    DisplayAnimation.looping(0),
    world
);

ItemStack initialMetadata = playback.itemStack();
double progress = playback.progress();
double seconds = playback.durationSeconds();
boolean ended = playback.finished();
```

`progress()` 是根据传入 Bukkit 世界时间计算的逻辑相位。实际渲染相位由客户端着色器计算，着色器没有回传
通道，因此画面相位可能按正常客户端时钟延迟略晚于该值。`elapsedSeconds()` 是 ModelCore 的 24000 刻时间
窗口内已经经过的秒数。移动中的会话可用 `totalElapsedSeconds()` 读取完整经过时间。
`durationSeconds()` 使用编码后速率对应的周期。暂停相位在 24 位载体中量化到 32767 个间隔。

代管展示通过 `worldDisplay.playback()` 取得当前会话。`play`、模型切换和目录提交后应重新获取。
调用方自行发包时可从 `carrier()` 同时取得物品模型、RGB 和下一次更新时间。发送时保存返回的
`nextUpdateTick()`，到达对应世界游戏刻时重新读取并发送。`Long.MAX_VALUE` 表示无需定时刷新。
这是完成 ONCE、锁定 HOLD 和跨周期校正的必要步骤。单独发送一次物品无法保证永久结束。

使用自有发包适配器时，把 `itemStack()` 写入虚拟展示的物品元数据，保留会话对象，切换动作时创建新会话
并更新物品。单独调用 `playback()` 不会创建展示，调用方负责跟踪观察者、发送更新和移除。
需要 ModelCore 管理这些操作时使用 `place()` 或 `placeNative()`。

CraftEngine 的 `item_display` 家具元素采用同一种载体形式。它先发送虚拟 `minecraft:item_display` 添加实体
数据包，再发送实体数据，物品元数据由 CE 物品 ID 和物品补丁生成。因此 CE 配置必须生成匹配的 ModelCore
`item_model` 与 `custom_model_data.colors[0]`，或者由单独的适配器发送 API 会话中的物品载体。CE 家具配置
不能直接接收 Bukkit `ItemStack`。

进度只对应几何动画。纹理翻页使用独立时钟，纹理 ONCE 和 HOLD 在 24000 刻窗口回绕时仍会重启。

## 代管世界展示

对已加载区块里的 `Location at` 调用 `display` 即可按编译结果选择单个展示或分组。也可以显式用 `place` 创建单个 `WorldDisplay`，或用 `placeNative` 创建分组 `NativeDisplay`。分组动作不能传给 `createItem`、`renderItem`、`playback` 或 `place`。这些调用都会抛出 `IllegalArgumentException`。

对于宿主 `Entity host`，用以下方法创建绑定。请保存返回的 `ModelDisplay` 句柄。

```java
private Optional<ModelDisplay> bind(ModelCoreService modelcore,
                                    org.bukkit.plugin.Plugin owner,
                                    org.bukkit.entity.Entity host) {
    var renderer = ModelDisplay.Renderer.CATALOG;
    var model = modelcore.worldModel("post_fox", renderer);
    if (!host.isValid() || model.isEmpty()) return Optional.empty();
    int idle = model.get().animationIndex("idle");
    if (idle < 0) return Optional.empty();
    return Optional.of(modelcore.attach(owner, host, model.get().id(), renderer,
        DisplayAnimation.looping(idle), 1f, EntityAttachment.FEET));
}
```

后续事件中先检查 `display.isAlive()`，再用 `display.playAnimation("sniff")` 播放一次嗅闻，或用 `display.playAnimation("walk")` 切换到行走。`display.visible(viewer, false)` 对指定玩家隐藏展示。结束时调用 `display.remove()`，或用 `modelcore.clear(owner)` 移除本插件的全部 API 展示。

[世界展示](world-displays.md)详述传输、UUID 和配额。[动态 Native](world-displays.md#动态-native) 有 `nativeSampler(id)`、`onRetire(...)`、`entityIds(viewer)` 和 `representation(...)` 的示例。

### 随宿主移动切换待机和行走

`Locomotion` 需要同一物理条目里两个不同且名称唯一的动作。示例 `post_fox` 和 `post_fox.native` 都有 `idle` 和 `walk`，还可用 `sniff` 临时中断跟随动画。参见[自动切换及单次动作中断](world-displays.md#随宿主移动切换待机和行走)。

## 文本图像

生成目录中，`image(id)` 只为具有独立贴图的模型返回文本图像。可用 `modelsWith("text_image")` 查询。手工目录由外部包提供对应路径。

```java
var sprite = modelcore.image("post_fox");
if (sprite.isEmpty()) return;
ModelImage image = sprite.get();
String ceText = image.placeholder();
String ceConfig = image.craftEngineDefinition();
if (ModelImage.supported()) {
    Component nativeComponent = image.component();
}
```

`component()` 是 ModelCore 的 Adventure sprite object。资源包加载后可以直接发送到聊天、Lore、Dialog 或
其他 Adventure 文本入口。`placeholder()` 是 CraftEngine 的文本语法，只有在 CE 加载
`craftEngineDefinition()` 返回的 `images` 配置后才会解析。Paper 和原版客户端不会自行解析
`<image:...>`。该文本图像使用模型 PNG 的静态视图，不携带几何动画时钟。动态悬停使用下方的 `tooltip(...)`。

## 物品、聊天与按钮的三维悬停预览

重新用配套 Java 编译器构建并发布 26.3 混合资源包。检查
`features().contains(ModelCoreService.Feature.MODEL_TOOLTIP)` 和 `details(id)` 中的
`supportsTooltip()`，或用 `modelsWith("model_tooltip")` 枚举可用模型。下面三种用法互相独立。
只有最后一行需要 Paper 的 `io.papermc.paper.registry.data.dialog.ActionButton`。
生成结果不会弹窗、生成实体、监听鼠标或发送更新包。

```java
var options = ModelPreviewOptions.builder("post_fox")
    .canvas(104, 88).modelSize(64).scale(1).offset(0, -3)
    .animation("idle").speed(1).paused(false)
    .autoRotate(true).yaw(0).pitch(10)
    .background(0x192D42).borderless(true).build();
Component fallback = Component.text("松林邮差狐");
ModelTooltip tip = modelcore.tooltip(viewer, options, fallback);

item.editMeta(meta -> {
    var lines = new java.util.ArrayList<Component>();
    var existing = meta.lore();
    if (existing != null) lines.addAll(existing);
    if (lines.size() + tip.lore().size() <= 256) {
        lines.addAll(tip.lore());
        meta.lore(lines);
    }
});
Component chat = Component.text("松林邮差狐").hoverEvent(tip.hoverEvent());
var button = ActionButton.builder(Component.text("松林邮差狐")).tooltip(tip.component()).build();
```

- 在 Paper 主线程调用玩家重载。它检查当前连接和加载状态。客户端版本或光影设置需另外核对。
- 纯组件重载可在后台使用。跨版本代理优先调用
  `modelcore.tooltip(options, clientVersion, confirmedVersion, fallback)`。传入接收者的实际游戏版本
  和该连接已确认加载的 ModelCore `resourceVersion()` 令牌。不要把当前发布版本当作客户端加载证据。
  已在外部验证客户端与当前包匹配时，也可调用 `modelcore.tooltip(options, PackState.LOADED, fallback)`。
  纯重载不读取世界或玩家状态。
- `tip.status()` 说明成功或回退原因。未确认加载、版本不符、缺少字体或 Sprite 支持、非 Ray GUI 模型、
  未知或重名动作都会回退，保留调用方提供的一行静态图标或文字。静态图标应选用该客户端已有的资源。
  动作名称忽略大小写，搜索整个动作库，省略时使用首动作。要消除歧义可直接指定物理分页 ID。
- 动画使用客户端游戏时钟循环播放，悬停不会重置起点。速度可选 0、0.25、0.5、0.75、1、1.5、2、3。
  速度 0 或 `paused(true)` 显示动作首帧，冻结自转与翻页。正常播放时翻页保持独立时钟。
  朝向按 5.625°、俯仰按 10° 量化，俯仰范围 ±70°。缩放 0.5 至 2，按 GuiTag 的四分之一倍频程取近值。
- 画布宽 24 至 160、高 24 至 158 GUI 像素。`rows()` 和 `canvasHeight()` 给出行数和对齐后的高度。偏移向右、向下为正，至少留出 18 像素。Java 默认 `modelSize(0)` 自动取最大正方形，并为可见边框向内留 1 像素。显式 `modelSize(64)` 固定 64 像素边长，偏移后需放得进画布。`scale` 只改变方形内的缩放，高倍率可能裁切。默认透明且无边框。`transparent()` 清底色，`border(rgb)` 启用边框，原版外框仍由客户端绘制。
- 将每一行完整写入 Lore。不要去掉空白占位、覆写字体颜色或把其他文字拼进预览行。
  原版物品 Lore 最多 256 行，极长内容和小屏幕仍可能被原版提示框定位器裁切。
  更新包后重新生成组件。共享或持久物品只有在所有接收者使用同一已确认资源时才适合保存动态 Lore。
- 26.3 混合包提供 Ray GUI。纯 Native 目标使用静态替代内容。服务端无法判断光影包是否替换了文字着色器。

### 声明式模板

在工程根目录的 `templates.yml` 中添加[模板示例](templates.md)里的 `base_card`。`templateIds()` 列出已加载的模板。下面通过与 Java 预览相同的渲染逻辑生成悬停提示。

```java
var variables = Map.of("model", "post_fox", "clip", "idle");
Component fallback = Component.text("松林邮差狐");
ModelTooltip tip = modelcore.renderTemplate(viewer, "base_card", variables, fallback);
Component chat = Component.text("松林邮差狐").hoverEvent(tip.hoverEvent());
```

`template(id, variables)` 只解析布局，模板不存在或参数无效时返回空。可将解析后的 `ModelTemplate` 传给 `renderTemplate(viewer, template, fallback)`。已核验客户端和包状态时可在后台调用 `renderTemplate(template, state, fallback)` 或 `renderTemplate(id, variables, state, fallback)`，其中 `state` 为 `PackState`。模型或动作未知会在渲染时回退，检查 `tip.rendered()` 和 `tip.status()`。

`/modelcore admin template reload` 解析失败时保留上一份有效布局。成功后请重新解析缓存的模板。图片、字体和部分布局参数随包生成，修改后按[模板页](templates.md)重新构建和确认版本。

## 分析已发布的模型

`details(id)` 描述物理条目的后端和功能。若需要了解模型规模和动作范围，使用 `inspect(id)`。

### 查询已发布的几何与动作范围

`inspect(id)` 从一次已校验的发布中读取 `model()`、`details()` 和统计，查询时不读盘、不解析源文件。
启动校验完成前或使用手动目录时可能返回空。保留的快照在重载后仍可读，获取最新数据需重新查询。
指定物理 ID 会直接查询该条目。例如 `inspect("post_fox")` 查询 Ray，查 Native 可先解析成对变体。

```java
var analysis = modelcore.modelForBackend("post_fox", "native")
    .flatMap(entry -> modelcore.inspect(entry.id()));
analysis.ifPresent(a -> {
    int clip = a.model().animationIndex("idle");
    if (clip < 0 || a.bounds().height() == 0) return;
    double scale = a.bounds().scaleForHeight(1.8);
    var box = a.bounds(clip).scaled(scale).translated(10, 64, -2);
    double width = box.width();
    int logicalDisplays = a.displayCount();
});
```

- `bounds()` 覆盖全部动作，`bounds(index)` 按目录序号取单个动作的运动范围。坐标相对展示原点，单位为格。
  `scaled` 围绕原点等比缩放，`translated` 沿坐标轴平移。调用方需自行处理世界旋转和实体碰撞。
  `scaleForHeight` 要求模型高度和目标高度为正。放置展示前另行检查结果在 0.1 到 16 内。
- `cubes()`、`triangles()` 和 `bones()` 统计读入的几何与骨骼，`primitives()` 为编译图元数。
  `textureWidth()`、`textureHeight()` 给出主图尺寸。`groups()` 为运动组数，`displayCount()` 是全细节逻辑展示数。
  分组 Native 按组计，其余为 1。距离、帧播放和观察者会影响实际可见数量与流量。
- `samples()` 在 Ray 和 Mesh 中表示存储的采样点数，在动态 Native 中表示编译时姿态求值次数，静态 Native 为 1。
  `maxError()` 使用报告原始单位，`maxErrorAuthorPixels()` 统一换算为作者像素。两者只反映编译探针，无法衡量网络和客户端插值误差。
- `sourceFile()` 是供展示的相对路径，无法安全表示时为空字符串。`warningCount()` 是报告中的总条数。
  `warnings()` 只保留前 3 条，每条最多 160 个 Unicode 码点。完整诊断在 `models-report.json`。

## 骨骼、挂点与局部命中盒

### 直接控制已导出的 Native 骨骼

用 `placeNative` 创建[示例蓝图](world-displays.md#同一逻辑模型的两种资源)的展示，保存返回的 `NativeDisplay`。在 Paper 主线程调用下例。晴空邮艇开始巡航时给 `rudder` 叠加偏航，四元数使用半角。潮汐秘匣的 `open` 保持最后一帧。

```java
private void steer(NativeDisplay skiff, double degrees) {
    if (!skiff.isAlive() || !skiff.modelId().equals("brass_skiff.native")) return;
    skiff.playAnimation("cruise");
    double half = Math.toRadians(degrees) / 2;
    skiff.setBoneOverride("bone:rudder",
        BoneOverride.rotate(0, Math.sin(half), 0, Math.cos(half)));
    BonePose hook = skiff.bonePose("locator:cargo_hook");
}

private void openCoffer(NativeDisplay coffer) {
    if (!coffer.isAlive() || !coffer.modelId().equals("tide_coffer.native")) return;
    coffer.playAnimation("open");
}
```

`steer` 在开始巡航时调用一次。后续调整只更新 `setBoneOverride`，重复播放 `cruise` 会重启动作。用 `skiff.clearBoneOverride("bone:rudder")` 恢复当前动画。`hook.x()`、`hook.y()`、`hook.z()` 为读取时挂点的世界坐标。开箱过程中可在后续事件里读取 `coffer.bonePose("bone:lid")` 和 `coffer.bonePose("locator:lid_handle")`。挂点只读。替换模型时先查 `boneNodes()` 的写入权限，用完释放展示。

### 从源模型准备采样帧

先用 `/modelcore admin nodes <ID>` 查询选择器。用 `display.modelId()` 取得实际展示的物理 ID。
在已完成加载的目录中，`modelsWith("bone_source")` 列出带源指纹的模型。手工目录和旧报告缺少该能力。
要准备采样器，请启用 `converter.enabled`，保留生成当前报告的工程与编译设置，必要时重新导入。

`display` 是上文绑定 `post_fox` 时保存的 `ModelDisplay` 句柄。在主线程提交一次请求，依次选择头部骨骼和鼻尖挂点。节点 0 用于测试局部命中盒，节点 1 用于读取挂点。

```java
String physical = display.modelId();
if (modelcore.details(physical)
        .filter(d -> d.capabilities().contains("bone_source")).isEmpty()) return;
var ready = modelcore.prepareBones(physical, java.util.List.of("bone:head", "locator:muzzle_tip"))
    .thenApply(BoneSampler::frame).toCompletableFuture();
var box = new BoneBox(-2, -2, -2, 2, 2, 2);
double[] tip = new double[3];
```

保留 `ready`、`box` 和 `tip`，在后续主线程技能事件中读取。使用前确认射线与目标展示位于同一世界。

```java
if (!display.isAlive()) return;
BoneSampler.Frame frame;
try {
    frame = ready.getNow(null);
    if (frame == null) return;  // 尚在准备
    display.sampleBones(frame);
} catch (java.util.concurrent.CompletionException
         | IllegalArgumentException | IllegalStateException error) {
    owner.getLogger().warning("挂点不可用 " + error);
    return;  // 调用方应丢弃失败的请求，核对模型和版本后再准备
}
if (frame.visible(1)) frame.point(1, 0, 0, 0, tip, 0);  // tip 为世界坐标
var eye = viewer.getEyeLocation();
var dir = eye.getDirection();
double distance = frame.intersect(0, box, eye.getX(), eye.getY(), eye.getZ(),
    dir.getX(), dir.getY(), dir.getZ(), 6);
boolean hitHead = Double.isFinite(distance);
```

- 每次请求接受 1 至 128 个不同节点，索引按传入顺序排列。名称和 ID 区分大小写。可使用列表给出的
  `bone#N` 或 `locator#N` 消除歧义。准备任务与转换器共用后台线程，执行中和排队的准备任务合计最多 8 个。
  队列满、输入改动、节点不存在或歧义等会使请求异常完成。同步回调可能在转换线程或插件停用线程执行。
  请将耗时处理交给自己的执行器，避免阻塞回调或在主线程等待结果。
- 同一物理模型和节点组合可共享不可变的 `BoneSampler`。`activeBones()` 包含所选节点依赖的祖先。
  每个并发使用者单独创建 `sampler.frame()`，顺序调用可复用同一帧。采样会覆盖帧，只有成功后才能读取。
  `sampler.version()` 标识模型配置、依赖、编译器及目标等输入。旧采样器可继续独立采样。
  实际展示拒绝物理 ID 或源指纹不同的帧。资源包 ZIP 摘要相同也可能需要重新准备。
- `frame.sample(clip, phase)` 可在后台按目录动作索引采样，返回作者像素空间的姿态。
  相位取 0 至 1，1 包含最后一帧。`sampler.seconds(clip)` 是播放速率量化前的动作时长。
  `display.sampleBones(frame)` 只能在主线程调用，即使没有观察者也使用当前逻辑时钟和展示变换，
  输出以格为单位的世界坐标。动态 Native 展示还会计入当前实例的骨骼覆盖。`worldSpace()` 区分两者。`clip()` 与 `phase()` 记录本次采样参数。
  客户端插值、网络延迟、渲染量化及 Native 分组近似都可能影响画面。
- `point` 的局部偏移和 `BoneBox` 的边界始终使用作者像素。`matrix(node, dst, offset)` 写出 12 个
  double，按行存储从节点局部到本次采样空间的 3×4 仿射变换。`visible` 反映骨骼层级的动画可见性，
  玩家追踪和资源包就绪状态需另外检查。
- 射线原点、方向、最大距离和返回距离均使用本次采样空间。方向须非零，最大距离须有限且非负。
  盒内起点返回 0，未命中、节点隐藏或矩阵奇异时返回正无穷。盒子由调用方定义，查询不会创建实体。
  方块遮挡、距离权限、伤害和交互事件由调用方处理。需要已编译的 Native 刚体组时使用 `nativeSampler(id)`。

准备失败或取消时丢弃这次结果。先检查 `display`、物理 ID 和源文件版本是否仍匹配，再决定是否重新提交。不要把同一请求每刻放回队列。

## 动作库与服务端混合

先检查 `features()`。分页使用 `CLIP_PAGES`，时钟使用 `ANIMATION_TIMELINE`，变量、层、节点调整和过渡分别使用 `CPU_MOLANG`、`CPU_LAYERS`、`CPU_BONE_CONTROL`、`CPU_TRANSITION`。通过 `inspect(id).flatMap(ModelAnalysis::imports)` 读取 `IMPORT_STATISTICS`，旧制品可能没有数据。`supportsAnimation()` 描述后端能力，`hasAnimations()` 描述当前制品的实际动作。

`libraryId` 是第一页的 ID，`sampler` 是前文准备的 `BoneSampler`。以下代码假设已为同一物理页准备两个动作、首个动作有正时长、节点 0 是骨骼，且调用方提供生命值快照 `double healthSnapshot` 与事件处理方法 `onEvent(String, String)` 和 `onComplete()`。`actions(libraryId)` 返回各页物理 ID 和页内槽号。已有展示可用 `playAnimation(name)` 按名称跨页，切换后按新的 `display.modelId()` 准备采样帧。

```java
var pages = modelcore.actions(libraryId);
for (var action : pages) {
    String carrier = action.modelId();
    int slot = action.clip().index();
    // 创建展示时同时使用 carrier 和 slot。
}

var clock = new AnimationTimeline(sampler.seconds(0), true, sampler.events(0));
var frame = sampler.frame();
var mix = new BoneSampler.Mix(
    List.of(new BoneSampler.Layer(1, .4, 10, .8, Set.of(0))),
    List.of(BoneSampler.Adjustment.visibility(0, true)),
    (name, args, time, life) -> name.equals("query.health")
        ? OptionalDouble.of(healthSnapshot) : OptionalDouble.empty());
clock.advance(.05, marker -> onEvent(marker.kind(), marker.payload()), this::onComplete);
frame.sample(0, clock.state().phase(), mix);
frame.transition(0, clock.state().phase(), 1, .4, .25, mix);
```

为每个独立时钟保留一个 `AnimationTimeline`。持续推进时使用实际逻辑增量。暂停、恢复、变速和定位分别用 `pause()`、`resume()`、`speed(factor)` 和 `seek(phase)`。循环时末端事件先于下一圈起点，单次播放在结束时回调一次。事件载荷是数据，禁止直接执行其中的脚本。

`Layer` 按优先级从小到大覆盖已写通道，空遮罩覆盖全部，非空遮罩使用所选骨骼下标。完整过渡先将未写通道淡回绑定姿态，再叠加层和节点调整。权重由调用方按时间给出，旋转走四元数短弧，显隐在 0.5 处切换。局部与全局旋转空间不一致时拒绝混合。这个采样结果适用于命中盒、附件和自有渲染器。CPU 混合结果不会自动写回物品。需要直接改变已导出的动态 Native 骨骼时，在 `NativeDisplay` 上调用 `setBoneOverrides(...)`。

## 自动转换与热重载

`ModelCoreService` 只读取已发布的模型。用[配置](configuration.md)指定工程路径和构建目标，按[导入说明](models.md)准备源文件，再使用[管理命令](commands.md)。`/modelcore admin check` 试编译，`/modelcore admin import` 要求至少有一个参与编译的蓝图并发布完整工程。启用转换器时 `/modelcore admin convert` 和 `/modelcore admin reload` 发布完整工程，关闭时 `reload` 读取手动目录。

重载前后的构建记录和分发策略相同时，菜单、展示与播放状态可继续使用。仅服务端轨迹变化时，客户端 ZIP 可能保持不变。`resourceVersion()` 无法单独判断动作轨迹是否变化。运行时切换后请重新获取目录快照、播放会话和采样器，确认展示仍然存活。

离线工具可用[构建与 CLI](building.md)中的 `scan`、`clips`、`nodes`、`pose`。Java 编译模块的 `lab.modelcore.pack.PackBuilder` 提供对应的同步读盘方法，放在工作线程调用。`pose` 返回的 `ModelPose.Sample` 使用量化前的作者像素，包含位置、显隐和行主序 3×4 仿射矩阵。已编译分组请用 `nativeSampler(id)`，位移单位为格。

### 外部导出工具

可将受支持的源文件直接放入 `blueprints/`。需要把外部 Blockbench 项目、PNG、`.mcmeta` 和 GeckoLib 动作库复制到平铺的 `models/` 时，可选用 `tools/import_external.py`。下例在仓库根目录运行，将晴空邮艇以独立 ID 暂存。默认蓝图已能直接编译，无需执行此步。脚本只做复制和参考解析预检，正式编码与后端校验由 Java 编译器完成。

```powershell
python -X utf8 tools/import_external.py blueprints/wayfarers/brass_skiff.bbmodel `
  --id skiff_copy --name "Skiff Copy" `
  --animation idle --animations "cruise,bank" `
  --output models
```

该脚本默认只选主动作，`--animations all` 在主动作之外最多选择 15 项，并列出剩余名称。
显式列表超限会报错。脚本将 `--parameter` 中的裸名称补为 `query.<name>`，覆盖内容不同的文件需要 `--force`。
Java 蓝图的全部动作模式超限时要求显式选择。第三方素材的使用与再分发仍需符合其许可证。
