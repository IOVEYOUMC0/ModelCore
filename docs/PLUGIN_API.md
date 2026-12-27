[简体中文](PLUGIN_API.md) | [English](PLUGIN_API_EN.md)

# 外部插件 API

ModelCore 通过 Bukkit 服务向服务端插件提供带版本号的调用接口。外部插件可查询已经编译的模型目录、打开
ModelCore 预览、生成带动作状态的原版物品载体，以及放置由 ModelCore 管理的临时展示实体，不需要依赖内部指令类或
数据位域。

API 版本 2 包含在 `ModelCore.jar` 内。Java 25 的默认制品以 Paper 26.3 编译。1.21.5 至 1.21.11
使用 `-PpaperBaseline=1.21.11` 构建的 Java 21 插件及配套 API。请使用同次构建的 API 和插件。
新接口保持原有调用签名，早期 API 2 制品不包含下方的 `ModelDisplay`。

## 依赖与查找

外部插件可声明可选前置：

```yaml
softdepend: [ModelCore]
```

编译时引用 `ModelCore.jar`，运行后在 ModelCore 启用完成时查找服务：

```java
import lab.modelcore.api.ModelCoreService;
import org.bukkit.Bukkit;

ModelCoreService modelcore = Bukkit.getServicesManager().load(ModelCoreService.class);
if (modelcore == null || modelcore.apiVersion() != ModelCoreService.API_VERSION) {
    // ModelCore 不存在，或其 API 版本不兼容。
    return;
}
```

外部插件可以没有 ModelCore 时使用 `softdepend`，必须依赖时使用 `depend`。ModelCore 不反向依赖外部插件。

## 为宠物、NPC 和玩家装扮绑定模型

在主线程中传入调用方插件 `owner` 和已经存在的 Bukkit 实体 `host`。例如将模型绑定到实体脚部，
只跟随位置和偏航角。以下示例要求已为逻辑模型生成 Native 资源，且目录已完成加载。

```java
import lab.modelcore.api.*;

var renderer = ModelDisplay.Renderer.NATIVE;
var model = modelcore.worldModel(id, renderer).orElseThrow();
int idle = model.animationIndex("idle");
if (idle < 0) throw new IllegalArgumentException("缺少 idle 动作");
ModelDisplay display = modelcore.attach(owner, host, id, renderer,
    DisplayAnimation.looping(idle), 1f, EntityAttachment.FEET);
// 在调用方的行为事件中切换动作。未知名称或重名会被拒绝。
display.playAnimation("idle");
```

- 固定位置或外部虚拟宿主使用 `modelcore.display(owner, location, id, renderer, animation, scale)`，
  随后可调用 `display.move(location, 2)`。两种入口都会按编译元数据选择单物品或分组展示。
- `CATALOG` 沿用目录后端。显式指定 `NATIVE`、`RAY` 或 `MESH` 时必须存在对应资源。
  只有 Ray 和 Native 双输出时才可以直接通过 Ray 逻辑 ID 查找其 Native 变体。
  光影状态未知时优先选择 `NATIVE`。需要为特定观察者改用 Ray 时，见下文的分组展示接口。
- `new EntityAttachment(side, up, forward, followPitch, interpolationTicks)` 使用方块单位。
  偏航 0° 时正侧向为 +X，前向为 +Z。偏移只随偏航旋转，俯仰可独立跟随。插值为 0 至 59 tick。
  绑定复用主线程调度器，位置和朝向都没变化时跳过移动。调用方无需另建定时器。
- 绑定不会修改、隐藏或骑乘宿主。外部插件需要同步自己的隐身策略，可调用 `display.visible(viewer, false)`。
  宿主失效、切换世界或目标区块未加载时展示结束。跨世界请重新绑定。调用方可随时 `close()`。
- 旧服缺少界面 API 时仍可使用世界展示。需要发送 Adventure 图像前检查 `ModelImage.supported()`。
  纯 Native 资源没有 Dialog 预览。CraftEngine 标签和配置的文本生成仍可单独使用。

## 服务操作

