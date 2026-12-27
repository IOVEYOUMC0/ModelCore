# Java 模型编译器

ModelCore 的生产编译链由 Java 多模块工程实现。`modelcore-plugin`、独立 CLI 和后续外部工具共用同一条路径，
不需要安装 Python、NumPy、Pillow，也不会启动隐藏的 Python 子进程。

## 模块

| Gradle 模块 | 目录 | 职责 |
|---|---|---|
| `modelcore-composer` | `composer/` | 着色器合成、冲突检测、扩展作用域分析和模块校验 |
| `modelcore-compiler` | `compiler/` | 输入读取、统一场景结构、动画、Molang、索引、数据纹理及后端编码 |
| `modelcore-pack` | `java-pack/` | 资源包、模块协议、时装图集、制品验证、缓存与事务输出 |
| `modelcore-api` | `plugin/src/lab/modelcore/api` | Bukkit Service 的稳定值类型和接口 |
| `modelcore-plugin` | `plugin/` | Paper 运行时、转换执行器、热重载和资源包发布 |
| `modelcore-cli` | `cli/` | 可单独部署的命令行构建器 |

编译器核心不依赖 Bukkit、Paper、NMS 或 CraftEngine。Paper 类型只出现在 API 和运行时模块。Gradle
Wrapper 固定在 `gradle/wrapper/gradle-wrapper.properties`。

## 构建与使用

Windows：

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-plugin:jar :modelcore-composer:jar
java -jar cli\build\libs\ModelCore-CLI.jar build `
  --project . --output dist --jobs 2 --memory-mb 512 --cache build\model-cache
```

Linux/macOS 使用 `./gradlew` 和 `/` 路径。CLI 的诊断和进度各占一行 JSON：

```json
{"level":"progress","completed":2,"total":3,"model":"lantern"}
{"level":"info","ok":true,"models":3,"outfits":2,"packBytes":78233,"cacheHits":0,"elapsedMs":1030}
```

其他命令：

```text
build   生成资源包、模块、models.tsv、models-report.json 和 build.json，可选 --profile native-only
native  将 backend=native 的静态物品及刚体分组导出到纯原版 ZIP，服务端轨迹另由 build 生成
check   校验已有目录中的协议、ZIP/CRC、目录一致性及回执
version 输出编译器和缓存协议版本
```

`native` 不创建 Ray/Mesh 数据纹理、空间索引或核心着色器。`build` 默认不覆盖非空目录，避免把失败或
不完整的暂存目录发布成成功结果。Paper 转换器先写入同级暂存目录，再交给现有安装、备份和回滚流程。
`build --profile native-only` 是完整的纯 Native 部署模式。它拒绝非 Native 模型，保留服务端制品和回执，客户端 ZIP 不含核心着色器。转换器对应配置为 `converter.profile: native-only`。

### Native 的目标版本

`build`、`native` 和 `check` 接受 `--target`。构建默认使用 26.3，`check` 省略目标时按制品声明核验。插件用 `converter.target: "26.2"` 等字符串选择版本，生成或重载制品时要求与服务端版本相同。每个目标使用独立的输出目录。没有针对不同玩家自动切换资源包的功能。

| 目标 | 资源包格式 | `item_display` | 导出范围 |
|---|---|---|---|
| 26.3 | 97.1 | `none` | 默认完整构建或纯 Native |
| 26.4、26.4.1 | 104.0 | `none` | 纯 Native |
| 26.2 | 88.0 | `none` | 纯 Native |
| 26.1、26.1.1、26.1.2 | 84.0 | `none` | 纯 Native |
| 1.21.11 | 75.0 | `fixed` | 纯 Native |
| 1.21.9、1.21.10 | 69.0 | `fixed` | 纯 Native |
| 1.21.7、1.21.8 | 64 | `fixed` | 纯 Native |
| 1.21.6 | 63 | `fixed` | 纯 Native |
| 1.21.5 | 55 | `fixed` | 纯 Native |

