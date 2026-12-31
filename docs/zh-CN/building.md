# 构建、导入与测试

[English](../en/building.md) · [文档目录](README.md) · [首次运行](getting-started.md) · [共享测试服](qa.md)

要从源码生成默认的 26.3 混合包，请用 JDK 25 在仓库根目录构建，然后对输出目录执行 `check`。只想安装插件和试用松林邮差狐时，先看[首次运行](getting-started.md)。要为其他版本导出世界模型，直接看[目标版本与 Native 示例](#targets)。

## 从源码构建

把 `JAVA_HOME` 指向 JDK 25，确认 `java -version` 和 Gradle 用的是同一套 JDK。[Gradle Wrapper](../../gradle/wrapper/gradle-wrapper.properties) 固定在 9.2.1。首次构建需能下载 Wrapper 和仓库依赖，已有完整本地缓存时可加 `--offline`。

Windows PowerShell 使用下面的命令。

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-plugin:jar :modelcore-api:jar :modelcore-composer:jar
```

Linux 和 macOS 使用仓库的脚本。

```sh
./gradlew :modelcore-cli:jar :modelcore-plugin:jar :modelcore-api:jar :modelcore-composer:jar
```

[构建脚本](../../build.gradle) 按模块设置 Java 目标版本。下表列出默认交付路径。

| 制品 | 最低 Java 版本 | 用法 |
|---|---:|---|
| `cli/build/libs/ModelCore-CLI.jar` | 21 | 独立编译、导入和校验，已包含运行依赖 |
| `composer/build/libs/ModelCore-Composer.jar` | 21 | 合成与检查 26.3 核心着色器 |
| `api/build/libs/ModelCore-API.jar` | 25 | 用作[外部插件](plugin-api.md)的编译依赖。直接引用 `shaderModule()` 的模块类型时还需 Composer |
| `plugin/build/libs/ModelCore.jar` | 25 | 放入服务端 `plugins/`，已包含 API、编译器、资源包工具和 Composer |

选择本次 Gradle 输出的 JAR。`plugin/ModelCore.jar` 由另一个脚本复制，可能仍是上次的版本。不要混用仓库根目录、`dist/` 和不同发布目录里的 ZIP、清单或模块。需要模板功能时运行 `jar tf plugin/build/libs/ModelCore.jar`，检查 `lab/modelcore/TemplateRegistry.class`、`messages/zh_cn.yml` 和 `messages/en.yml`。使用兼容构建时换成下文对应的 JAR 路径。

默认插件和 API 对应 Paper 26.3，构建依赖为 `26.3.build.175-stable`。单独运行 CLI 与 Composer 可使用 Java 21。需要 Java 21 版插件和 API 时，按[旧版构建说明](#targets)选择 `paperBaseline`。两套构建均可用 JDK 25 完成。

## 生成与验证资源包

以下命令可在 PowerShell 和常用 POSIX shell 中运行。给 `--output` 选一个尚不存在或为空的目录，每次重建更换输出目录即可复用同一个缓存。

```sh
java -jar cli/build/libs/ModelCore-CLI.jar version
java -jar cli/build/libs/ModelCore-CLI.jar --help
java -jar cli/build/libs/ModelCore-CLI.jar build --project . --output build/example-dist --jobs 2 --memory-mb 512 --cache build/model-cache
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/example-dist --target 26.3
```

`version` 输出编译器版本字符串。构建进度和结果各占一行 JSON。只含默认画廊和时装时，结果中应有 `"models":3`、`"outfits":2` 和 `"target":"26.3"`。本地新增模型会改变计数。`check` 成功时输出 `{"level":"info","ok":true}`。命令失败时从标准错误读取诊断并检查非零退出码。验包通过后，还要在[匹配的客户端](compatibility.md)确认画面。

| 命令 | 产物或检查范围 |
|---|---|
| `build` | 生成 `ModelCore.zip`、`ModelCore-module.zip`、`models.tsv`、`models-report.json` 和 `build.json`。默认输出为工程内的 `dist/` |
| `build --profile native-only` | 生成同样五份制品，所有模型都必须使用 Native。保留服务端轨迹，客户端包省略核心着色器 |
| `native` | 仅导出目录中已选择 Native 的物品和刚体部件，默认写入新的 `ModelCore-Native.zip`。使用时省略 `--profile`，需要服务端轨迹时用 `build` |
| `check --output DIR` | 校验已有目录中的协议、ZIP/CRC、目录一致性及回执，不启动编译 |

完整部署请保留同一轮生成的五份文件。玩家加载 `ModelCore.zip`，合包工具读取 `ModelCore-module.zip`，服务端从 `models.tsv`、`models-report.json` 和两个 ZIP 恢复目录、动作、轨迹和资源信息。`build.json` 保存校验回执。只复制 TSV 会丢失报告、模块和回执提供的信息。发布方式见[插件配置](configuration.md)。

| `build` 参数 | 默认值和限制 |
|---|---|
| `--project DIR` | 当前工作目录。显式 `--output` 相对当前工作目录解析，省略时写入工程的 `dist/` |
| `--cache DIR` | 默认关闭。相对路径从工程根目录解析，内部使用 `modelcore-v5/` |
| `--jobs N` | 默认取 JVM 可用处理器数的一半向下取整，限制在 1–4。可指定 1–16 |
| `--memory-mb N` | 默认 512 MiB，最小 32 MiB。限制估算工作量，进程用量仍可能更大 |
| `--timeout SECONDS` | 默认 600 秒，必须为正整数 |
| `--ray-steps N` | 默认 900，可选 900–8192，设置 Ray 遍历步数上限 |
| `--profile mixed`、`--profile native-only` | 默认 `mixed`。完整 Native 部署用 `native-only` |
| `--target VERSION` | 默认 `26.3`。具体值见[版本表](#targets) |

Windows 的 [build-resource-pack.cmd](../../build-resource-pack.cmd) 默认调用 `build`，仅在缺少 CLI JAR 时执行 Gradle。源码变化后应先重建 JAR。首个参数也可用 `native`、`check` 或 `--native-only`，最后一种会转为 `build --profile native-only`。这三个分支只转发其后 8 个参数。多参数构建、查询和导入请直接用 CLI。

<a id="queries"></a>

## 源模型查询与发布

直接对仓库示例查询，无需先生成资源包。每条命令返回一个 JSON 对象，均可指定 `--project`、`--profile`、`--target`、`--timeout`（秒）和 `--memory-mb`。

```powershell
java -jar cli/build/libs/ModelCore-CLI.jar scan
java -jar cli/build/libs/ModelCore-CLI.jar clips --model post_fox
java -jar cli/build/libs/ModelCore-CLI.jar nodes --model post_fox
java -jar cli/build/libs/ModelCore-CLI.jar pose --model post_fox --clip idle --seconds 0.5 --node bone:body
java -jar cli/build/libs/ModelCore-CLI.jar nodes --model trail_rover
java -jar cli/build/libs/ModelCore-CLI.jar pose --model trail_rover --clip door_left --seconds 0.5 --node bone:door_l
```

松林邮差狐的 `clips` 返回 `idle`、`walk` 和 `sniff`，`nodes` 包含 `bone:body`。上面的 `pose` 返回 `"visible":true`、`"unit":"author_pixel"` 和 12 个矩阵分量。

根目录的[越野车配置](../../blueprints/wayfarers/trail_rover.ui.json)从[原始模型](../../blueprints/wayfarers/trail_rover.bbmodel)导出 `idle`、`drive`、`wheel_left`、`wheel_right`、`door_left`、`door_right` 六个动作。检查 `models.tsv` 中的 `trail_rover` 和 `trail_rover.native`，确认两行的动作顺序相同。

`scan` 列出 ID、显示名、路径、后端和 `nativeMotion`。扫描不解码图片。分页动作库还会读取源动作名。`clips` 在筛选前列出源动作。共享动作库先用它确认名称，再配置 [`import_clips` 和附件](models.md#import)。`nodes` 和 `pose` 解析筛选后的源模型。使用 `nodes` 返回的 `bone:名称`、`locator:名称` 或消歧后的选择器。裸名称须唯一。带空格或 `#` 的参数建议加引号。

`pose` 默认取主动作第 0 秒，接受有限非负秒数。恰在终点取最后一帧，越过终点时循环动作回绕，其他动作停在终点。结果含实际采样秒数、可见性和节点局部到模型空间的行主序 3×4 仿射矩阵。`matrix[3]`、`matrix[7]`、`matrix[11]` 对应枢轴或挂点的 `x,y,z`，单位为作者像素。这里采样的是分组、量化和世界放置之前的源姿态。独立 Java 工具可调用 `PackBuilder.scan/clips/nodes/pose`，已有场景可直接用 `ModelPose.sample`。

在 Paper 上用[管理命令](commands.md)查询和发布。插件的 `/modelcore admin check [ID]` 会试编译并校验，保留当前发布版本。指定 ID 只处理该模型和成对变体，跳过时装。`/modelcore admin import` 要求至少一个独立蓝图，成功后替换整个发布目录，默认位置为 `plugins/ModelCore/generated/`。仅有 `models/` 或 `pack/gallery.json` 时用 `/modelcore admin convert`。

发布后，`/modelcore admin inspect <ID> [缩放] [动作]` 显示编译统计及相对展示原点的包围盒尺寸，单位为格。插件可用 [`ModelCoreService.inspect(id)`](plugin-api.md) 按动作计算边界，或用 `bounds().scaleForHeight(blocks)` 反算目标高度所需的等比缩放。编译探针误差和全细节展示数量不能代替实际发包、客户端插值与帧率测量。

<a id="import"></a>

## 从外部清单导入蓝图

CLI 的 `import` 把选中的文件写成独立源工程。服务端的 `/modelcore admin import` 会把已有工程编译并发布。以下示例假设你已获准使用 `sources/models/cat.bbmodel` 和 `sources/actions/cat.json`，模型含 `/body/head` 骨骼，动作文件为 Gecko 格式。实际使用时换成自己的文件和骨骼路径。

在当前工作目录保存以下 `policy.json`。

```json
{
  "allow": ["pets:cat"],
  "kinds": ["mob"],
  "defaults": {"geometry_mode": "compatible"},
  "overrides": {"pets:cat": {"yaw": 90, "world": {"scale": 0.9}}}
}
```

将以下完整数组保存为 `sources/models.json`。也可通过 `--manifest` 指定相对路径。下面的条目会保存一个 Blockbench 或 BetterModel 使用的 `.bbmodel` 和独立 Gecko 动作。Bedrock 模型可用 `.geo.json`，在 `assets` 中列出 `model.png` 或设置 `options.texture` 指向对应的图片。

```json
[{
  "model_id": "pets:cat", "key": "cat", "display_name": "Cat", "kind": "mob",
  "file": "models/cat.bbmodel",
  "assets": {"walk.json": "actions/cat.json"},
  "options": {"animation_files": ["walk.json"], "bone_aliases": {"neck": "/body/head"}}
}]
```

确保输出目录的父目录已存在，`pets-v1` 与 `pets-v2` 本身尚不存在。

```powershell
java -jar cli/build/libs/ModelCore-CLI.jar import --format manifest --project sources --policy policy.json --output pets-v1
java -jar cli/build/libs/ModelCore-CLI.jar scan --project pets-v1
java -jar cli/build/libs/ModelCore-CLI.jar import --format manifest --project sources --policy policy.json --output pets-v2 --previous pets-v1
```

- `allow` 按原始 `model_id` 授权，确认全部有权使用时可显式写 `["*"]`。可额外配置 `deny`、`disabled_namespaces`、`kinds`。拒绝项、上游 `enabled: false` 和 `authorized: false` 优先于允许项。导入工具无法代替用户审查许可证。
- `assets` 将输出相对路径映射到源相对路径。外部 PNG、`.png.mcmeta` 和动作 JSON 需逐个列出。依次应用来源选项、`defaults`、按原始 ID 匹配的 `overrides`，同名字段整体覆盖。可在覆盖项指定 `id` 和 `name`。GUI 朝向由 `yaw` 控制，世界朝向由展示调用方控制。
- 对 MaidTalesCore 的导出目录使用 `--format maid-tales`，策略里的 `kinds` 可选 `["maid"]`。此适配器读取 `runtime/tlm_models.json` 和可选的 `runtime/disabled-model-packs.txt`，按键匹配 `models/` 与 `runtime/gecko/`。优先用 `self_hidden_bones`，缺失时读取 `hidden_bones`，保留别名，将实体和物品缩放分别映射为 `world.scale`、GUI `scale`。显式指定 `retain_hidden: false` 时排除隐藏分支。外部脚本不会执行，额外纹理变体需要独立导入，均记入警告。
- `imports.json` 包含原 ID、源键、内部 ID、显示名、指纹、警告和排除原因。内部 ID 最长 52 个字符，为分页与双输出预留 12 个字符，超长或非法源键用稳定的 SHA-256 摘要缩短，重复 ID 会拒绝导入。每个工程最多导入 512 个逻辑模型。展开分页和 Native 变体后最多 4096 个物理条目。见[运行时示例](runtime.md)。
- `--previous` 对比源文件及生成配置的内容指纹，报告新增、变更、未变与移除数。新目录仍是独立完整副本。导入只校验目录，随后使用 `nodes`、`build`、`check` 和匹配客户端分别验证。

外部 Java 工具可在工作线程调用 `lab.modelcore.pack.ImportProject.write`，通过 `ModelImporter` 逐个提供模型与延迟打开的 `Asset` 输入流。该 SPI 位于 `modelcore-pack`，无需 Bukkit。它不会从模型目录加载 Java 类。

<a id="targets"></a>

## 目标版本与 Native 示例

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

表中的目标均可用 `build --profile native-only` 生成完整部署目录，或用 `native` 导出世界物品 ZIP。版本号按 Mojang 正式发布名精确匹配。相同格式的版本仍分别缓存和校验。1.21.5 至 1.21.8 的 `pack.mcmeta` 使用整数 `pack_format`，之后的目标使用精确的 `min_format` 和 `max_format`。插件可运行的服务端范围与客户端实测见 [兼容性说明](compatibility.md)。

1.21.x 将物品变换烘进 `display.fixed`。自定义 `world.display.fixed`、`native_frames`、超出原版位移或缩放范围的模型会得到诊断。虚拟展示调用方可读取 `NativeSampler.itemDisplayContext()`。

1.21.5 仅接受 0°、±22.5° 和 ±45° 的单轴元素旋转。1.21.6 至 1.21.10 接受 ±45° 内的任意单轴旋转。其余旋转按方向合并到复合物品层，最多 256 层，实体数保持不变。带旋转的分层不能叠加非等比显示缩放。这六个目标共用方块图集，静态纹理自动补边并修正 UV，动画帧宽高须为 16 的倍数，以保护图集的 mip 等级。

### 用 1.21.11 测试静态秘匣

默认工程包含 Ray 模型。要测试旧版，请准备独立的空工程 `native-project/`。把仓库中的 [tide_coffer.bbmodel](../../blueprints/wayfarers/tide_coffer.bbmodel) 复制为 `native-project/blueprints/tide_coffer.bbmodel`，同目录创建完整的 `tide_coffer.ui.json`。

```json
{"backend":"native","animation":"static"}
```

`native-only` 会给没指定后端的蓝图补上 Native。它不会把 `models/` 或 `pack/gallery.json` 的默认 Ray 条目改成 Native。以下前两条命令生成并验证完整部署目录，最后一条可单独导出世界物品 ZIP。该 ZIP 必须使用新路径，不能用目录校验命令检查它。

```sh
java -jar cli/build/libs/ModelCore-CLI.jar build --project native-project --profile native-only --target 1.21.11 --output build/native-12111
java -jar cli/build/libs/ModelCore-CLI.jar check --target 1.21.11 --output build/native-12111
java -jar cli/build/libs/ModelCore-CLI.jar native --project native-project --target 1.21.11 --output build/tide_coffer.zip
```

### 编译 Java 21 插件和 API

```powershell
.\gradlew.bat '-PpaperBaseline=1.21.11' :modelcore-plugin:jar :modelcore-api:jar
```

```sh
./gradlew -PpaperBaseline=1.21.11 :modelcore-plugin:jar :modelcore-api:jar
```

`-PpaperBaseline=1.21.11` 使用 `1.21.11-R0.1-SNAPSHOT` 和 `--release 21`，写入 `plugin/build/paper-1.21.11/libs/ModelCore.jar` 与 `api/build/paper-1.21.11/libs/ModelCore-API.jar`。插件描述中的 `api-version` 调整为 `1.21.5`，默认构建为 `26.1`。该参数仅支持 `26.3` 和 `1.21.11`。它选择编译所用的 Paper API，并不改变 CLI 的 `--target`。实际运行范围见[兼容性](compatibility.md)。

`TargetTest` 覆盖表中 14 个目标的冷构建、缓存命中和独立导出。历史样本中，每版将灯笼、鳐鱼及其刚体部件的 848 个角点与 26.3 输出比较。独立的 1.21.5 和 1.21.8 原版单人自动化测试加载 CLI 资源包，通过数据包展示整只鳐鱼和十个部件，用 Java 轨迹采样切换到 25% 与 75% 姿态。两版都拍到了两种翼姿和红蓝翻页，方块图集保持 4 级 mip。该测试没有覆盖远程插件发包或连续插值。

## 合成核心着色器

要从 26.3 混合模块重建独立资源包，可执行以下命令。它使用前面 `build/example-dist` 中的模块。

```sh
java -jar composer/build/libs/ModelCore-Composer.jar standalone --module build/example-dist/ModelCore-module.zip --output build/standalone.zip
```

Composer 会尝试查找本地 LWJGL 和 ShaderC。必要时追加 `--libraries DIR` 指向客户端库目录。检查输出中是否执行编译验证，单独写出 ZIP 不能证明编译或游戏加载成功。与其他资源包合并前，先用 `check --module MODULE_ZIP --pack PACK` 只读检查，替换两个路径占位符。`inject` 省略 `--output` 时会原地修改输入。合成器处理的范围见[渲染后端](rendering.md)。

Composer 会解析 GLSL，检查接口、符号冲突和重复注入，再分配可用的插值通道。根据目的选择下列命令。先用副本验证，`--partial` 在部分冲突时仍可写入其余内容，不能据此假定全部渲染路径都有效。

| 操作 | 命令参数 |
|---|---|
| 向新包写入 | `inject --module MODULE_ZIP --pack PACK --output NEW_PACK` |
| 导出模块与手动接入说明 | `manual --module MODULE_ZIP --pack PACK --output NEW_DIR` |
| 检查手动合成结果 | `verify --module MODULE_ZIP --pack PACK` |
| 从副本移除接入 | `remove --module MODULE_ZIP --pack PACK --output NEW_PACK` |
| 恢复原地更新前的 ZIP | `rollback --pack PACK.zip` 会和对应的 `.modelcore.bak` 交换文件 |

使用上面的 `java -jar composer/build/libs/ModelCore-Composer.jar` 前缀。将 `MODULE_ZIP` 换成本次模块，`PACK` 换成目标包，`NEW_PACK` 和 `NEW_DIR` 指向新的输出。核对其他版本的客户端时用[静态探针](compatibility.md)。

## 模块与依赖

| Gradle 模块 | 目录 | 职责 |
|---|---|---|
| `modelcore-composer` | `composer/` | 着色器合成、冲突检测、扩展作用域分析和模块校验 |
| `modelcore-compiler` | `compiler/` | 输入读取、统一场景结构、动画、Molang、索引、数据纹理及后端编码 |
| `modelcore-pack` | `java-pack/` | 资源包、模块协议、时装图集、制品验证、缓存与事务输出 |
| `modelcore-api` | `plugin/src/lab/modelcore/api` | Bukkit Service 的稳定值类型和接口 |
| `modelcore-plugin` | `plugin/` | Paper 运行时、转换执行器、热重载和资源包发布 |
| `modelcore-cli` | `cli/` | 可单独部署的命令行构建器 |

[模块列表](../../settings.gradle) 中的 CLI 与插件共用同一套 Java 编译器。编译器核心与资源包模块不依赖 Bukkit、Paper、NMS 或 CraftEngine。资源包模块通过 SnakeYAML 2.6 读取[声明式模板](templates.md)。完整构建读取工程根目录的 `templates.yml` 和 `templates/images/`，包括 `native-only` 构建。纯 Native 包仍然缺少 26.3 混合包的三维 Tooltip 着色器。

生产编译无需 Python、NumPy、Pillow 或本地客户端 JAR。插件通过非传递的 `compileOnly` 引用 CE 26.12 真实核心接口，保留[Bukkit 工作流事件编译桩](../../plugin/stubs/README.md)。两者均不打入发布 JAR。

<a id="coverage"></a>

## 编译器覆盖范围

用 CLI 的 `version` 识别实际制品。下表对照 Java 实现与开发用的 Python 参考路径。完整的配置字段和预处理方法见[模型与动画](models.md)。

| Python 参考路径与功能 | Java 实现 | 边界与诊断 |
|---|---|---|
| `bb.py`、`gecko.py` 的几何和坐标 | `ModelReader`、`Geometry` 读取 Blockbench 4/5、Bedrock 几何和旧版信使，处理父子层级、枢轴、旋转、镜像轴、盒 UV、逐面 UV、膨胀和拉伸 | 拒绝缺失或循环父级、Bedrock `poly_mesh`、`texture_meshes`、`bind_pose_rotation`、`reset: true` 和 `material_instance`。隐藏、未导出、缺纹理和辅助对象有相应提示 |
| `bb.py` 的网格与骨架 | 三角面、四边形重排和三角化、独立顶点 UV、相对骨骼和刚性顶点绑定。动画先按 UUID 绑定，找不到时仅允许唯一名称回退，不将被排除的隐藏骨骼或非骨骼元素绑定到同名骨骼 | 多边形需预先三角化。混合权重、跨骨骼面、IK 和量化后坍缩的三角形会报错 |
| `ir.py` 的插值与动作空间 | `Animation`、`Affine` 支持线性、step、pre/post、Catmull-Rom、Bezier、四元数旋转、全局旋转、可见性继承、动作选择、加法及覆盖混合、独立层速度和偏移 | 嵌套附件的全局旋转以最近挂点为基准。Ray 在窗口和 V5 子区间均无法表示阶跃时报错。Blockbench 的非骨骼效果只给出警告。复杂约束需预烘焙 |
| `gecko.py` 的动画侧车 | 显式路径和同名 `.animation.json`，蓝图另支持 `.animations.json`。支持目标关键帧 easing、阶梯、正弦、幂、指数、圆形、回弹和弹性等曲线 | Gecko 的 `particle_effects`、`sound_effects` 和 `timeline` 保留为可查询事件，需调用方触发。不支持自定义时间更新、延迟或动态权重控制器。未知插值报错 |
| `molang.py` 的表达式 | `Molang`、`Easing` 支持编译期参数、局部赋值、变量回退、条件、角度数学、插值、缓动、时钟与服务端采样提供器 | 不支持随机族，未绑定输入报错。限制为 1,024 字符，嵌套低于 64 层，展开成本上限 512。参见 [Molang 配置](models.md#molang) |
| `bb.py`、`encode.py` 的材质和翻页 | `Flipbook`、`Artwork` 处理内嵌与外部 PNG、横纵帧条、网格、mcmeta、倒序、往返、自定义时长、裁剪、透明度、发光和独立纹理时钟 | Ray 最多 3 本翻页图，每本展开后最多 255 帧。编译器根据图块宽度分列排帧。Ray 插值需显式开启 [20 Hz 烘焙](models.md#png)。Ray 拒绝同一立方体混用时钟，或在未整体发光的立方体混合发光与普通面。相同裁剪范围与内容的贴图才共享，未迁移任意图块拼合 |
| `bb.py`、`ir.py` 的附件 | 按骨骼或 locator 挂接子模型，支持平移、旋转、正等比缩放、嵌套和子动作。子动作与父周期不整除时给出重启提示 | 最多 4 层、每个模型 16 个直接附件、总共 64 个模型文件。拒绝非等比和负缩放 |
| `wardrobe.py` 的时装 | `Wardrobe` 生成 256² 图集，含七个身体部位的绑定、动作、逐帧边界、朝向和材质 | 1–96 个立方体，最多 120 帧。拒绝三角形、剪切、镜像、翻页和超容量采样，避免自动降低指定帧数。纹理缩放有警告 |
| `encode.py` 的 Ray v5 | 主后端。`MotionTable`、`TrackEncoder`、`RayTile` 和 `Index` 实现 5/7 字图元、固定点姿态、材质共享、BLAS、TLAS 和窗口目录 | 保留完整输入几何，尚未迁移 Python 全部无损内面剔除、任意分块排版和按窗口优化的树。显式开启 cull 时提示保留面 |
| `encode.py` 的 Mesh | 实验后端。`Mesh` 为静态立方体和三角形生成 4×6 描述符，包含 south/east 载体、角点、UV 偏移、法线和光照 | 仅静态贴图和绑定姿态。已有字节级测试，尚未用真实客户端验证子组解码 |
| 原版 Native | `NativeModel` 导出静态世界模型，`NativeRig` 另导出受约束的刚体轨迹和 `NativeDisplay` 插件 API。`native` 子命令的 ZIP 不带核心着色器和 Ray 索引 | 仅支持原版可表达的立方体。外部动画贴图保留原版时钟。[发光纹理](models.md#native-light)按原版逐元素亮度导出。拒绝初始隐藏的骨骼。动态路线还会拒绝阶跃、显隐切换、剪切、镜像和不可分解的相对缩放 |

## 动画压缩与误差

按最近的运动祖先聚合几何，比较采样序列相对绑定姿态的矩阵和可见性，拆分静态组、刚体组和仿射组。参考采样包含密集网格、关键点及左侧样本，并加入静态 Catmull-Rom 和 Bézier 曲线的驻点。Bézier 参数通过时间控制点映射回动作时间。复合层和程序化曲线另加非均匀采样，降低等间隔采样恰好落在周期性零点上的风险。阶跃必须能对齐窗口边界或 V5 的子区间。

每组从恒定变换开始试算。先量化，再模拟 GLSL 的四元数归一化插值、仿射插值或保持前值。逐点核对可见性、奇异状态、行列式符号和包围盒最大坐标偏移。失败的组在当前窗口内加密验证，最多为起始网格的 16 倍，受总求值预算约束。无法通过的轨迹报错。对部分非程序化轨迹，还会用原始动作精确求值测试较少的节点，仅在实测最大误差不增加时接受。重复轨迹可共享，相邻窗口的端点只有全部编码字相同才重叠存储。

默认姿态容差仍为 0.05 数据单位。有限采样无法证明任意高频 Molang、复合层或非单调时间映射在连续时间上的误差上界。

动态 Native 用 `NativeMotion.plan` 比较多个动作里各部件相对首个可见姿态的变换与可见性，再由 `NativeRig` 编码各组轨迹。每个模型最多 64 组、1 MiB 轨迹。模型必须至少有一个带时长的动作。26.x 还可通过 `native_frames` 为合适的循环动作预烘焙 10 或 20 Hz 的单实体姿态，保留原始刚体轨迹。

插件通过 `NativeDisplay` 管理分组展示的创建、移除、暂停、恢复、缩放和距离分档。默认每模型最多 64 个展示实体，24 格内按 10 Hz 更新，至 48 格按 5 Hz 更新。范围内没有就绪观察者时暂停。切档默认留 2 格滞回。双后端、纯采样与播放示例见[插件 API](plugin-api.md)，实测负载见[第 8 轮报告](reports/compiler-rev-08.md)。

## 转换器如何提交结果

`ConverterService` 在提交任务前读取配置。源查询、试编译、转换和重载共用一个执行名额，直到回调完成才释放。后台线程读取输入、编译、写 PNG 和 ZIP、计算摘要并验证制品。骨骼和模板准备任务也使用这个工作线程，最多同时保留 8 个待完成的准备请求。

普通 Paper 上，完成回调在主线程复核文件状态、交换目录并提交运行时状态。源码中的区域调度分支将玩家回调交给原连接的实体调度器，其他回调使用全局调度器。调度拒绝或原连接退役时释放暂存目录。插件禁用时中断任务、抑制过期回调，等工作线程退出再清理。该分支本身不能证明 Folia 已能加载插件，运行条件见[兼容性](compatibility.md)。

### 工作量与内存预算

- `PackBuilder` 将模型并发数限制为请求值、模型数和估算预算允许的较小值，每 64 MiB 允许一个工作线程，至少一个，最多 16 个。模型任务分摊预算并共享期限。文件分块、图片进度、采样、索引和归档等路径检查超时或中断。阻塞 I/O、JVM GC 和第三方调用的返回时间没有硬保证。
- 单个模型输入文件最多 32 MiB，单份模型配置 2 MiB，PNG 最大 4096×16384，骨骼最多 5,000，三角形最多 32,000，单动作最多 3,600 秒、50,000 个键，每个载体输出最多 16 个动作，Ray 每个动作最多 1,024 个窗口。按骨骼和几何数量另限求值总量。各阶段在大数组分配或图片解码前按估算检查，`--memory-mb` **不提供堆或进程硬隔离**。
- `Budget` 同时累计工作线程与整次构建的预留，支持跨线程释放。图片、轨迹网格、保留的编译结果、缓存读取及归档等阶段分别预估。ZIP 写入暂存文件，独立 `native` 命令每处理一个模型就写入并释放其输入，另检查累计输出。常规构建仍持有未归档的资源条目。取消后等待工作线程退出，再清理暂存和剩余预留。

### 磁盘缓存与发布快照

- `ModelCache` 在 `modelcore-v5` 下对编译器版本、V5、协议 1.0、目标版本与包格式、后端、raySteps、完整模型选项和依赖摘要取 SHA-256。依赖包括附件、外部 PNG、动画与材质侧车及可选文件缺失状态。时装另含 manifest 和模型路径。独立合成缓存包含原版着色器、GLSL、模块元数据和适配器。模块 ZIP 和完整 ZIP 按排序后的最终条目内容分别复用。
- 普通缓存命中仍需解析模型、核对依赖、复制和验证制品。CLI 的 `cacheHits` 仅统计模型，调用方可通过 `Progress.diagnostic` 观察其他命中。缓存检查大小和摘要，模型与时装还检查 PNG 尺寸。损坏时重建。临时文件在跨进程锁内原子替换，文件系统不支持时在锁内普通替换。单项上限 24 MiB，总量 256 MiB 或 512 项，30 天未访问的条目和一天前的临时文件会被清理。
- 插件还可在同一进程内复用上次完整构建的快照。重新扫描目录后核对选项、依赖、缺失的侧车、`templates.yml`、模板图片和已发布的五份文件。校验一致时跳过模型解析与打包。试编译不会替换快照，重启后仍可用磁盘缓存。
- 重载时，如果资源包版本、托管方式、URL、提示文字和强制选项都相同，插件保留当前请求标识和玩家状态，跳过重复发送。首次加入或配置变化仍进入正常发送流程。

<a id="tests"></a>

## 回归测试

使用 JDK 25 从仓库根目录运行。PowerShell 将 `./gradlew` 换成 `.\gradlew.bat`，并给 `'-PpaperBaseline=1.21.11'` 加单引号。

```sh
./gradlew check
./gradlew -PpaperBaseline=1.21.11 :modelcore-plugin:check :modelcore-api:check
```

[独立测试入口](../../gradle/test/StandaloneTest.java) 从各模块测试输出查找独立 `main`，JUnit Jupiter 同时运行普通测试。第一条命令覆盖 JAR 构建、CLI、API 隔离加载、Composer 和插件回归。第二条单独检查旧版插件和 API 的类文件版本及插件描述。需要改用本地 Paper 依赖时，可用 `-PpaperLibs=DIR` 指向完整 JAR 目录。只设置 `-PpaperApiVersion=VERSION` 会覆盖 Maven 版本，不能代替 `paperBaseline`。

### 两条构建基线的隔离

[构建脚本](../../build.gradle)先选择输出目录，再解析测试路径和 JAR。旧版的测试输出位于各模块的 `build/paper-1.21.11/classes/java/test`，默认版在 `build/classes/java/test`。[独立测试入口](../../gradle/test/StandaloneTest.java)会核对实际加载路径，避免旧版读到默认版输出。[二进制兼容测试](../../gradle/paper-test/ApiNegotiationTest.java)分别载入 API 与插件 JAR，检查字节码版本和[接入探测](plugin-api.md)。CI 同时覆盖两种连续构建顺序。部署前仍需核对匹配的服务端和客户端。

### CI 与参考实现

[GitHub Actions](../../.github/workflows/check.yml) 还会测试打包后的 CLI、Composer、插件和 API，并用 Python 3.12 运行参考解码器与 CPU 差分。两项工作流任务都不启动游戏。可在独立的 Python 环境中使用前面生成的默认 26.3 混合包复查这组 Python 测试。

```sh
python -m pip install -r requirements.txt
python -m unittest discover -s tests -p test_ir.py
python -m unittest discover -s tests -p test_encode.py
python -m unittest discover -s tests -p test_flipbook.py
python tools/java_equivalence.py --java-dist build/example-dist --output build/equivalence.json
```

[requirements.txt](../../requirements.txt) 指定 Pillow 9.1 及以上和 NumPy 2.0 及以上。跑性能与外部模型脚本时另装 `psutil`。离屏 GPU 检查还需 Python 参考包、桌面 OpenGL、`MODELCORE_CLIENT_JAR` 指定的 26.3 客户端 JAR，以及 `MODELCORE_RUNTIME_ROOT` 下 `1.21.11/runtime.json` 提供的 LWJGL 和 Gson 类路径。未设置 `MODELCORE_RUNTIME_ROOT` 时，每个版本先查仓库的 `qa/runtime/`，再查用户主目录下的 `.modelcore/runtime/`。省略 `MODELCORE_CLIENT_JAR` 时可通过 `26.3/runtime.json` 定位客户端。ShaderC 编译验证另需相应的本地库。完整示例见[第 6 轮复算入口](reports/compiler-rev-06.md#reproduce)。要核对游戏画面，另见[客户端测试台](../../tools/client/README.md)。

仓库当前的 `pack/gallery.json` 为空，配对样例在 `blueprints/wayfarers`。使用以下命令在临时目录按同一份蓝图生成 Python 参考包，并比较工具所列的模型与两套时装。已有匹配的参考包时用 `--python-pack 路径` 替换 `--build-reference`。两项互斥，自动构建需要 `--gpu`。

```sh
python tools/java_equivalence.py --java-dist build/example-dist --gpu --build-reference --output build/equivalence-gpu.json
```

## 历史测量

- [第 6 轮](reports/compiler-rev-06.md)追查 44 个差异像素，列出 JFR 分配采样及外部模型的失败样本。
- [第 7 轮](reports/compiler-rev-07.md)记录动态 Native、Purpur、外部模型和 8 个 Iris 光影包。
- [第 8 轮](reports/compiler-rev-08.md)记录多模型与双客户端下的发包、帧时间和服务端负载。不同版本的实机验证范围见[兼容性](compatibility.md)。