```java
public interface ModelCoreService {
    int apiVersion();
    List<ModelInfo> models();
    Optional<ModelInfo> model(String id);
    Optional<ModelInfo> worldModel(String id, ModelDisplay.Renderer renderer);
    ModelDisplay display(Plugin owner, Location at, String id, ModelDisplay.Renderer renderer,
                         DisplayAnimation animation, float scale);
    ModelDisplay attach(Plugin owner, Entity source, String id, ModelDisplay.Renderer renderer,
                        DisplayAnimation animation, float scale, EntityAttachment attachment);
    Optional<ModelImage> image(String id);
    boolean openPreview(Player player, String modelId, int animation);
    ItemStack createItem(String modelId, DisplayAnimation animation, World world);
    RenderItem renderItem(String modelId, DisplayAnimation animation, World world);
    AnimationPlayback playback(String modelId, DisplayAnimation animation, World world);
    WorldDisplay place(Plugin owner, Location location, String modelId,
                       DisplayAnimation animation, float scale);
    NativeDisplay placeNative(Plugin owner, Location at, String id,
                              DisplayAnimation animation, float scale);
    int clear(Plugin owner);
}
```

| 操作 | 结果 | 线程要求 |
| --- | --- | --- |
| `models()` / `model(id)` | 返回不可变的已编译目录快照 | 任意线程 |
| `openPreview(...)` | 打开指定动作的单模型对话框 | 服务端主线程 |
| `createItem(...)` | 返回新的原版载体 `ItemStack` | 服务端主线程 |
| `renderItem(...)` | 返回 `ItemStack`、载体颜色值和可复制的 Adventure 组件 | 服务端主线程 |
| `playback(...)` | 把物品载体、逻辑起点和进度查询组成一次播放会话 | 服务端主线程 |
| `place(...)` | 创建单个受管理的世界展示，返回 `WorldDisplay` | 服务端主线程 |
| `placeNative(...)` | 创建带刚体分组动画的世界展示，返回 `NativeDisplay` | 服务端主线程 |
| `clear(owner)` | 移除该插件创建的全部存活展示 | 服务端主线程 |

在错误线程调用会抛出 `IllegalStateException`。未知模型、越界动作序号、无效缩放和格式错误会抛出
`IllegalArgumentException`，接口不会自动截断或静默忽略。

`ModelInfo` 提供目录 ID、展示名、带命名空间的物品模型 ID、按线路顺序排列的动作名称、编译得到的模型
高度，以及逐动作的编译时长。`animationInfo(index)` 返回时长秒数和默认播放方式。API 2 之前生成的目录在
重新构建前会返回零秒和 `DEFAULT`。

## 文本图像

生成目录中，`image(id)` 只为具有独立贴图的模型返回文本图像。可用 `modelsWith("text_image")` 查询。手工目录由外部包提供对应路径。

```java
ModelImage image = modelcore.image("foxmaid").orElseThrow();
Component nativeComponent = image.component();
String ceText = image.placeholder();       // <image:modelcore:item/foxmaid>
String ceConfig = image.craftEngineDefinition();
```

`component()` 是 ModelCore 的 Adventure sprite object。资源包加载后可以直接发送到聊天、Lore、Dialog 或
其他 Adventure 文本入口。`placeholder()` 是 CraftEngine 的文本语法，只有在 CE 加载
`craftEngineDefinition()` 返回的 `images` 配置后才会解析。Paper 和原版客户端不会自行解析
`<image:...>`。该文本图像使用模型 PNG 的静态视图，不携带几何动画时钟。需要动画时仍使用
`renderItem(...)` 或 `playback(...)`。

## 预览

```java
boolean shown = modelcore.openPreview(player, "foxmaid", 3);
```

该调用使用与 `/modelcore preview dialog` 相同的目录页面和权限。玩家离线、服务端不能接收对话框，或玩家没有
`modelcore.preview` 时返回 `false`。外部插件自行决定何时向玩家提供该功能。

## 带动作的物品

`createItem` 返回一个纸物品载体，其中写入已编译模型的命名空间 `item_model` 和自定义模型数据标签。
返回的 `ItemStack` 可继续放到 `ItemDisplay`、展示框、手持栏、物品栏或其他原版物品渲染上下文中，不限于
ModelCore 自带的世界样例。

