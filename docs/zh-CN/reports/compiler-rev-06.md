# 编译器第 6 轮（java-6）· 离屏像素差异、JFR 与外部模型

[English](../../en/reports/compiler-rev-06.md) · [文档目录](../README.md) · [构建与测试](../building.md)

在同一组 15 帧离屏图像中，Java 与 Python 资源包的差异从第 5 轮的 44 个像素降到 0。对照未量化的源几何仍有偏差。外部模型通过数从 10/18 增至 14/18。

本次测试以本地 `main` 的 `9490503849949ac4e40c27d707f92324c43d350e` 为基线。`java-5` 和 `java-6` 是编译器迭代号，二者均使用 JDK 25。基线 CLI 的 SHA-256 为 `f0774bae9c8733e3bd3e5cae85c0fade280caa276d4e6e0ea0eb0a627b22bd5d`。当时的生产编译器使用 Java，沿用 V5 数据格式、原有 GLSL 和六模块 Gradle 工程。

[逐轮性能记录](../../compiler/benchmark-java6.json) · [JFR 摘要](../../compiler/jfr-java6.json) · [44 个差异像素](../../compiler/gpu-java5.json) · [解码和离屏结果](../../compiler/equivalence-java6.json)

[外部样本基线](../../compiler/corpus-java5.json) · [外部样本本轮结果](../../compiler/corpus-java6.json)

## 生成体积与姿态

沿用默认的 3 个 Ray 模型和 2 套时装。PNG 大小按 ZIP 条目解压后的字节数计算。姿态数指编码后实际存储的数量，相同轨迹或端点复用时只计一次。最大误差取编译报告中检查到的最大坐标偏移，单位为 V5 数据单位。

| 模型 | java-5 PNG / 姿态数 | java-6 PNG / 姿态数 | Python PNG | java-6 最大误差 |
|---|---:|---:|---:|---:|
| courier | 3,298 / 238 | 3,632 / 259 | 5,184 | 0.04021164 |
| manta | 6,298 / 310 | 6,037 / 260 | 8,493 | 0.04935821 |
| lantern | 3,296 / 52 | 3,155 / 42 | 4,975 | 0.01447530 |
| Ray 合计 | 12,892 | 12,824 | 18,652 | |
| 两张时装合计 | 23,553 | 22,171 | 38,036 | |
| 完整 ZIP | 79,237 | 78,233 | 100,264 | |
| 模块 ZIP | 88,854 | 87,850 | 109,611 | |

courier 的部分程序化运动窗口由 8 段增到 12 段，文件增大 334 字节。manta 和 lantern 通过共享轨迹和相同端点减少存储。PNG 采用无损压缩。三张数据纹理解码矩形分别为 64×34、64×72、64×75，总像素数仍是 11,584。PNG 字节节省不能直接折算为 GPU 显存收益。

## 逐个定位 44 个不同像素

`tools/java_equivalence.py` 使用两个包各自的 GUI 文字着色器在桌面 OpenGL 上渲染 480×270 的图像。每个模型和时装分别取 0、0.58、1.73 秒。若像素不同，仅在临时展开的着色器副本中增加探针，记录首层图元、命中面、深度、UV 单元与小数、alpha，反转同深度图元优先级，并读回光线起点和方向，对解码几何暴力求交。生产着色器未改动。

基线 44 个像素中，32 个反转优先级后改变命中，归为共面或近等深候选。另有 6 个表面变化、4 个轮廓单侧命中和 2 个 UV 单元变化。后两例同时涉及相邻图元，无法把原因单独归给 UV 量化。没有发现由透明混合单独导致的差异。各自的 GPU 和暴力求交在命中与否上一致，命中深度偏差均小于 0.03。没有发现独立的 BLAS 漏交证据。

| 同一场景逐步应用修改 | 与 Python 不同的像素总数 | 观察 |
|---|---:|---|
| java-5 | 44 | 逐像素分类见上文 |
| 程序化轨迹候选频率对齐 Python，保留密集验证 | 33 | 剩余均对等深优先级敏感 |
| BLAS 使用稳定的表面积代价扫描排序，深层保留中位数约束 | 1 | courier 在 0 秒的 (307,125)，双方暴力深度均约 165.963539 |
| 对齐 BLAS 量化余量，并向外取整根边界 | 0 | 15 帧最大通道差为 0 |

