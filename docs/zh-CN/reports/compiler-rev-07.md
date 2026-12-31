# 编译器第 7 轮（java-7）· Native 动画、光影与资源包重载

[English](../../en/reports/compiler-rev-07.md) · [文档目录](../README.md) · [上一轮](compiler-rev-06.md) · [下一轮](compiler-rev-08.md)

在 26.3 客户端使用纯 Native 资源包时，8 个受测光影包都能显示灯笼和星潮鳐的动作。Bliss 的透明条和 Solas 的实体阴影需要单独调整。第 7 轮重载相同内容仍会使分组展示失效，后续修正见[第 8 轮](compiler-rev-08.md)。

本次测试使用编译器 `2.0.0-java-7`，运行环境为 JDK 25.0.3。基线是本地 `9490503849949ac4e40c27d707f92324c43d350e` 的 java-5。保留 V5 数据纹理、生产 GLSL、六个 Gradle 模块和 Python 参考工具。

[当前构建指南](../building.md) · [Java 与 Python 差分](../../compiler/equivalence-java6.json) · [JFR 与 44 像素定位](compiler-rev-06.md) · [三轮基准](../../compiler/benchmark-java7.json) · [外部语料](../../compiler/corpus-java7.json) · [服务器记录](../../compiler/purpur-java7.json) · [光影包与帧摘要](../../compiler/iris-native.json)

## 8 个光影包的默认表现

纯 Native 包只使用原版物品和贴图。客户端为 Minecraft 26.3、Iris 1.11.7、Sodium 0.9.2、OpenGL、RTX 5070 Laptop GPU。使用已有的 Complementary Reimagined 和 7 个从 Modrinth 获取并核对 SHA-512 的光影包。没有向第三方包注入 GLSL。8 个包均在加载时和拍摄前返回目标文件名、`selected=true`、`fallback=false`。

| 光影包 | 灯笼和星潮鳐的动作 | 默认实体投影 | 默认透明条 |
|---|---|---|---|
| Complementary Reimagined r5.10 | 可见 | 可见 | 可辨 |
| BSL 10.1.10 | 可见 | 可见 | 可辨 |
| Complementary Unbound r5.10.1 | 可见 | 可见 | 可辨 |
| Photon 1.4 | 可见 | 可见 | 可辨 |
| Bliss 2.1.2 | 可见 | 可见 | 天空前缺失，地面前分级不明显 |
| Sildur’s Vibrant 2.03 Extreme | 可见 | 可见 | 可辨 |
| MakeUp UltraFast 9.6b | 可见 | 可见 | 可辨 |
| Solas 3.10 | 可见 | 未观察到 | 可辨 |

![8 个光影包在同一机位的 25% 与 75% 姿态](../../compiler/iris-native.jpg)

在独立测试配置中只改变一个开关后重载同一光影包，再次拍摄有模型和无模型的场景。

- **Bliss** 的 `shaders/lib/settings.glsl` 第 688 行默认注释掉 `TRANSLUCENT_ENTITIES`。打开后天空前能看到测试条。输入 alpha 为 0、64、128、255。对天空前四个 12×12 色块，有无模型两帧的平均绝对 RGB 差由 2.5、2.3、2.3、2.1 变为 2.9、32.2、34.4、43.1。没有验证颜色线性或多层透明排序。
- **Solas** 的 `shaders/lib/common.glsl` 第 10 行默认关闭 `SHADOW_ENTITIES`，`shaders/shaders.properties` 第 120 行起禁用实体投影。打开后地面出现两个模型的影子。实拍中云影、远处生物、时域滤波也会改变像素，判断投影时同时检查了轮廓和去掉模型后的画面。

![左列默认，右列开启对应的光影选项](../../compiler/iris-options.jpg)

固定 1280×820 机位，每包截取两个暂停相位和一个循环播放相位，另做有无模型对照。默认配置共 40 帧，两项开关复测 4 帧。每轮请求使用新文件名，校验写入时间和 PNG 完整性。记录中 a、b、c 分别代表 25%、75% 和循环播放。图中只做了裁剪、缩放和标注。旧批次复用同名截图的问题已排除。

日志仍有个别光影包的生物群系变量和方块映射警告。没有覆盖所有相位、光照和显卡，未验证 Ray 或 Mesh 在第三方程序替换下的显示。

## 复现 Native 资源包和估算更新次数

第 7 轮使用下列命令。先准备独立项目，把仓库的 [`examples/manta.bbmodel`](../../../tests/fixtures/v3/examples/manta.bbmodel)、[`examples/lantern.bbmodel`](../../../tests/fixtures/v3/examples/lantern.bbmodel) 按原路径放入项目，再将以下数组写入该项目的 `pack/gallery.json`。当时仓库的默认项目使用 Ray。从仓库根目录运行命令，将 `PROJECT` 换成独立项目路径，使用空的输出目录和新的 ZIP 文件名。

```json
[
  {"file":"examples/lantern.bbmodel","id":"lantern","name":"Lantern","backend":"native","native_motion":true,"animation":"idle"},
  {"file":"examples/manta.bbmodel","id":"manta","name":"Manta","backend":"native","native_motion":true,"animation":"idle"}
]
```