需要同时转发协议数据或在聊天中给用户一个可复制入口时使用 `renderItem`。`RenderItem.component()`
只负责说明和复制载体字段，实际模型渲染仍需要把 `itemStack()` 放入物品栏、`ItemDisplay` 或自己的发包实现。
`craftEngineDefinition()` 只生成稳定的 `item_model` 定义。CraftEngine 公开的整数
`custom_model_data` 处理器无法代替 ModelCore 的动画颜色载体。

```java
ItemStack stack = modelcore.createItem(
    "foxmaid",
    DisplayAnimation.looping(3),
    player.getWorld()
);
```

运动中的动作以传入世界当前的游戏刻作为起点。稍后重新创建物品会从起点重新播放。暂停状态不依赖时间：

```java
ItemStack pose = modelcore.createItem(
    "foxmaid",
    DisplayAnimation.paused(3, 0.25),
    world
);
```

`DisplayAnimation` 包含：

- 0 到 15 的动作序号；
- `QUARTER`、`HALF`、`THREE_QUARTERS`、`NORMAL`、`ONE_AND_HALF`、`DOUBLE`、`TRIPLE` 或 `PAUSED`
  速度；
- `DEFAULT`、`LOOP`、`ONCE` 或 `HOLD` 播放方式；
- 仅用于暂停状态的相位。

`DEFAULT` 使用所选动作编译时记录的默认方式。速度表及限制与当前模型协议一致。`standard`、`looping`、
`once`、`holding` 和 `paused` 是便捷工厂方法。

通过 `createItem` 创建的物品由外部插件自行管理，包括它所在的实体或物品栏。ModelCore 不会追踪或移除该实体。

## 播放进度与发包展示

把物品发送给真实或虚拟展示实体时，同时创建播放会话：

```java
AnimationPlayback playback = modelcore.playback(
    "foxmaid",
    DisplayAnimation.looping(3),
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

```java
WorldDisplay display = modelcore.place(
    this,
    location,
    "foxmaid",
    new DisplayAnimation(3, DisplayAnimation.Speed.DOUBLE,
        DisplayAnimation.Playback.LOOP, 0),
    1.5f
);

display.play(DisplayAnimation.holding(2));
display.scale(2.0f);
display.remove();
```

位置和朝向取自传入的 `Location`。`play` 使用所在世界当前的游戏刻重新开始动作。
`scale` 修改 0.1 到 16 范围内的等比缩放。`remove` 可重复调用。世界卸载、所有者清理或插件禁用会使句柄失效。
`move`、`transform`、`brightness`、`visible`、`switchModel`、`pause` 和 `resume` 均在主线程调用。
`api.max-displays-per-plugin` 和 `api.max-displays-total` 默认分别为 256 和 1024。每个展示部件占一个配额，
包括虚拟部件。观察者数量不影响配额。调用方自行发送的物品不计入。

重载按模型 ID 和唯一动作名称迁移代管展示。无法映射的展示会移除并记录日志，可通过 `isAlive()` 检查。
外部播放会话在目录提交后失效。插件禁用后应释放旧服务引用。

### 展示传输与观察者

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

## 自动转换与热重载

`converter.enabled` 关闭时，`/modelcore admin reload` 只重新载入当前目录。开启后，它与 `/modelcore admin convert` 都会
调用构建器，并在成功后热重载新目录。两个命令均需要 `modelcore.reload` 权限。

配置现有 ModelCore 项目目录：

```yaml
converter:
  enabled: true
  project-root: "/srv/modelcore-lab"
  jobs: 2
  memory-mb: 512
  ray-steps: 900
  cache-directory: ".model-cache"
  output-directory: "generated"
  timeout-seconds: 600
  resource-pack:
    url: "https://pack.example/modelcore/ModelCore.zip"
    prompt: "ModelCore model pack"
    force: false