旋转盒的余量为 0.006 加 0.0002 倍的半尺寸向量长度，先补足最小编码厚度。调整排序和边界会改变近等深时的遍历和选择。表中数字是逐步构建的结果，相邻两行的差值不足以确定每种原因各自造成了多少差异。TLAS 仍使用中位数构建。Ray 每帧的差异门槛仍为 0.02%，时装为零。

CPU 差分独立检查协议头、姿态、可见性、包围盒、图元角点、光线命中、颜色、发光、混合及法线。默认姿态容差 0.05，源几何角点比较额外允许 0.02 的几何量化偏移。在采样射线中，两份编码共同命中 3,409 条，没有单侧命中或颜色差异，最大深度差约 5.52×10⁻¹²。时装共 88 帧，解码图集逐像素相同。

与未量化的源几何比较时，courier、manta 和 lantern 分别有 46、5、3 条颜色或发光差异。courier 的 3 条深度超差在 Python 也存在，均切换了命中图元。manta 最大角点误差 0.050895 包含几何量化，独立解码的姿态误差为 0.049359 以内。离屏结果限于上述视角、时刻和驱动，不能外推到所有游戏画面。

## 构建性能、预算与缓存

Windows 11，JDK 25.0.3，`-Xms64m -Xmx512m -Xlog:gc`，2 个工作线程。每轮分别使用全新进程和空缓存，再用相同缓存输出到另一目录。每项取 3 轮中位数。进程耗时包含启动和退出，内部计时来自 CLI 的 `elapsedMs`。峰值工作集由 psutil 读取 JVM 进程的 Windows `peak_wset`，包括堆外开销。GC 暂停按进程日志累加，未测并发 GC 的 CPU 时间。

| 模式 | 内部构建 ms | 进程耗时 ms | 峰值工作集 MiB | GC 暂停次数 | 累计暂停 ms |
|---|---:|---:|---:|---:|---:|
| java-5 冷 | 1,006 | 1,239 | 136.29 | 3 | 13.658 |
| java-6 冷 | 1,030 | 1,174 | 131.56 | 3 | 14.461 |
| java-5 命中 | 748 | 911 | 134.39 | 3 | 9.110 |
| java-6 命中 | 287 | 458 | 103.85 | 0 | 0 |
| Python 参考 | — | 1,537 | 47.36 | — | — |

冷构建内部耗时增加 24 ms，GC 暂停增加 0.803 ms。进程耗时减少 65 ms，三轮波动大，不能据此断言冷构建普遍加速。命中内部耗时比 java-5 下降 61.6%。本轮冷构建三轮最高工作集为 131.98 MiB，命中最高 105.63 MiB。Python 读取本地客户端资产，依赖和并发策略与 Java 不同。

另用 Java Flight Recorder（JFR）的 `profile` 配置录制 3 轮冷构建和 3 轮热构建，保持相同堆和并发设置。旧版执行采样集中于 `MotionTable.frame`，涉及反复计算角点。新版复用角点、矩阵和四元数暂存，静态组减少重复遍历。新版冷构建仍能看到 `MotionTable.frame` 和 `MotionTable.measure`。三轮中位数如下。

| JFR 分配采样权重（字节） | java-5 冷 | java-6 冷 | java-5 命中 | java-6 命中 |
|---|---:|---:|---:|---:|
| 全部采样 | 133,018,600 | 125,131,384 | 119,787,120 | 39,231,336 |
| 栈含 `Animation.sample` 或 `apply` | 8,499,512 | 3,524,816 | 0 | 0 |
| 栈含 `Token.read` | 22,476,872 | 22,435,840 | 18,999,368 | 0 |

JFR 汇总使用 `jdk.ObjectAllocationSample.weight`，按调用栈匹配，每个事件在每行至多计一次。0 表示未采到。摘要中的热门帧按每个样本从栈顶遇到的首个 ModelCore 方法归类。GC 时的堆快照、分配采样权重和进程峰值是三个不同指标。跨线程预算限制的是估算中的活跃内存，不能提供 JVM 硬隔离。

模型、时装、独立着色器合成、模块及完整 ZIP 各有缓存。命中仍需扫描依赖、组装条目、校验和复制文件。归档流式写入暂存文件，未压缩的资源条目仍占内存。3 轮均核对新编译器冷热输出的两个 ZIP、模型目录、报告和回执逐字节相同。CLI 与下文 Purpur 生成的完整包 SHA-256 同为 `7882380557d57ed511735fd1f73f7385f2a4a29ba53aa4664e47f45b96fe5490`。