```sh
java -jar cli/build/libs/ModelCore-CLI.jar build --project PROJECT --output build/native-server --jobs 2
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/native-server
java -jar cli/build/libs/ModelCore-CLI.jar native --project PROJECT --output build/native-client.zip
```

`build` 生成插件所需的报告、目录、模块、完整包和回执。插件内置转换器也可直接读取上述项目。完整包包含 ModelCore 的核心着色器。需要完全不带核心着色器的客户端资源时，用同一组输入的 `native` 命令生成独立 ZIP，交给外部资源包管理器，在成功加载对应版本后确认。独立 ZIP 不含服务端轨迹，不可直接覆盖完整目录中的 ZIP 或沿用完整包的 HTTP 摘要。实测另加了一个 16×16 四档 alpha 测试模型，因此下文体积和实体数包括这个测试项。

通过 `/modelcore catalog info manta` 查看能力和更新估算，`/modelcore world place manta idle` 在世界预览。插件调用方可使用 [服务 API](../plugin-api.md) 的 `modelsWith("vanilla_world")` 和 `nativeMotion(id)` 选择模型。带分组的模型经 `placeNative` 放置，保存返回的 `NativeDisplay` 实例，以便暂停、恢复、切换动作、缩放、按玩家隐藏和回收。

| 模型 | 立方体 | 实体 / 活动实体 | `idle` 采样点 | 距离 ≤24 格时更新/秒 | 24–48 格时更新/秒 |
|---|---:|---:|---:|---:|---:|
| lantern | 38 | 3 / 2 | 113 | 20 | 10 |
| manta | 34 | 10 / 10 | 113 | 100 | 50 |
| alpha | 1 | 1 / 0 | 静态 | 0 | 0 |

按最近的可见、资源就绪观察者决定整组更新速率，默认每 2 或 4 tick 更新一次。无观察者或都超过 48 格时暂停写入，逻辑时钟继续走。恢复或跨周期时直接对齐姿态。

按 20 TPS、每个活动实体每次一次元数据更新估算，两个模型近距离合计每秒 120 次，远档 60 次。同场多个接收者按实际跟踪人数估算投递量。表中未计生成、装备、移除、合包和网络字节。每模型导出最多 64 个组，插件默认 Native 总上限 256，另受所有者和全局实体配额限制。

`NativeMotion` 跨动作比较相对首个可见姿态的变换，按可见性和矩阵差异拆组。检查点容差 1e-7。`NativeRig` 使用 40 Hz 基本网格并并入关键点，每模型二进制数据上限 1 MiB。导出拒绝网格、翻页、发光、骨骼隐藏、阶跃、镜像、退化、剪切及非刚体变换。分组探测、导出采样和客户端低频插值是三个不同阶段。较快运动会受到低频更新和客户端插值影响，Ray 的误差界不适用于 Native 客户端中间帧。

### 鳍片分离的原因

26.3 客户端 `net/minecraft/client/renderer/entity/DisplayRenderer.java` 第 82、190–191 行先应用实体变换，再将物品绕 Y 轴旋转 π。`renderer/item/ItemStackRenderState.java` 第 221、243–245 行应用物品变换，`resources/model/cuboid/ItemTransform.java` 第 22 行在 `NONE` 上下文平移 −0.5。`Product.create` 已在物品端安排了对应的 Y 轴半转。绑定几何的局部坐标以 `world.origin` 为基准。若再绕各组中心修正平移，旋转时鳍片会与身体错开。

本轮改用 `relative = pose × inverse(bind)`，平移为 `(relative(origin) − origin) × world.scale / 16`。移除了试验性的分组中心字段，独立的服务端轨迹报告版本为 2，缓存键包含该版本。旧试验报告需要重建。Ray 的 V5 协议保持原样。

`NativeRigTest` 对两个模型、非零原点、1.25 倍缩放和五个相位逐一回放每个立方体的八个角点，允许 2e-6 格误差。`CacheTest` 校验分组物品 JSON 和绑定几何、材质与变换的一致性，逐项比对纯原版 ZIP 和完整 ZIP，并比较冷热构建全部文件。

## 单人 Purpur 服务器上的编译和热重载

仅绑定回环地址。Purpur 26.3-2660，JDK 25，`-Xms512m -Xmx1600m -XX:ActiveProcessorCount=4`，2 个编译线程、512 MiB 估算预算。独立调用方插件放置两个分组模型和透明条。纯 Native 客户端包为 42,529 B。另两次 HTTP 测试让客户端直接接收 82,776 B 的完整包，未预装纯 Native ZIP。使用两个新的服务端缓存目录。

| 观察 | 首次会话 | 更换贴图的会话 |
|---|---:|---:|
| 空缓存 convert 到提交 | 1.065 s | 0.907 s |
| 同输入 reload 到提交 | 0.306 s | 0.304 s |
| 转换前 5 秒平均 / 最大 MSPT | 3.4 / 15.0 | 2.1 / 7.8 |
| 转换后 5 秒平均 / 最大 MSPT | 3.7 / 33.3 | 2.1 / 16.1 |
| 同输入重载后 5 秒平均 / 最大 MSPT | 3.7 / 33.3 | 1.9 / 16.1 |
| 整个进程 GC 暂停总计 / 最大值 | 632.396 / 85.444 ms | 315.636 / 37.306 ms |