```

插件在受控后台执行器中调用内置 Java 编译器，不启动 Python 或其他子进程。在配置项目的 `models/`
中添加或替换模型后执行 `/modelcore admin convert`。构建器按原有目录规则扫描输入，不需要服务端安装 Python、
NumPy、Pillow 或 Minecraft 客户端 JAR。

转换器在暂存目录生成四份制品和 `build.json`。后台校验 SHA-256、ZIP 内容与 CRC、目录、报告和协议。
回执涵盖资源包、模块、模型目录和报告。回执和分发策略均未变化时，插件仍安装已校验的磁盘制品，
同时保留运行中的菜单、命令预览和播放会话。单独修改服务端轨迹也会触发新快照发布。
旧版生成目录如缺少回执，请用新版编译器重新执行 `/modelcore admin convert`。

配置 `converter.resource-pack.url` 后，HTTP 服务需提供该版本 ZIP。每次发布生成新 UUID，
使用 SHA-1 发送，只移除 ModelCore 上一次请求的 UUID。玩家加载成功后才能使用新版预览和代管展示。

URL 留空或手动热重载更改了目录时，外部管理器应保存本次请求的 `resourceVersion()`，仅在该玩家
成功加载对应资源后在主线程调用 `confirmPack(player, version)`。禁止用回调到达时的最新版本冒充请求版本。
`shaderModule()` 同时返回已验证模块和版本。旧式本地启动目录为 `UNMANAGED`，依赖管理员预装。
外部发包前自行在主线程检查 `packState(player)`，托管版本须为 `LOADED`。
`details(id)`、`shaderModule()` 和 `resourceVersion()` 可跨线程读取，旧式目录可能没有元数据。

`jobs` 控制并行模型数，`memory-mb` 限制估算工作集，`timeout-seconds` 控制整个任务的协作取消期限。
`cache-directory` 保存以模型、依赖文件、选项、协议和编译器版本计算键的缓存；未变化的模型会复用
已验证结果，输入变化只重建对应模型。

仓库中的 Python 编译器继续作为独立的参考实现与算法实验工具。生产插件、Java CLI 和自动热重载不再调用它。
支持范围和迁移限制见 [Java 编译器](JAVA_COMPILER.md)。

## 暂存外部模型导出

`tools/import_external.py` 是供导出 Blockbench 工程及 GeckoLib 兼容动画侧车的外部插件或转换器使用的可选
构建期桥接工具。ModelCore 不会在运行期加载该导出插件。

```powershell
python -X utf8 tools/import_external.py path/to/model.bbmodel `
  --id foxmaid --name "Fox Maid" `
  --animation-file path/to/gecko.json `
  --animation idle --animations "parallel0,parallel1" `
  --parameter ysm.head_pitch=0 --parameter ysm.is_close_eyes=0 `
  --output models
```

该命令会：

1. 校验目录 ID、展示名、模型及侧车；
2. 复制 `.bbmodel`、其内嵌贴图、可解析的本地 PNG 引用及对应 `.mcmeta`；
3. 把侧车复制为 `<id>.animations.json` 并生成 `<id>.ui.json`；
4. 使用 ModelCore 常规 Blockbench 与动画读取器读取暂存文件，构建选中的动作并输出提示；
5. 目标已有不同文件时拒绝覆盖，只有传入 `--force` 才明确替换。

`--animations all` 会按来源顺序在协议的 16 条动作槽限制内选择全部动作。主动作占用一个槽，因此还会选择
最多 15 个附加动作，多出的名称会被明确输出。显式逗号列表超过限制时直接报错。省略 `--animations` 时只
选择主动作。

`--parameter QUERY=VALUE` 按 BetterModel 命名查询上下文的思路，为 ModelCore 的编译期 Molang 求值器提供固定
数值。裸名称会写成 `query.<name>`。数值会烘焙进该模型变体，运行期不会自动变化。需要表达多个
BetterModel 风格状态时，用不同 ID 和参数组分别调用导入器，再由服务端选择对应的已编译模型 ID。这样原本
因缺少查询参数而被跳过的独立通道可以继续转换。

这一步只负责暂存与解析预检。`pack/make_pack.py` 仍负责正式编码及后端检查，生成的资源包仍需安装并加载
到客户端。

## 服务不负责的内容

