# 机械冲压、厨锅烹饪与桌面投影

[English](../en/scene-tutorial.md) · [公开 API](plugin-api.md) · [教学时间轴](../../examples/integration/SceneLesson.java) · [示例插件](../../examples/integration/SceneExample.java)

## 在 Paper 上运行

在仓库根目录用 JDK 25 和 PowerShell 构建。示例是独立可选插件，ModelCore 本体不会注册这些命令或任务。

```powershell
.\gradlew.bat :modelcore-api:pressLessonJar :modelcore-cli:jar :modelcore-plugin:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project examples/tutorial --output build/lesson-pack
```

在隔离测试服按[部署指南](building.md)安装上一步的资源包及目录、同版 ModelCore 和 `api/build/examples/PressLesson.jar`。示例默认仅 OP 使用，另需 `modelcore.preview`。在非托管模式由服主确认客户端已加载对应包。使用 26.3 混合包、原版客户端、主线程 Paper，开启 API、预览和世界展示。构建 Java 21 示例时给 Gradle 加 `-PpaperBaseline=1.21.11`，产物位于 `api/build/paper-1.21.11/examples/`。动态菜单仍需 26.3 混合包。

| 命令 | 结果 |
| --- | --- |
| `/presslesson menu` | 私有 54 格箱子。底栏依次为重放、反向、暂停或继续、调速、旋转、缩放、跳至齿轮、跳至压头、退出。 |
| `/presslesson kitchen` | 私有厨锅教学。用 `/presslesson kitchen world` 在世界中查看同一流程 |
| `/presslesson sample fluid_level 0.5` | 固定液面为半锅。还可使用 `temperature 60`、`pressure 60` 和 `cooking_stage served` |
| `/presslesson file paired` | 播放[本地双模型场景](scene-editor.md)，另需 `presslesson.file` 和对应资源 |
| `/presslesson text` | 通过 guiComponent 发一张 90×90 的 Ray 文本图。客户端使用自己的播放时钟，不能响应暂停点。 |
| `/presslesson world` | 在脚下生成共享 Native 沙盘。用 `/presslesson 2`、`8`、`16` 切到相应分母的比例，`1` 或 `reset` 复位。用 `pause`、`resume` 和 `stop` 控制。 |
| `/presslesson check` | 以脚下方块为中心核对 7×7 石砖及其上方空气。每刻限 12 格。绿色粒子线框为缺失，红色为错误，最多同时提示 8 格。用 `stop` 退出。 |

教学箱整窗只读，包括下方背包。普通左键操作底栏，数字键、Shift、双击收集和拖动不会移动物品。每位玩家有独立队列，每轮按接收顺序处理前 32 个普通操作，超出的操作丢弃，每个会话首次超限时记一次警告。关闭按钮有独立通道，队列已满时也能关闭。它撤销本轮未执行的普通操作，在点击事件返回后关窗。Esc 走正常关窗流程。换页前已经进入队列的操作属于当前教学会话，不会传给下次打开的菜单。

时间轴先推进，再执行本轮操作并合并为一次重绘。连续旋转和缩放不占用教学时间。内置教学带有 `menu_orbit` 时使用[客户端时钟](preview-controls.md)。章节文字变化、暂停点、首尾和主动操作会触发页面更新，标题变化仍会重开。自定义文件与缺少该能力的模型使用每 4 刻一次的手动采样。在换页边界，部分点击可能没有进入菜单监听器。需要精确操作时可先暂停，再调整视角。

同一玩家新建会话会关闭旧会话。退出、换世界、资源版本变化和插件停用均清理。检查按方块变化入队，每 100 刻再核对一遍，不强制加载区块。没有人使用时停止定时任务。示例不放置方块、不执行 NBT 数据或真实配方。世界展示由现有追踪距离和客户端实体剔除决定，远处小尺寸可能不可见。模型的每个逻辑格为 4 作者像素，世界 1:1 展示倍率为 4。仅整格、1:1 的检查模式读取世界，缩放只改变展示。

## 给部件加说明

在世界里执行 `/presslesson world press --offset -7 1 -1.25 压头将原料压成锭`。`--offset` 可省略，三个数是相对骨骼枢轴的局部偏移，单位为作者像素，每轴限 ±128。示例把文字移到模型自带的金色指示箭头上方。说明和向下箭头会跟随 `press` 的世界坐标，只有发起者能看到文字。厨锅可用 `/presslesson kitchen world pressure 压力表`。`pause`、缩放和 `stop` 仍然可用。省略挂点与说明时不会创建文字实体。

[PartLabel.java](../../examples/integration/PartLabel.java) 只依赖公开 API 和 Paper。开启骨骼挂点模块，在 Native 资源的 `runtime_bones` 或 `runtime_locators` 导出目标。用 `rig.point(name)` 解析一次，把结果和文字组件交给 `PartLabel`。在主线程更新姿态或比例后调用 `update()`，结束时调用 `close()`。插件为每条可见说明创建一个不存盘的原版 `TextDisplay`，没有独立定时器。位置跟随逻辑挂点，文字不穿墙，背面可能被遮挡。示例命令接受 1–96 个普通字符。

在箱子里试 `/presslesson file paired`。右侧箭头指向输出轮，暂停时标题同时保留部件名与观察提示。长文会缩短，悬停在绿色染料上可阅读完整说明。`annotate` 指定节点、挂点和双语文字。`text` 或 `wait_for_input` 提供当前步骤。隐藏的节点及其子节点不显示说明。标题变更仍会换页。`SceneAnnotation.layout` 提供近似屏幕布局和引线端点，示例没有把任意字体绘制在模型表面。