## 外部模型

测试以只读方式使用本地 BetterModel `16bd997cf066d184bd9da1dc0de215bdad2feec9` 的资源目录和 GeckoLib 1.20.1 `7d6f32db9168a24e14b327c0ad9f8f87dfc204de` 的 Fabric 示例。两个检出目录均包含 MIT 许可。仓库只记录输入摘要、测试工具与测量结果，未复制外部模型或贴图。每项使用独立 JVM、一个工作线程、默认选中动作、60 秒构建期限。测试与其他任务共享机器，每个外部模型各运行一次，耗时只作参考。表中最后四列只统计 `java-6` 成功的样本。

| 输入 | java-5 成功 | java-6 成功 | PNG 合计 B | 构建中位 ms | 峰值 MiB | 最大报告误差 |
|---|---:|---:|---:|---:|---:|---:|
| Blockbench | 1/4 | 2/4 | 71,191 | 4,214.5 | 121.41 | 0.04999639 |
| GeckoLib | 9/14 | 12/14 | 179,729 | 3,408.5 | 128.53 | 0.04981774 |

成功率由 10/18 增至 14/18。两版均能编译的 10 项数据 PNG 合计由 134,228 降至 119,257 字节。本轮新增通过 `steve`、`parasite`、`gecko_armor` 和 `jack_in_the_box`。以下 4 项保留明确诊断。

| 输入 | 原因 |
|---|---|
| `blue_wizard` | IK 需要预烘焙 |
| `knight` | 缺少编译期参数 `degrees` |
| `gecko_habitat` | 几何范围反向 |
| `bike` | 缺少 `query.yaw_speed`，无法从模型文件推断运行时值 |

成功编译的模型最多 61 根骨骼、319 个立方体。姿态误差取自编码器检查，没有对每个外部模型执行独立 GPU 对照或全动作验证。复杂网格和长动作由单独的 JUnit 用例补充。24×24 曲面网格在 V5 中保留 1,152 个三角形。两个相同的 120 秒平移动作各有 240 个窗口，跨窗口和跨动作共享 241 个姿态，逐个核对目录地址和轨迹类型。另有刚性绑定、附件、可见性、翻页时钟、错误输入和预算回归。

## 服务端与客户端

### 隔离的 Purpur 测试服

在本机隔离的 Purpur 26.3-2660（Paper 分支）运行最终插件，未使用上游纯 Paper。JVM 参数为 `-Xms512m -Xmx1600m -XX:ActiveProcessorCount=4`，插件 2 个工作线程、512 MiB 估算预算。测试仅监听回环地址，最终一次运行没有玩家。开启转换器，空缓存下执行 `modelcore convert`，从发命令到提交约 3.006 秒。随后 `modelcore reload` 两次约 0.631 和 0.634 秒，包含命令轮询与服务端提交开销。

| 取样时刻 | 最近 5 秒平均 MSPT | 最近 5 秒最大 MSPT |
|---|---:|---:|
| 转换前 | 1.1 | 3.0 |
| 冷构建提交后 | 1.7 | 35.1 |
| 两次重载后 | 2.5 | 36.7 |
| 再等 6 秒 | 0.9 | 1.5 |

窗口有重叠。服务端 GC 日志在运行约 71.2 秒时还记录了一次 70.062 ms 暂停。较早的中间版本与本机客户端联合运行时，另有一次 317.638 ms GC 暂停及 327.4 ms 峰值 MSPT。采样无法分离编译、游戏及其他系统负载的影响，不能据此保证线上延迟。

最后一次重载后立即停服，插件完成禁用，未留下构建暂存目录。没有做多人长时间压力测试或真实 HTTP 下载计数。相同资源与投递参数跳过重复推送的逻辑由插件测试覆盖。

### 后续客户端测试

早期曾直接覆盖客户端正在使用的 ZIP，刷新后客户端断开连接。原因未确认。后续测试改用正常的资源包投递与客户端重新加载。

动态 Native 导出、服务端播放、HTTP 下载和 Iris 逐包测试见[第 7 轮报告](compiler-rev-07.md)。多模型动态显示的服务端和客户端负载见[第 8 轮报告](compiler-rev-08.md)。

<a id="reproduce"></a>