表中的目标均可用 `build --profile native-only` 生成完整部署目录，或用 `native` 导出世界物品 ZIP。版本号按 Mojang 正式发布名精确匹配。相同格式的版本仍分别缓存和校验。1.21.5 至 1.21.8 的 `pack.mcmeta` 使用整数 `pack_format`，之后的目标使用精确的 `min_format` 和 `max_format`。插件可运行的服务端范围与客户端实测见 [兼容性说明](../README.md)。

1.21.x 将物品变换烘进 `display.fixed`。自定义 `world.display.fixed`、`native_frames`、超出原版位移或缩放范围的模型会得到诊断。虚拟展示调用方可读取 `NativeSampler.itemDisplayContext()`。

1.21.5 仅接受 0°、±22.5° 和 ±45° 的单轴元素旋转。1.21.6 至 1.21.10 接受 ±45° 内的任意单轴旋转。其余旋转按方向合并到复合物品层，最多 256 层，实体数保持不变。带旋转的分层不能叠加非等比显示缩放。这六个目标共用方块图集，静态纹理自动补边并修正 UV，动画帧宽高须为 16 的倍数，以保护图集的 mip 等级。

```powershell
.\gradlew.bat '-PpaperBaseline=1.21.11' :modelcore-plugin:jar :modelcore-api:jar :modelcore-cli:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project native-project --profile native-only --target 1.21.11 --output build/native-12111
java -jar cli/build/libs/ModelCore-CLI.jar check --target 1.21.11 --output build/native-12111
```

可选构建写入 `plugin/build/paper-1.21.11/libs`、`api/build/paper-1.21.11/libs`，默认插件仍以 Paper 26.3、Java 25 编译。`paperBaseline` 选择构建时使用的 Paper API，`--target` 选择实际客户端资源格式。

`TargetTest` 覆盖表中 14 个目标的冷构建、缓存命中和独立导出。每版将灯笼、鳐鱼及其刚体部件的 848 个角点与 26.3 输出比较。独立的 1.21.5 和 1.21.8 原版单人自动化测试加载 CLI 资源包，通过数据包展示整只鳐鱼和十个部件，用 Java 轨迹采样切换到 25% 与 75% 姿态。两版都拍到了两种翼姿和红蓝翻页，方块图集保持 4 级 mip。该测试没有覆盖远程插件发包或连续插值。

## 覆盖矩阵

使用 CLI 的 `version` 命令查看当前制品的编译器版本。参见 [动态 Native 与外部集成实测](compiler/JAVA8.md)。六个 Gradle 模块、V5 布局和生产 GLSL 保持不变。参见 [上一轮性能、外模与实机验证](compiler/JAVA7.md) 和 [44 个差异像素的定位及 JFR 数据](compiler/JAVA6.md)。

