# 骨骼重定向、视觉约束和独立驾驶示例

[English](../en/scene-motion.md) · [插件 API](plugin-api.md) · [骨骼控制](runtime.md) · [观察者与弹簧](runtime-extensions.md)

以下功能面向 API 2 修订 5。所有操作由调用方主动启用。运行时需要开启 `modules.api`、`modules.world-displays` 和 `modules.bone-points`。独立视角需要 Paper 发包传输和 `modules.viewer-appearance`。修改展示和观察者外观请使用持有线程。后台仅可读资源快照，每个线程独立持有采样游标。

## SC-14　显式语义重定向原型

[两个示例骨架](../../examples/retargeting/blueprints/rigs/)包含 `walker` 和 `longstride`。后者腿长为前者的 1.5 倍，采用不同的骨骼名和手臂绑定角。使用工程 `examples/retargeting` 单独构建，部署后用 `placeNative` 创建 `longstride`。以下片段中 `api` 是 `ModelCoreService`，`target` 是此展示，需导入 `lab.modelcore.api.*` 和 `java.util.Map`。

```java
var source = api.nativeSampler("walker").orElseThrow();
var dest = api.nativeSampler("longstride").orElseThrow();
var bind = new Retargeting.Reference(0, 0);
var map = Map.of(
    "shoulder", Retargeting.Joint.rotation("arm_l", "Left"),
    "root", new Retargeting.Joint("hips", "Pelvis", true, false, true,
        1.5, false, new BoneOverride.Rotation(0, 0, 0, 1)));
var plan = new Retargeting.Cache().bind(source, bind, dest, bind, map);
if (plan.status() == Retargeting.Status.UNAVAILABLE)
    throw new IllegalArgumentException(plan.issues().toString());
var cursor = plan.cursor();
target.setBoneOverrides(cursor.sample(2, 0.5));
// 结束时，只释放本调用方独占的节点
target.clearBoneOverride("Left");
target.clearBoneOverride("Pelvis");
```

- 参考姿态由物理动作编号和相位明确给出。通道选择独立，旋转映射先移除源参考旋转，再以 `axes` 对变化量做坐标变换，最后乘目标参考旋转。平移以源参考位置为零，变换方向后乘 `lengthRatio`，输出到目标原点的局部位移。适用于根位移，不会自行修正脚底接触或复制缩放。
- 镜像选项反射源局部 X，左右互换由映射指定。缺失可选项时检查 `PARTIAL` 和 `issues()`。目标必须可写。缺失必需项、重复输出或无可用绑定时检查 `UNAVAILABLE`。目标未映射的附加骨骼继续原有动作。
- `Cache` 由调用插件持有，按两个资源版本、参考相位和语义映射缓存至多 32 份计划，停用时可调用 `clear()`。资源重载后重新查找模型和创建游标。示例用固定相位，实际播放直接复用驱动器或同步组提供的相位。离线采样不会派发玩法事件。

## SC-15　视觉约束

```java
var clamps = BoneConstraints.of(
    new BoneConstraints.LookAt("Face", 1, 0, 2),
    new BoneConstraints.Copy("Right", "Face"),
    new BoneConstraints.Limit("Face", BoneSpring.Axes.all(-25), BoneSpring.Axes.all(25)));
target.constraints(clamps);
var privateLook = ViewerAppearance.pose(BoneConstraints.of(
    new BoneConstraints.LookAt("Face", -1, 0, 2)));
try (var handle = target.appearance(owner, viewer, 10, privateLook)) {
    // 验证一次姿态。长期使用时保存句柄，展示结束再关闭。
    var pose = target.bonePose(viewer, "Face");
}
target.constraints(BoneConstraints.NONE);
```

控制器先求值动作、Molang 和混合，再叠加手工覆盖，然后计算约束，最后应用弹簧。挂点、显示和附着物共用最终姿态。启用约束时使用 Native PARTS。菜单没有运行时骨骼约束，回报 `no_native_constraints`。

- 注视使用父坐标系中的方向向量，使局部 +Z 指向目标。方向为零时沿用当前旋转。复制读取来源约束完成后的局部旋转。每个目标最多一个旋转写入和一条限位，按复制依赖排序，循环和冲突在替换旧配方前拒绝。限位以 ZYX 欧拉角计算，单位度。最小值大于最大值表示跨 ±180°。
- 观察者配方按外观层优先级整体覆盖，关闭句柄即恢复当前基础状态。每种不同配方可分配一个显示镜像，受现有配额限制。频繁变化的独立目标会引起额外显示切换。关闭骨骼挂点模块会清除约束和包含约束的外观层。
- `TwoBone` 是二维双骨 IK 原型。两节在绑定姿态沿局部 +X，第二节是直属子骨，目标相对肩点位于父 XY 平面。不可达时投影至最近可达距离，长度必须为正。例如 `new BoneConstraints.TwoBone("upper", "lower", 3, 4, 3, 4, false)`。
- `Suspension` 是有界临界阻尼位移，单位为作者像素。输入同线程地面采样差和秒数，传送或间隔超过 0.25 秒时重置。它仅改变展示。

