# 单窗教学与三维标注

[English](README_EN.md) · [课程配置](classroom.yml) · [中文词典](i18n/zh_cn.yml) · [上游源码对照](REFERENCE.md) · [正式教学 API](../../../docs/zh-CN/scene-tutorial.md)

这是独立的 **Minecraft Java 26.3 测试工程**。在一个六行箱子中演示齿轮、压头、工件和车门把手。打开后通过第 22 槽更新姿态、镜头、挂点、引线和横排文字，切换说明无需重开箱子。显示只需要原版客户端和配套资源包。正式 ModelCore 不加载 `LiveGui.jar`，不会读取本目录的 YAML，也没有注册 `/liveqa`。

## 在共享测试端试用

在仓库根目录执行。准备 JDK 25 并设置 `JAVA_HOME`。按[共享测试端说明](../../../docs/zh-CN/qa.md)准备 Paper 26.3、`qa/runtime/26.3/runtime.json` 和 `qa/client/classes/classpath.arg`。选择空闲、可恢复的本地工作区，先保留配置、存档、插件和玩家物品。每次构建用新的输出子目录。

```powershell
$lesson = 'tools/experiments/ponder'
$runner = 'tools/experiments/live_gui'
$root = 'build/lesson-qa'
$out = "$root/captions"
python -m pip install -r "$lesson/requirements.txt"
.\gradlew.bat :modelcore-cli:jar :modelcore-api:jar :modelcore-plugin:jar
python -B "$lesson/fixture.py" $root
python -B "$runner/compile.py" $out --lesson
python -B "$lesson/pack.py" $out --data "$root/data"
python -B "$lesson/cases.py" $out
```

1. `fixture.py` 只处理示例副本。将 `$root/data` 的完整制品和匹配的 ModelCore 插件[部署到测试服](../../../docs/zh-CN/configuration.md)，仅在该测试环境中留空 `settings/pack.yml` 的 `converter.resource-pack.url`。
2. 停服时把 `$out/LiveGui.jar` 放入测试服的 `plugins/`，把同批 `live.zip` 与 `catalog.json` 放在 `plugins/LiveGui/`。测试插件在回环地址的 29739 端口分发实验包。由本机测试玩家 AuditA 或 AuditB 以测试权限操作，等待资源包加载完成。记录用的 `Readback.jar` 仅供可选的 OpenGL 采样器使用。
3. 在游戏内执行 `/liveqa guide gears 40 fixed`。槽 36–44 分段跳转，45–53 依次控制左转、转动、缩放、暂停或继续、说明位置、上一关键帧、下一关键帧、重播和关闭。以下命令在同一窗口中执行。

```text
/liveqa guide mode near
/liveqa guide mode dual
/liveqa guide locale en_us
/liveqa guide key live.speed rpm=274 gear=2
/liveqa guide style readout
/liveqa guide locale auto
/liveqa guide use press 20 fixed
/liveqa guide use door 0 fixed
/liveqa guide play
```

4. 自动采集可执行 `python -B "$runner/run.py" $out rehearsal "$out/cases/rehearsal.json" --fps 60 --names-only` 和 `python -B "$lesson/measure.py" "$out/rehearsal"`。`--capture vanilla` 关闭附加像素读回，仍使用输入自动化。`tracking` 用独立表面标记量跟随误差。`movie` 采集后用 `python -B "$runner/video.py" "$out/movie" ffmpeg` 生成静音录像。每个用例使用不同的输出名。
5. 结束后停服，移出实验插件与实验包，恢复原配置、存档、玩家数据和资源目录。这套物品着色器只供测试。勿与其他改写同一着色器入口的包混用。

## 编排与文字

修改 [classroom.yml](classroom.yml)、词典或字体后重新生成实验包与目录并一起部署。`style`、`locale`、`key`、`message` 和 `seek` 可在运行时更新已有资源。