## 复算与回归测试

当时在本地运行 Gradle `check`，重新执行 28 个任务，10 个独立 `main` 和 29 个普通 JUnit 用例通过，无跳过。包含预算并发和释放、超时、取消、插件禁用、Native-only 进度与同名写入竞争、缓存并发、容量、过期、损坏恢复、编译选项失效和发布回滚。独立 CLI 校验、插件 JAR、API 隔离加载与 `javap`、Composer standalone 和 ShaderC 的 21 个管线变体 × 2 种设备宏均通过。Python unittest 发现并通过 257 项。未在远程执行 GitHub Actions。

以下命令沿用历史测试流程，文件名和环境变量按 ModelCore 现名书写。基线提交与现版的包名、资源命名空间和环境变量不同。复算原表需使用当时的 CLI、模型和配套脚本，按该版本实际使用的文件名和变量运行。只改 ZIP 文件名不足以让现版工具读取旧包内的纹理。原报告给出了基线 CLI 的摘要，未单列 `java-6` 受测 CLI 的提交和摘要。使用现版编译器会得到新的对照数据。

从仓库根目录运行，输出目录应为空或尚未创建。用 `JAVA_HOME` 指定 JDK 25。先完成 Gradle 构建再运行 Python，避免读到正在重建的 Composer JAR。Windows 可用 `gradlew.bat` 并按 PowerShell 语法设置变量。

- 完整的 Python 和 GPU 检查需要 OpenGL、本地 26.3 客户端 JAR（`MODELCORE_CLIENT_JAR`）和运行库根目录（`MODELCORE_RUNTIME_ROOT`）。[离屏测试工具](../../../tools/bench/gl.py) 从该目录的 `1.21.11/runtime.json` 读取 LWJGL 和 Gson 类路径。将 `MODELCORE_LIBRARIES` 指向含 LWJGL 3.4.3 和 ShaderC 的库目录。
- 用 `BASELINE_CLI` 指定基线 CLI，用 `BETTER_ROOT` 和 `GECKO_ROOT` 指定上述 BetterModel 和 GeckoLib 检出路径。

```sh
./gradlew check --rerun-tasks --continue
java -jar cli/build/libs/ModelCore-CLI.jar build --output build/new --jobs 2 --cache build/new-cache
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/new
java --enable-native-access=ALL-UNNAMED -jar composer/build/libs/ModelCore-Composer.jar standalone --module build/new/ModelCore-module.zip --output build/standalone.zip --libraries "$MODELCORE_LIBRARIES"
python -m pip install -r requirements.txt psutil
PYTHONPATH=tests python -m unittest discover -s tests -v
python pack/make_pack.py --jar "$MODELCORE_CLIENT_JAR" --output build/reference
java -jar "$BASELINE_CLI" build --output build/old --jobs 2
python tools/java_equivalence.py --java-dist build/new --baseline-dist build/old --gpu --python-pack build/reference/ModelCore.zip --output build/equivalence.json
python tools/compiler_benchmark.py --baseline "$BASELINE_CLI" --client "$MODELCORE_CLIENT_JAR" --rounds 3 --output build/benchmark.json
python tools/compiler_corpus.py --better "$BETTER_ROOT" --gecko "$GECKO_ROOT" --output build/corpus.json --expect docs/compiler/corpus-java6.json
```

`--expect` 核对语料清单、文件摘要、既有成功项、几何数量和报告的姿态容差。耗时和内存不作为机器无关的断言。仅执行 CPU 差分时，可省略 `--gpu` 和 `--python-pack`。要复现旧版差异像素，改用 `--java-dist build/old`，去掉 `--baseline-dist`，读取输出中的 `gpu.pixels`。

JFR 单次录制示例如下。对两个版本分别使用独立空缓存，然后保留缓存并更换输出和录制文件名测量命中。每轮重新创建缓存目录。录制时的进程耗时应与前述未录制基准分开比较。

```sh
java -Xms64m -Xmx512m -XX:StartFlightRecording=filename=build/cold.jfr,settings=profile,dumponexit=true -jar cli/build/libs/ModelCore-CLI.jar build --jobs 2 --output build/profile-cold --cache build/profile-cache
jfr print --json --stack-depth 32 --events jdk.ObjectAllocationSample,jdk.ExecutionSample,jdk.GCHeapSummary build/cold.jfr > build/cold.json
```
