# 原版客户端测试台

[English](README_EN.md) · [文档目录](../../docs/zh-CN/README.md) · [性能测量](../../docs/zh-CN/performance.md)

用 [run.py](run.py) 启动本地原版 26.3 客户端，让 [Bench.java](Bench.java) 在同一 JVM 中按 JSON 步骤打开界面、截图和测帧时间。默认使用离线单人平坦世界。要验证插件命令、权限、资源包或点击响应，先启动[共享测试服](../../docs/zh-CN/qa.md)，再指定 `--server A`。两种模式都无需修改客户端字节码或安装模组。

## 准备环境

1. 在仓库根目录运行下文命令。使用 Python 3、JDK 25、有图形会话的本机，以及已经准备好的 26.3 客户端、库、原生依赖和资源。`run.py` 只用 Python 标准库，启动时会编译 `Bench.java`，不会下载客户端。
2. 依次查找 `MODELCORE_RUNTIME` 指定的文件、仓库中的 `qa/runtime/26.3/runtime.json`、用户主目录下的 `.modelcore/runtime/26.3/runtime.json`。清单包含下表四个字段。路径用绝对路径，子进程会切换工作目录。
3. 单人和玩家 A 共用 `qa/client/`，同时测试第二名玩家时用 `qa/client-b/`。每个客户端有独占锁，保留编译结果和下载缓存。每次启动重写选项和测试包槽位。单人模式只重建 `saves/bench/`，联机启动不会重置服务器存档。用 `--output` 指定结果目录，同名日志和截图会覆盖。`compat.py` 会重建各组合的结果子目录，勿把客户端或服务器目录当作输出。

| 字段 | 内容 |
| --- | --- |
| `client` | 原版客户端 JAR，脚本从其中的 `version.json` 读取版本和世界格式 |
| `original_classpath` | 包含同一客户端 JAR 和库的完整类路径字符串，Windows 用分号，Linux 和 macOS 用冒号 |
| `assets` | 本地资源根目录 |
| `asset_index` | 与客户端匹配的资源索引 ID |

`--java` 优先于 `MODELCORE_JAVA`。未指定时按 `JAVA_HOME`、`MODELCORE_JAVA_HOME`、用户主目录下的 `.jdks/java-25` 查找 `bin/java`。默认从同目录取 `javac`，也可设置 `MODELCORE_JAVAC`。Unix 域套接字路径过长时，用 `MODELCORE_UDS` 指定本次测试独占的短路径，结束后自行清理。

## 验证插件

确认共享测试服已发布含 `trail_rover` 和 `post_fox` 的混合包。运行[联机示例](qa-preview.json)观察车门动画和模型网格。

```powershell
python -B tools/client/run.py --server A --script tools/client/qa-preview.json --output build/qa-preview
```

`command` 只记录已提交的命令。用 `wait_screen`、`state`、截图和服务端日志核对响应。联机的 `pack_loaded` 还要求客户端实际选中 `server/` 包。首次下载遇到缓存警告仍按严格规则报告失败，可比对下载文件的 SHA-1 与发布包。联机时不要使用依赖内置服务端的 `tp`、`camera`、`game_time`、内联 Dialog、`open_container_title` 或数据包步骤。

## 最小单人场景

在 PowerShell 中准备结果目录。

```powershell
$work = "build/client-scene"
New-Item -ItemType Directory -Path $work -Force
```

Linux 和 macOS 可在 shell 中运行 `work=build/client-scene && mkdir -p "$work"`。把以下内容以 UTF-8 无 BOM 保存为该目录内的 `scene.json`。

```json
{
  "options": {"guiScale": 2},
  "stop_on_error": true,
  "steps": [
    {"open_container_title": {"text": "ModelCore"}, "rows": 3, "items": {"13": "minecraft:compass"}},
    {"screenshot": "open.png"},
    {"close_screen": true},
    {"screenshot": "closed.png"}
  ]
}
```

先运行原版对照，再按[构建说明](../../docs/zh-CN/building.md)准备 26.3 混合包运行第二次。示例中的 `dist` 指本次构建的目录，请按实际路径替换。

```text
python -B -X utf8 tools/client/run.py --script "$work/scene.json" --output "$work/vanilla"
python -B -X utf8 tools/client/run.py --script "$work/scene.json" --pack dist/ModelCore.zip --output "$work/packed"
```