## SC-16　独立 Paper 插件

[独立示例工程](../../examples/trail-rover-plugin/)只依赖公开 API JAR 和 Paper 26.3。驾驶、座位、碰撞和灯束均在示例内。默认工程已包含[林野越野车](../../blueprints/wayfarers/trail_rover.bbmodel)和[导出配置](../../blueprints/wayfarers/trail_rover.ui.json)。菜单使用 `trail_rover`，驾驶使用 `trail_rover.native`。在仓库根目录使用 JDK 25 执行以下命令，输出目录应为空或尚未创建。

```powershell
.\gradlew.bat :modelcore-api:jar :modelcore-plugin:jar :modelcore-cli:jar
.\gradlew.bat -p examples/trail-rover-plugin test jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project . --output build/my-trail-pack
```

将 `examples/trail-rover-plugin/build/libs/TrailRover.jar`（[源码](../../examples/trail-rover-plugin/src/main/java/example/rover/RoverPlugin.java)） 与同版 `ModelCore.jar` 安装到独立 Paper 测试服，按[资源部署](configuration.md)加载整套产物并让客户端确认。手动资源包需自行核对版本。插件按需运行，仅有活动车辆时创建每刻任务。权限 `trailrover.drive` 默认仅 OP 具备。

1. 在已加载的平整开阔场地执行 `/rover spawn`，车辆出现在前方四格。走近空驾驶座六格内执行 `/rover ride`。W/S 前进与倒车，A/D 转向，空格刹车，Shift 或 `/rover exit` 下车。`/rover stop` 停车，松开前后键再起步。
2. `/rover door` 切换左门，`/rover wheels` 切换原轮与 1.08 倍轮径，`/rover lights` 切换原车前灯位置的粒子灯束。原车灯与车身共用骨骼，原发光贴图亮度不变，灯束不修改世界光照。`/rover preview door|wheel|cabin|all` 使用独立的菜单描边，需要 `modules.preview`、预览权限和对应 Ray 包。
3. 观察者在车辆附近确认操作同步，穿过已加载区块边界，再测试下车、断线、切换世界和 `/rover remove`。每个拥有者限一辆车，单驾驶座，变化或销毁资源时检查旧座位和展示清理。驾驶插件使用 Paper API 的 `getCurrentInput()` 与保留乘客的同世界传送，不支持 Folia。26.3 的显式 `RETAIN_PASSENGERS` 标志有弃用警告。

**越野车预览整窗只读。** 打开 `/rover preview` 后，顶部预览箱和下方玩家背包都不能移动物品。数字键交换、双击收集、Shift 转入和拖动都会被取消。按 Esc 关闭预览后再整理背包。

方向盘和前轮来自原车 `wheel_left` / `wheel_right`，开门来自 `door_left`。以实际接受的位移和 8.8 像素基准半径计算滚动，座位在 `seat_driver` 下方 2 个模型像素，车身使用 2 刻移动插值，以减轻高速转向时座背穿入视野的问题。灯束跟随 `front_clip` 的世界变换，每 4 刻向前发出一组持续 4 刻的短粒子。建议原版客户端从 FOV 70、低头约 10° 开始观察仪表，手臂和骑乘 HUD 仍可能遮挡下沿。每步车体最多 180 个方块检查，外加四个轮位的支撑核验与四个悬挂读数，未加载区块禁止通过。示例只用于平整测试跑道，离散占用估算不包含实体碰撞、陡坡物理或精确车体扫掠。

## 验证记录

```powershell
.\gradlew.bat :modelcore-plugin:test --tests "*RuntimePipelineTest.retargetsTwoRigs*" --tests "*RuntimePipelineTest.nativeConstraints*"
$env:MODELCORE_TRAIL_PACK = "build/my-trail-pack"
.\gradlew.bat :modelcore-plugin:test --tests "*RuntimePipelineTest.realTrailRover*"
```

三套动作各 9 个相位。同骨架手、头、脚节点矩阵的最大绝对误差与不同腿长的脚部相对参考位移误差均小于 0.00001。后者按 1.5 倍缩放比较，不代表自然接地。约束测试使用两个模拟连接，包含私有注视、撤销、循环、越界、极端时间步长和模块清理。真实车模通过 16 个 Native 部件的集成验证，观察者甲单独看门，乙单独看左前轮，各有 1 个非零尺寸部件，仍各持有 16 个虚拟部件。解除后恢复。独立工程的 3 项测试验证转向、制动、堵转、倒车和长时间滚动。实际双客户端驾驶、跨区、真实座位与灯束观感未验证。