命令计时包含回环测试脚本轮询。MSPT 窗口重叠，转前最近一分钟最高值已达 635.2 和 468.1 ms。GC 包含启动和玩家加入，无法归因于单一插件。数据不代表多人环境的延迟上界。

首次会话中，服务器只收到一次 HTTP GET。同输入转换和重载后客户端均保持 `LOADED`。第二次会话又将外部 PNG 改色再还原，包大小始终相同，内容摘要依次为 A、B、A。共收到 3 次 GET 和 3 次 `SUCCESSFULLY_LOADED`。最终 5 个文件与 CLI 冷构建逐字节一致。[记录](../../compiler/purpur-java7.json) 中 MSPT 每行依次为 5 秒、10 秒、1 分钟的平均/最小/最大值。

单客户端实测暂停、恢复、缩放、按玩家隐藏、距离切换、单部件删除及调用方禁用。隐藏或远离时抽查的实体变换保持不变。删除 Manta 的一个部件后其余 9 个也已移除。重载后两组退役，单实体 alpha 仍保留。禁用调用方后 14 个实体全部回收。相同包跳过投递，第 7 轮的重载仍会清理分组句柄，调用方需要重新放置。未对上游 Paper、多人长期运行、真实公网带宽或 Folia 做验证。

## 同机编译比较

默认 3 个 Ray 模型和 2 套时装，独立进程，空缓存后复用一次，共三轮。基线与参数见 [java-6 记录](compiler-rev-06.md)，本表使用 [本轮原始记录](../../compiler/benchmark-java7.json)。各项为中位数，工作集来自 Windows 进程采样。预算为估算的活跃分配，不提供 JVM 硬隔离。

| 路径 | 内部 ms | 墙钟 ms | 进程峰值 MiB | GC 暂停次数 / 总 ms | Ray PNG / 时装 PNG / 完整包 B |
|---|---:|---:|---:|---:|---:|
| java-5 冷 | 1254 | 1559 | 139.34 | 3 / 23.922 | 12892 / 23553 / 79237 |
| java-7 冷 | 1275 | 1612 | 134.98 | 3 / 22.005 | 12824 / 22171 / 78233 |
| java-5 命中 | 1094 | 1562 | 134.18 | 3 / 18.108 | 同 java-5 冷 |
| java-7 命中 | 467 | 713 | 105.14 | 0 / 0 | 同 java-7 冷 |
| Python | — | 2596 | 90.80 | — | 18652 / 38036 / 100264 |

内部命中耗时减少 57.3%，冷构建增加 21 ms。java-7 三轮中最高工作集为冷 137.40 MiB、热 105.99 MiB。三轮均校验冷热文件一致。PNG 压缩收益不直接等同于显存节省。JFR 分配栈对照来自 java-6 阶段，本轮未重新录制。

## 回归结果与复算

- 本地 `gradlew check --rerun-tasks --continue --no-daemon` 重跑 28 个任务。10 个独立 main 和 32 个 JUnit 用例全部通过，无跳过。包括 4 个制品、缓存恢复、取消、Native 轨迹回放、分组 ZIP、半透明材质缓存失效和 API。CI 增加了独立 API 与插件新增类的校验，远程 GitHub Actions 尚未执行。
- Python 测试 257 项通过，无跳过。CLI build/check 和 Composer standalone 通过，ShaderC 验证 21 个管线变体 × 2 种设备宏。独立 CPU 与 GPU 差分 JSON 与 [java-6 记录](../../compiler/equivalence-java6.json) 逐字节相同。15 帧离屏差异由基线 44 像素降为 0，默认姿态容差仍为 0.05。程序化运动候选频率、BLAS 排序和量化边界修正的逐步结果见 [详细分析](compiler-rev-06.md)。相对未量化的源几何仍有 46、5、3 条颜色或发光差异，其中 courier 还有 3 条深度超差。有限样本不能证明连续时间全等。
- [18 个外部模型复测](../../compiler/corpus-java7.json) 核对了输入摘要、原有成功项、几何数量和姿态检查。Blockbench 2/4 成功，PNG 71,191 B，成功项编译中位 1,377 ms，最高工作集 129.10 MiB，最大姿态误差 0.049997 以内。GeckoLib 12/14 成功，PNG 179,729 B，编译中位 1,060 ms，最高工作集 136.39 MiB，最大误差 0.049818 以内。与 Python 回归并行执行，各模型只跑一轮。`blue_wizard` 需预烘焙 IK，`knight` 缺 `degrees`，`gecko_habitat` 范围反向，`bike` 缺 `query.yaw_speed`。未对全部外模做独立逐帧实机对照。
- 复现命令沿用[第 6 轮的回归入口](compiler-rev-06.md#reproduce)。外模校验改用 `--expect docs/compiler/corpus-java7.json`。第三方模型、客户端和光影 ZIP 均未随项目分发。