## 时间轴、相机和复用

```java
var score = new SceneTimeline.Builder().step("guide:begin")
    .parallel(a -> a.tween("guide:y", -5, 0, 20, 0),
              b -> b.delay(10).set("guide:visible", 1))
    .delay(140).await().tween("guide:yaw", 0, 360, 40, 0).build();
try (var session = score.play(1000, false)) {
    session.rate(1010, 0.5);
    var state = session.advance(1030);
    session.seek(1030, "guide:begin");
}
```

`SceneTimeline` 复用 Drivers，输入是递增的服务器 tick，默认每秒 20 个场景 tick。属性以高优先级、较晚起点、较晚声明依次决胜，赢家保持最后值。跳转直接读取最近纯状态检查点，支持反转和循环。暂停点由各玩家独立释放。无副作用回调。关闭会话取消后续提交，调用方另行关闭所持展示。无观察者时由 `audience` 指定继续计时或冻结。

`ModelScene` 按命名空间键建立不可变定义，实例通过 `observe` 接收按帧合并的更新，关闭观察句柄即退出。根以方块为单位，局部围绕原点先统一缩放再做四元数旋转和平移。可通过 `Pose.anchor` 桥接现有 BonePoint 的世界变换。父节点只影响本子树，每个独立 Native 展示仍需一次 transform。共享采样键包含资源版本、动作、相位和全部输入，不确定性状态、弹簧或玩家输入请禁用共享。投影相机支持正交绕转、缩放、平移和按直径适配。转换为箱子相机时仍拒绝平移。自定义菜单可用[具名视口](menu-preview.md)设置主图位置、偏移和组件聚焦。

教学包以 10 秒动画预编译。0 刻升起地基，20 刻出现黄色输入轴，60 刻齿轮以 +32 和 −16 RPM 旋转，100 刻物料切换、压头和箭头一起往复，160 刻等玩家继续，随后环绕并复位。黄色为作者材质。Native 首个动作使用单位缩放绑定，未装入的部件缩至 6%，近看可能有残点。无动态能力时退至缩略图。实例可独立调整菜单，世界沙盘则由操作者统一控制。

从压头正面观察，初始偏航 157.5°、俯仰 20°、缩放 1.05，重播会恢复这一机位。跟踪橙色输入轮的**粉红齿**和青色输出轮的**黄绿齿**。正播时画面左轮顺时针、右轮逆时针，反播时方向对调。忽略重复齿纹，低刷新率下它们可能显得倒转。压头可能短暂挡住标记，可旋转或暂停观察。更新示例时请同时重建教学包和目录，让客户端重新加载资源。

## 厨锅与参数

[冲压](../../examples/tutorial/scenes/press.json)和[烹饪](../../examples/tutorial/scenes/kitchen.json)都是 200 刻教学。厨锅展示投料、注液、升温和表针变化。第 160 刻停住，按绿色染料继续到出锅和全景。演示不会修改玩家物品或消耗材料。`sample` 单独查看 `fluid_level` 0–1、`temperature` 20–100 °C、`pressure` 0–120 kPa 或 `cooking_stage` 的 `raw`、`hot`、`served`。越界值会被拒绝。

直接复用原版纹理搭建静态墙体时，参阅[方块结构](block-structures.md)。下方命令会重新生成教学资产，请仅在工程副本运行，保留自己的改模文件。

## 结构与验证

[Foundation.java](../../examples/tutorial/Foundation.java) 用 Java 生成平台，或以第二参数读取原版单调色板结构 NBT。用项目自有单行贴图图集，无需客户端资源文件。仅完整立方体与有限朝向，保留透明和跨运动组、选择分区的面。未知块记录位置并降级为 0 号图块。未支持流体、复杂形状或方块实体。上限为解压 8 MiB、深度 32、100 万元素、体积 65,536 格。以下命令重新生成示例，Python 需 Pillow。

```powershell
java -cp api/build/libs/ModelCore-API.jar examples/tutorial/Foundation.java build/lesson-floor.json
python examples/tutorial/generate.py build/lesson-floor.json
.\gradlew.bat :modelcore-api:test --tests "lab.modelcore.api.Scene*Test" --tests "example.SceneLessonInputTest"
```

`StructureProjection` 支持指定原点、四分之一圈旋转、X 镜像、facing 与 axis 变换、忽略特定属性和显式必空位置。快照读取器对未加载区域返回空，结果为未知。复杂 multipart 状态需适配器。示例仅检查方块类型和空气。

初次离线验证中，14 项定向测试通过。16³ 实心体由 24,576 面降至 1,536 个外表面，预热后 3 次编译耗时 2.01–4.94 ms，缓存读取 0.3–4 µs。教学包首次构建 77,852 字节。1、100、1,000 个逻辑节点各自只解析 1 份齿轮，每轮 100 次静止提交均为 0 更新。移动父节点后，每轮 200 次、3 轮的 1,000 节点 P50 为 76.2–112.1 µs，P95 为 119.6–185.6 µs，P99 为 192.5–303.3 µs，最大 4.0112 ms，当前线程分配约 272–288 KB/次。计入场景计算与模拟接收器，未包含真实发包、客户端帧率或实服双玩家操作。未增加两级 BVH。