`ModelCoreService` 的渲染方法只操作已经编译进目录的模型，不会编译外部插件传入的任意模型。独立的管理员
转换流程可以在替换生成制品后调用离线编译器，再更新服务端目录。

对于 MaidTalesCore 这类第三方模型来源：

1. 其构建或转换工具生成支持的 `.bbmodel`，需要时同时生成 GeckoLib 动画侧车文件；
2. `tools/import_external.py` 把选中的文件暂存到 `models/`，再由 ModelCore 的离线资源包构建器编译，并把
   选中的动作写入目录；
3. 服务端发布或加载生成的资源包及 `models.tsv`；
4. 外部插件使用本接口引用编译后的目录 ID。

这样 BetterModel、CraftEngine 与 ModelCore 保持互相可选。第三方素材继续遵守各自许可证，不能在未取得兼容
授权时作为 ModelCore 的 MIT 资源一同发布。

### 动态 Native

`modelsWith("vanilla_world")` 列出 Java 编译目录中可走原版物品管线的模型。
`modelsWith("translucent_texture")` 标记 Native 贴图裁剪区域内含半透明像素的模型。
这两项描述资源特征，服务端无法据此判断玩家当前使用的光影包或开关。
`/modelcore catalog info <模型ID>` 展示动作时长、管线要求、更新预算和相关设置提示。
带报告的目录按 `gui` 能力筛选界面预览及补全，世界专用模型的 `openPreview` 返回 false。
旧手动目录没有能力表，保留原来的预览行为。

编译目录中带有 `native_motion` 能力的模型可以通过 `ModelCoreService.nativeMotion(id)` 查询
分组数和距离更新预算，再用 `placeNative(owner, location, id, animation, scale)` 创建一个
由一个或多个 ItemDisplay 部件组成的 `NativeDisplay`。同一刚体组共享一个部件，插件只按活动组
更新变换，并在没有已加载资源包的观察者或超出距离 LOD 时暂停更新。`NativeDisplay` 支持
动作切换、暂停、恢复、缩放、单玩家可见性和整体移除。`NativeMotionInfo.updatesPerSecond(...)`
估算活动部件的更新次数，实际网络流量还取决于可见玩家、移动、字段变化和协议封装。

### 同一逻辑模型的两种资源

在 gallery 或模型侧车配置中显式选择双输出。例如下面的模型保留 `manta` 的 Ray 图标、世界载体与 GUI，同时生成 `manta.native`。若已有同名 ID，构建会报错。静态模型可配合 `animation: "static"` 使用 `native_variant: "static"`。单后端配置保持不变。

```json
{"id":"manta","name":"Manta","file":"examples/manta.bbmodel","animation":"idle","native_variant":"motion"}
```

```java
var ray = api.modelForBackend("manta", "ray").orElseThrow();
var vanilla = api.modelForBackend("manta", "native").orElseThrow();
api.openPreview(viewer, ray.id(), 0);
var display = api.placeNative(owner, at, "manta", DisplayAnimation.looping(0), 1f);
display.onRetire(reason -> owner.getLogger().info("Manta retired " + reason));
display.interpolate(true);
display.move(destination, 3);
display.transform(new org.joml.Vector3f(0, .25f, 0),
    new org.joml.Quaternionf().rotateY(.5f), 1.2f, 3);
display.visible(viewer, true);
```

`placeNative`、`nativeMotion` 和 `nativeSampler` 可以接收逻辑 ID 或分组资源 ID。静态 Native 使用 `place` 加物理 ID。双输出的 `place` 和 `playback` 默认使用主 ID 对应的 Ray。调用方决定使用哪条路线。服务端没有探测 Iris。组内全部实体必须一起移动，仅支持同一世界已加载区块，移动和整体变换的插值为 0 到 59 tick。部分传送失败会回收整组，避免遗留分散的部件。整体变换按模型局部空间应用统一缩放、四元数旋转和平移。插值期间客户端混合各部件目标，逻辑时钟继续走。