检查两次运行的 `open.png` 是否出现三行箱子和中间的指南针，再看 `closed.png` 是否回到世界。这个场景验证界面打开和关闭。要检查具体模型，请继续生成[模型场景](#生成模型场景)。

## 判断结果

先读本次输出中的 `results.json`，再对照截图和 `client.log`。`steps.json` 是展开后的脚本，测量原始值写入 `measure-<name>.json`。

- 默认退出码 0 要求 `passed`、`finished`、`ok` 和 `pack_loaded` 为真，没有运行错误，分类日志为空。查看 `environment.version`、`environment.backend`、`environment.packs`、`gpu`、`driver`、`width`、`height` 和 `gui_scale`，确认实际环境。`backend_requested` 是请求值。`pack_loaded` 检查选中的包名和特定加载错误，无法证明模型画面正确或包内容与目标版本相同。
- 每步记录 `step`、`ok` 和 `ms`，有数据时还会记录 `result` 或 `error`。截图步骤返回 `screen`、`camera` 和 `game_time` 等信息。`log` 按 `shader`、`texture`、`model`、`font`、`pack`、`crash` 合并相同问题并计数。
- 缺少结果文件时先检查环境、脚本和编译错误。启动失败时可能有 `load-failed.png`、`crash-<attempt>.txt` 或 `hs_err-<attempt>.log`。单人重试从新世界开始，联机重试保留服务端状态。核对 `attempt`、`exit_code` 和本次步骤，避免把上次的同名截图当成通过。
- 只保留必要且已脱敏的结果。驱动进程消失时客户端会自行退出，超时只处理本次启动的子进程。

### 复查历史场景

[V3 回归工程](../../tests/fixtures/v3/)保留了 `manta`，当前默认包使用下文的邮差狐示例。复查旧记录时，固定相机 `[0, 1.1, -4, 0, 0]` 并隐藏 HUD，冻结时间，记下空场。用 [scenes.py](scenes.py) 的 `summon` 生成实体，分别在 `game_time` 为 0 和 10 时截图。用 `chest_title` 和 `CHEST_ITEMS` 打开箱子，关闭后再拍一张。移除测试实体，将时间设回 0，比较空场。

一次原版单人自动化记录使用 26.3 OpenGL、Java 25.0.3、RTX 5070 Laptop、NVIDIA 610.62、1280×720、GUI 比例 3。客户端 JAR 和资源包的 SHA-256 前缀分别为 `4508d006323f` 和 `3da0c6c7fbbe`。21 步均成功，两种翼姿相差 27,744 个 RGB 像素。关箱与第 10 刻、清场与初始空场各相差 0 像素。不同机位和驱动会改变像素数，复测时要保留同一次运行的对照。

## 启动参数

| 参数 | 用途 |
| --- | --- |
| `--script`、`--output` | 必填，分别为脚本文件和本次输出目录 |
| `--server A`、`--server B` | 连接固定回环测试服上的 AuditA 或 AuditB。省略则用单人模式 |
| `--pack` | 额外的本地资源包 ZIP 或目录，可重复，后者优先。单人省略则使用原版 |
| `--datapack` | 数据包 ZIP 或目录，可重复。脚本 `datapacks` 中的路径相对脚本位置 |
| `--backend` | 默认 `opengl`，可选 `vulkan` |
| `--width`、`--height` | 默认 1280×720，GUI 默认比例 3 |
| `--java`、`--jvm=-Xint` | Java 程序路径和附加 JVM 参数。`--jvm` 可重复，示例参数仅供调试 |
| `--timeout`、`--retries` | 每次启动限时 300 秒，已知原生崩溃默认最多尝试 2 次，含首次。次数至少设为 1 |
| `--lenient` | 分类日志仍记录，警告与错误不影响退出码。步骤失败与包加载失败仍会影响结果 |
| `--keep` | 兼容旧命令，客户端默认复用，此参数不改变行为 |
| `--visible` | Windows 下默认把窗口移出屏幕并避免抢焦点，添加此参数会显示窗口。其他系统没有同样的隐藏机制 |

## 脚本

顶层可以是步骤数组，或包含 `steps`、`options`、`datapacks`、`stop_on_error` 的对象。`options` 写入 `options.txt`。每步的第一个键必须是动作名。默认失败后继续记录。`"stop_on_error": true` 会在必需步骤失败后停止。可忽略的步骤用 `"optional": true` 标记。必需步骤请省略 `optional`，当前实现只检查键是否存在，写 `false` 也会忽略该步骤的失败。

下表是步骤片段。请替换 `x`、`y`、`z`、`yaw`、`pitch`、`n` 和省略号。命令在单人世界中拥有完整权限。只运行可信脚本，截图和测量名称使用输出目录内的相对文件名。

| 步骤 | 说明 |
|---|---|
| `{"command": "summon …"}` `{"commands": […]}` | 单人在内置服务端以满权限执行，失败即步骤失败。联机按玩家实际权限提交 |
| `{"wait_screen": "ContainerScreen"}` `{"state": true}` | 最多等 15 秒打开指定界面，或读取当前界面、显示实体数、资源包和实际视图参数 |
| `{"tp": [x,y,z,yaw,pitch]}` | 脚部坐标，悬停不下落，等区块编译完。地面 y=0，yaw 0 朝 +Z |
| `{"camera": [x,y,z,yaw,pitch]}` | 同上，但坐标是眼睛位置 |
| `{"screenshot": "a.png"}` | 等 3 帧（`"frames": n` 可改）后读主帧缓冲，像素精确 |
| `{"open_dialog": "ns:id"}` 或内联 JSON | 对话框 JSON 建议带 `"pause": false`，否则服务端会停住 |
| `{"open_container_title": {"text":"ModelCore"}, "rows": 6, "items": {"49": "minecraft:compass"}}` | 1 到 6 行箱子，槽位从 0 开始。物品支持完整 ItemStack JSON |
| `{"close_screen": true}` | 关闭界面，鼠标归位 |
| `{"hover": [x,y]}` `{"click": [x,y], "button": 1}` `{"drag": [x0,y0,x1,y1]}` `{"scroll": -3, "at": [x,y]}` | GUI 坐标。按键 1 左 2 中 3 右。默认指针在 (0,0)，脚本使用 GUI 坐标 |
| `{"gui_scale": n}` `{"window": [w,h]}` `{"hide_hud": true}` | 窗口和 GUI 比例返回实际值。原版可降低过大的比例 |
| `{"time": "noon"}` | 昼夜时间（默认正午，不流逝） |
| `{"freeze": true}` `{"tick_step": n}` | `tick freeze` / 单步。冻结时生成的展示实体要先走几刻才会显示 |
| `{"game_time": n}` | 设游戏时间。冻结时按 24000 刻窗口对齐着色器的 `GameTime`，范围内为 n/24000 |
| `{"measure": {"name": "x", "frames": 600, "warmup": 200, "max_seconds": 60}}` | 见下 |
| `{"reload": true}` | 重载资源包（等同 F3+T） |
| `{"wait_ticks": n}` `{"wait_frames": n}` `{"wait_ms": n}` `{"log": "…"}` | 等待服务端刻、渲染帧、毫秒或写入日志 |
| `{"for": "t", "in": [0,5,10], "steps": [{"game_time": "${t}"}, {"screenshot": "f${t}.png"}]}` | 展开循环 |

## 生成模型场景

[scenes.py](scenes.py) 和 [performance.py](performance.py) 的 `--pack` 读取包含 `models.tsv` 的目录。`run.py` 的 `--pack` 则接收同次生成的 `ModelCore.zip` 或展开的资源包目录。使用默认清单时，可以先截取松林邮差狐的 Dialog。

```text
python -B -X utf8 tools/client/scenes.py gui --pack dist --only dialog-post_fox --output "$work/gui.json"
python -B -X utf8 tools/client/run.py --pack dist/ModelCore.zip --script "$work/gui.json" --output "$work/gui"
python -B -X utf8 tools/client/scenes.py world --pack dist --only front --output "$work/world.json"
python -B -X utf8 tools/client/performance.py world --pack dist --models post_fox --output "$work/timing.json"
```

第一组应生成 `gui/dialog-post_fox.png`。后两条只写脚本，需要同样传给 `run.py`，各自指定结果目录。脚本按 TSV 顺序取模型，无法复现服务端分组 Native 的调度。检查生成的 `steps` 中确实有预期的截图或测量。

- `scenes.py gui` 按 `models-report.json` 选出支持 GUI 的模型，分页动作只保留主页，对前 6 个生成单模型场景。缺少报告的旧清单仍按 TSV 读取。`--only` 按场景名前缀筛选。`world` 取前 5 个，按 `front`、`left`、`right`、`back`、`top` 精确选择视角。`--time` 默认 100。
- `performance.py gui` 和 `world` 在动作播放时测量。`--models` 接受逗号分隔的 ID，指定未知或不支持该场景的模型会报错。空场景为对照，世界测试还包含 16、64 和 256 个原版展示。每组默认预热 150 帧，随后要在总计 12 秒内取满 1500 帧。机器较慢时调整生成脚本里的 `max_seconds`，必要时也提高 `--timeout`。

## 测量

`measure` 的单步默认预热 200 帧、测量 600 帧、限时 60 秒。垂直同步默认关闭。`Bench.java` 在测量期间将帧率设置从 60 调到 260，结束后恢复。请一并查看 `throttle` 和原始帧时间。

- `frame_ms` 是相邻两帧的时间间隔，`render_cpu_ms` 是客户端记录的渲染 CPU 时间。两者都以毫秒计。
- `gpu_ms` 取自客户端内置的 `TimerQuery`，覆盖整帧绘制到交换链复制。OpenGL 和 Vulkan 都走该接口。只收录新的计时结果，`gpu_ms.n` 可能少于采样帧数。为 0 表示缺测。
- 轻量场景可能受 CPU 限制，比较 `gpu_ms.p50` 时用同次运行的空场景作对照。`gpu_before` 在 `nvidia-smi` 可用时记录启动前的显卡状态。其他任务会影响均值和 `p95`。

## 着色器兼容测试

[compat.py](compat.py) 比较原版资源包核心着色器的合成效果。这里没有加载 Iris 光影包。准备[依赖](../../requirements.txt)中的 NumPy 和 Pillow，按[构建说明](../../docs/zh-CN/building.md)生成 `composer/build/libs/ModelCore-Composer.jar`。`MODELCORE_CLIENT_JAR` 指向与 `MODELCORE_RUNTIME` 相同的 26.3 客户端 JAR。

`--pack` 目录需要 `ModelCore.zip`、`ModelCore-module.zip` 和至少包含 3 个模型的 `models.tsv`，其中至少一个支持 GUI。保留同批 `models-report.json` 供混合包区分菜单与世界条目。可用 `--libraries` 指定客户端库目录做编译验证。

```text
python -B -X utf8 tools/client/compat.py --pack dist --output "$work/compat" --backend opengl
```

默认依次运行 `vanilla`、`ours`、`hud`、`hud+`、`heads`、`heads+` 共 6 组。`--baseline` 指向旧版构建目录，增加 1 组。每个 `--other` ZIP 增加 2 组，请使用不同且不与内置组重名的文件名。`--only` 可限制启动的组，缺少对照时会跳过对应比较。打开 `compat.json` 核实 `failed` 为空且 `rows` 包含所需对照。每行依次给出两组名称、图片名、不同像素数和 RGB 最大通道差。不同像素数应为 0，`-1` 表示尺寸不符或缺图。

| 比较 | 要求 |
|---|---|
| 原版 / 本包 | 文字、阴影、字体、头像、标题、告示牌、物品、附魔、描边、玻璃、展示实体等画面相同 |
| 第三方包 / 接入后的第三方包 | 同上，第三方的特效保持不变 |
| 本包 / 接入后的第三方包 | 模型画面相同 |
| 本包 / 旧版 | 截图文件名和 RGB 全部相同，缺图会失败 |
| 每次运行的重载前后 | 相同 |

- 没有接入的一侧装上同样的模型与贴图，只去掉着色器。图集布局不同时，附魔光效的相位和缩小贴图的取样本来就会改变。
- 第三方样本来自 [tests/shaderpacks.py](../../tests/shaderpacks.py)，由本项目编写。`--other` 的资源包只读取，在副本上接入。它自己原有的日志警告不算失败，接入后新出现的才算。
- 水会流动，不参与逐像素比较。附魔光效的速度设为 0。

## 已知问题

- 早期 Windows 测试机上，原版客户端约一半的启动曾在资源加载时以 0xC0000005 静默退出，在未加载自定义包时也出现过。调试器里看到的是 JIT 代码在 shaderc 编译线程上写栈下方 8 页处时出错，推断是深栈与 HotSpot 影子区冲突。`run.py` 加了 `-XX:StackShadowPages=38`，之后 27 次启动没有再出现，重试只是后备。
- 暗角默认关闭，因为它的亮度逐刻渐变，两次截图会不同。需要时在 `options` 写 `"vignette": true`。
- 要复现插件界面，请提供等价的标题或对话框 JSON。单人世界没有插件处理自定义点击。