| Python 参考路径与功能 | Java 实现 | 边界与诊断 |
|---|---|---|
| `bb.py`、`gecko.py` 的几何和坐标 | `ModelReader`、`Geometry` 读取 Blockbench 4/5、Bedrock 几何和旧版信使，处理父子层级、枢轴、旋转、镜像轴、盒 UV、逐面 UV、膨胀和拉伸 | 显式拒绝缺失或循环父级、Bedrock poly_mesh、texture_meshes、bind_pose_rotation、reset 和 material_instance。隐藏、未导出、缺纹理和辅助对象有相应提示 |
| `bb.py` 的网格与骨架 | 三角面、四边形重排和三角化、独立顶点 UV、相对骨骼和刚性顶点绑定。动画先按 UUID 绑定，找不到时仅允许唯一名称回退，排除隐藏骨骼和非骨骼元素 | 多边形需预先三角化。混合权重、跨骨骼面、IK 和量化后坍缩的三角形会报错 |
| `ir.py` 的插值与动作空间 | `Animation`、`Affine` 支持线性、step、pre/post、Catmull-Rom、Bezier、四元数旋转、全局旋转、可见性继承、动作选择、加法及覆盖混合、独立层速度和偏移 | 嵌套附件的全局旋转以最近挂点为基准。不能对齐窗口的阶跃会报错。骨骼以外的音效和粒子等事件仅列入警告。复杂约束需预烘焙 |
| `gecko.py` 的动画侧车 | 显式路径和同名 `.animation.json`，目标关键帧 easing、阶梯、正弦、幂、指数、圆形、回弹和弹性等曲线 | 不支持自定义时间更新、延迟或动态权重控制器。未知插值报错 |
| `molang.py` 的表达式 | `Molang`、`Easing` 支持编译期参数、局部赋值、同一动作内已声明变量、逻辑比较、条件表达式、角度数学、插值、math.ease_*、anim_time、life_time、time_stamp 和 delta_time | 暂无随机族、空值合并和运行时实体查询，未知表达式报错。纯表达式限制为 1,024 字符，嵌套低于 64 层，展开成本上限 512 |
| `bb.py`、`encode.py` 的材质和翻页 | `Flipbook`、`Artwork` 处理内嵌与外部 PNG、横纵帧条、网格、mcmeta、倒序、往返、自定义时长、裁剪、透明度、发光和独立纹理时钟 | Ray 最多 3 本翻页图，每本展开后最多 255 帧。编译器根据图块宽度分列排帧。Ray 插值需显式开启 [20 Hz 烘焙](../MODEL_OPTIONS.md#外部-png-动画)。拒绝同一立方体混用时钟，或在未整体发光的立方体混合发光与普通面。相同裁剪范围与内容的贴图才共享，未迁移任意图块拼合 |
| `bb.py`、`ir.py` 的附件 | 按骨骼或 locator 挂接子模型，支持平移、旋转、正等比缩放、嵌套和子动作。子动作与父周期不整除时给出重启提示 | 最多 4 层、每个节点 16 个附件、总共 64 个模型文件。拒绝非等比和负缩放 |
| `wardrobe.py` 的时装 | `Wardrobe` 生成 256² 图集，含七个身体部位的绑定、动作、逐帧边界、朝向和材质 | 1–96 个立方体，最多 120 帧。拒绝三角形、剪切、镜像、翻页和超容量采样，避免自动降低指定帧数。纹理缩放有警告 |
| `encode.py` 的 Ray v5 | 主后端。`MotionTable`、`TrackEncoder`、`RayTile` 和 `Index` 实现 5/7 字图元、固定点姿态、材质共享、BLAS、TLAS 和窗口目录 | 保留完整输入几何，尚未迁移 Python 全部无损内面剔除、任意分块排版和按窗口优化的树。显式开启 cull 时提示保留面 |
| `encode.py` 的 Mesh | 实验后端。`Mesh` 为静态立方体和三角形生成 4×6 描述符，包含 south/east 载体、角点、UV 偏移、法线和光照 | 仅静态贴图和绑定姿态。已有字节级测试，尚未用真实客户端验证子组解码 |
| 原版 Native | `NativeModel` 导出静态世界模型，`NativeRig` 另导出受约束的刚体轨迹和 `NativeDisplay` 插件 API。`native` 子命令的 ZIP 不带核心 Shader 和 Ray 索引 | 仅支持原版可表达的立方体。外部动画贴图保留原版时钟。动态路线仍拒绝网格、自发光、隐藏骨骼、剪切、镜像和不可分解的相对缩放 |

## 动画压缩与误差

按最近的运动祖先聚合几何，比较采样序列相对绑定姿态的矩阵和可见性，拆分静态组、刚体组和仿射组。参考采样包含密集网格、关键点及左侧样本，并加入静态 Catmull-Rom 和 Bézier 曲线的驻点。Bézier 参数通过时间控制点映射回动作时间。复合层和程序化曲线另加非均匀采样，降低等间隔采样恰好落在周期性零点上的风险。阶跃需与窗口边界对齐。

每组从恒定变换开始试算。先量化，再模拟 GLSL 的四元数归一化插值、仿射插值或保持前值。逐点核对可见性、奇异状态、行列式符号和包围盒最大坐标偏移。失败的组在当前窗口内加密验证，最多为起始网格的 16 倍，受总求值预算约束。无法通过的轨迹报错。对部分非程序化轨迹，还会用原始动作精确求值测试较少的节点，仅在实测最大误差不增加时接受。重复轨迹可共享，相邻窗口的端点只有全部编码字相同才重叠存储。

默认姿态容差仍为 0.05 数据单位。有限采样无法证明任意高频 Molang、复合层或非单调时间映射在连续时间上的误差上界。

动态 Native 已接入 Java 导出与插件实验 API。`NativeMotion.plan` 按多个动作中相对首个可见姿态的变换和可见性分组，`NativeRig` 编码每组轨迹，插件用 `NativeDisplay` 管理 ItemDisplay 生命周期、暂停/恢复、缩放和距离 LOD。默认上限 64 个实体，24 格以内 10 Hz，至 48 格 5 Hz，更远暂停。默认有 2 格切档滞回。实测发包量与双客户端负载见 [Java 8 阶段报告](compiler/JAVA8.md)，双后端与纯采样示例见 [插件 API](PLUGIN_API.md)。

## Paper、预算与缓存

- `ConverterService` 在主线程读取配置，一次只允许一个转换或重载操作。后台完成输入读取、编译、PNG 与 ZIP、哈希和制品校验。主线程处理完成回调、文件状态复核、目录交换和运行时提交。禁用时中断任务、抑制过期回调并在工作线程退出后清理暂存目录。
- `PackBuilder` 将模型并发数限制为请求值、模型数和估算预算允许的较小值，每 64 MiB 允许一个工作线程，至少一个，最多 16 个。模型任务分摊预算并共享期限。文件分块、图片进度、采样、索引和归档等路径检查超时或中断。阻塞 I/O、JVM GC 和第三方调用的返回时间没有硬保证。
- 单个输入文件最多 32 MiB，配置 2 MiB，PNG 最大 4096×16384，骨骼最多 5,000，三角形最多 32,000，单动作最多 3,600 秒、50,000 个键，输出最多 16 个动作，每个动作最多 1,024 个窗口。按骨骼和几何数量另限求值总量。各阶段在大数组分配或图片解码前按估算检查，`--memory-mb` **不提供堆或进程硬隔离**。
- `Budget` 同时累计工作线程与整次构建的预留，支持跨线程释放。图片、轨迹网格、保留的编译结果、缓存读取及归档等阶段分别预估。ZIP 写入暂存文件，Native-only 每处理一个模型就写入并释放其输入，另检查累计输出。常规构建仍持有未归档的资源条目。取消后等待工作线程退出，再清理暂存和剩余预留。
- `ModelCache` 在 `modelcore-v5` 下对编译器版本、V5、协议 1.0、目标版本与包格式、后端、raySteps、完整模型选项和依赖摘要取 SHA-256。依赖包括附件、外部 PNG、动画与材质侧车及可选文件缺失状态。时装另含 manifest 和模型路径。独立合成缓存包含原版着色器、GLSL、模块元数据和适配器。模块 ZIP 和完整 ZIP 按排序后的最终条目内容分别复用。
- 命中仍需解析模型、核对依赖、复制和验证制品。CLI 的 `cacheHits` 仅统计模型，调用方可通过 `Progress.diagnostic` 观察其他命中。缓存检查大小和摘要，模型与时装还检查 PNG 尺寸。损坏时重建。临时文件在跨进程锁内原子替换，文件系统不支持时在锁内普通替换。单项上限 24 MiB，总量 256 MiB 或 512 项，30 天未访问的条目和一天前的临时文件会被清理。
- 重载时，如果资源包版本、托管方式、URL、提示文字和强制选项都相同，插件保留当前请求标识和玩家状态，跳过重复发送。首次加入或配置变化仍进入正常发送流程。

## 测试入口

使用 JDK 25 和公开 Maven 仓库运行 `./gradlew check`，Windows 用 `.\gradlew.bat check`。`gradle/test/StandaloneTest.java` 从各模块的测试输出中发现独立 main，JUnit Jupiter 同时运行普通测试。检查包含四个交付 JAR 的构建、CLI 启动、API 元数据隔离加载、Composer 和插件测试。可选的 `paperLibs` 仅供本地替代仓库依赖。GitHub Actions 额外运行命令行构建与校验、Composer 独立合成、Python 参考回归和 CPU 差分。独立任务以 Paper 1.21.11 API 和 `--release 21` 构建并测试插件与 API，核对类文件版本和插件描述。两套 CI 都不启动游戏。GPU 测试需要本地客户端资产及 OpenGL 环境。