相同资源重载保留外部句柄、部件 UUID、暂停状态、观察者设置和播放时钟。目录元数据、轨迹、动作、绑定部件或贴图不匹配时触发 `RESOURCE_CHANGED`。世界或所在区块卸载、Bukkit 模式下部件被外部移除会触发 `PART_LOST`。另外还有 `REMOVED`、`OWNER_DISABLED`、`SHUTDOWN` 和 `FAILURE`。回调在主线程清理后触发，重复注册会替换监听器。命令预览仍按预览会话清理。

### 为同一展示选择不同画面

编译动态 Native 时可选 `"native_frames": 10` 或 `20`。例如在上面的双输出模型中加上该字段，即可通过发包模式为不同玩家选择不同表示。此功能需要调用方明确选择，默认仍为多部件插值。

```java
import lab.modelcore.api.NativeDisplay.Representation;

// 在服务端主线程执行。先检查当前动作是否支持目标表示。
if (display.supports(Representation.FRAMES))
    display.representation(viewer, Representation.FRAMES);
if (display.supports(Representation.RAY))
    display.representation(otherViewer, Representation.RAY);
var effective = display.representation(viewer);
var ids = display.entityIds(viewer);
display.representation(viewer, Representation.PARTS);
```

同一表示的玩家共享一套虚拟实体、父变换和动作时钟。基础分组保留原 UUID 和配额。每种额外表示首次使用时占一个额外配额，最后一个选择者断开或改选时释放。配额不足会抛异常并保留原选择。`visible` 独立控制显隐，包确认和区块跟踪仍然生效。选择只对该次连接生效。

单实体帧在每个时间段的中点预烘焙，只适用于常速、闭合且帧数为整数的循环。它减少移动和姿态同步的子包，客户端仍需绘制全部几何层，姿态之间没有骨骼插值。暂停、变速和不支持的动作自动回到原分组，兼容动作恢复后再切回。近景优先选用 `PARTS`。Ray 需要 26.3 的核心着色器和双输出资源，原版发光描边不能接收它的自定义动作时钟。

### 纯采样接口

```java
var sampler = api.nativeSampler("manta").orElseThrow();
var pose = new float[10];
for (int i = 0; i < sampler.parts().size(); ++i) {
    var part = sampler.parts().get(i);
    sampler.sample(0, i, .25, pose);
    // part.itemModel() is the full item key. Copy pose if the consumer retains it.
}
```

快照可离线采样，无需创建实体或安装发包库。每个线程使用独立的结果数组，前三项是局部位移（格），接着四项为 xyzw 四元数，最后三项为 xyz 正缩放。相位范围为 0 到 1。重载后重新查询，按 `sampler.version()` 检查轨迹与部件，按 `resourceVersion()` 和 `packState` 检查玩家是否就绪。自行发包时调用方负责跟踪、权限和回收。

### 预算与边界

`native-motion.hysteresis` 默认 2 格，近远档按 26/22 格切换，外档在超过 50 格休眠、回到 48 格内唤醒。发包模式按连接分档，在玩家进入或重新接近时唤醒。Bukkit 模式按最近观察者分档，休眠后每 10 tick 复查。短动作与密集转折可以提前更新，周期短于两刻时服务端无法完整采样。默认额外限频关闭。将 `adaptive-error-mrad` 设为大于 0 且不超过 50 的值后，允许按整段动作的速度上界、缩放、几何半径和距离增大间隔，受 `max-interval` 限制。该参数控制额外限频的估算视角误差，无法保证网络延迟或低 TPS 下的最终像素误差。

模型选项 `native_group_error` 默认为 0，即严格矩阵比较。显式设为正数时以作者像素为单位，最高 0.05，按绑定包围盒八角的最大欧氏位移核验每个探针。正交且绑定时为单位缩放的骨骼支持动态正等比或非等比缩放。使用外部动画侧车的模型会报告 `animated_textures`，其原版材质时钟不受 `pause()` 控制。仍拒绝三角网格、发光材质、独立隐藏、突变、镜像、奇异矩阵和剪切。Mesh 仍为实验后端。

## 验证范围

[历史实机验证](compiler/JAVA8.md) 记录了 Purpur 26.3 的单人和双客户端、网络测量与插值采样。
这些记录只覆盖当时的构建。部署时请按实际服务端版本、传输方式和 CraftEngine 配置复测。Folia 尚未验证。