| 需要控制的内容 | 配置与取值 |
|---|---|
| 动画和镜头 | `model`、`clip`、`clipTicks`、`range`、`duration`、`wait` 和三个 `keys`。`camera` 内的 `rootYaw`、`pitch`、`scale`、`offset` 控制基础构图，`yaw` 以 5.625° 为一步，`zoomStep` 为 0–7 |
| 目标和时间 | `cues` 从第 0 刻开始。`from` 包含起点，`until` 不含终点。`target` 可以是 `bone:output_gear` 或 `visual:handle`，`offset` 为局部偏移。`fadeTicks` 控制过渡 |
| 提示形式 | `fixed` 为固定侧栏，`near` 靠近目标，`number` 显示编号，`independent` 使用独立说明，`dual` 通过 `companion` 和 `short` 配对。`line` 只留引线，`"off"` 用于对照 |
| 高亮与引线 | `highlight.mode` 可用 `"off"`、`tint`、`dim`、`outline`，配合 `color`、`strength`、`width`。`lineColor`、`lineWidth`、`route`、`icon`、`radius` 控制直线或折线及圆环、菱形、圆点或无图标 |
| 文字 | `base` 提供默认值，`styles` 局部覆盖。`font` 选择字库。`scale` 作用后标题 6–16、正文 6–14 逻辑像素。可分别设置 `titleSize`、`bodySize`、颜色、对齐，另有 `tracking`、`leading`、`shadow`、`snap`、`textAlpha`、`maxLines` 和 `reserveDigits` |
| 说明框 | `area` 的右、下边界不包含在内。`width`、`height` 为 0 时自适应。`minWidth`、`maxWidth`、`padding`、`margin`、`offsetX`、`offsetY`、背景色与透明度、边框均可调。`texture` 加 `slice` 用于定宽高的九宫格背景 |

画布为 162×90 逻辑像素。固定侧栏位于 `[83,12,162,79]` 内，预留顶部、提示和进度区。就近说明使用预计算避让表，双框为指定的两条提示。引线覆盖在几何之上，可能穿过其他部件。当前上限为两个 512×400 以内的 Ray 数据图、511 种显示组合、每种语言 255 份布局、每课 1–254 刻。

### 翻译、占位符和超长说明

箱子标题和按钮使用资源包翻译键。Ray 文字按玩家选择地区、基础语言、默认语言，再回退课程原文，最多编译四种语言。`localeKey` 下可配置 `name`、`body`、`short` 和 `hint`。手动切换课程语言不会改动原版客户端语言。固定侧栏的动态模板可用 `liveKey` 与 `args`，就近、独立和双框使用预编译文本。参照 `stroke` 课程与[英文词典](i18n/en.yml)。

```yaml
# 课程配置
placeholders:
  papi: true
  fallback: '?'
  refreshTicks: 10
```

```yaml
# 词典内的条目
live:
  speed:
    name: '{part}'
    body: "转速 {rpm} RPM\n齿轮 <arg:gear>"
  external:
    name: '{part}'
    body: "转速 %mcqa_rpm% RPM\n观察者 %mcqa_viewer%"
```

- 可用 `{player}`、`{part}`、`{step}`、`{tick}`、`{lesson}` 和作者参数。扩展变量由可选 PlaceholderAPI 及已安装扩展提供。`mcqa` 来自[独立测试扩展](checks/MeterExpansion.java)。Paper 26.3-175 上 2.12.3 可加载，2.11.6 在初始化阶段解析版本失败。
- 同一轮每个扩展变量只解析一次。缺失或异常时显示回退值，返回值按普通文字处理。`message` 输入不会再次展开变量。外部值在主线程按间隔查询，值不变时复用布局。只有时间参数时，暂停后停止定时刷新。
- 先替换再按实际字宽排版。标题最多一行，正文最多五行，实际还受面板高度和 54 个可见字形限制。固定内容超限会中止构建。动态超长保留能容纳的文字并显示 `…`，英文优先保留完整词，无滚动或自动分页。缺字显示 `?`。用 `reserveDigits` 给数字预留宽度。
- 物品着色器不能直接采样 `minecraft:default` 的字形页。默认按课程和词典提取 Unifont 字符，`extra`、`--chars` 或可重复的 `--text` 补充动态字符。`fonts` 支持 1、2、4、8 位掩码和自备轮廓字库。检查 `sizes.json` 的缺字、去重和实际大小。Unifont 授权随包写入 `font-notices/`。自备字体请先确认分发权限并配置 `license`，`--font` 仅用于本地测量。

[原版字体与上游对照](REFERENCE.md) · [基础单槽实验](../live_gui/README.md) · [独立回归](checks/test_caption.py)
