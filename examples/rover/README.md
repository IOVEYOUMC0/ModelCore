# 林野越野车

[English](README_EN.md) · [示例索引](../README.md) · [原始蓝图](../../blueprints/wayfarers/trail_rover.bbmodel) · [导出设置](../../blueprints/wayfarers/trail_rover.ui.json)

这是默认工程的第四款蓝图。原始文件来自第 12 版，项目文件名和公开 ID 统一为 `trail_rover`。Blockbench 内部工程名、贴图名、UUID、网格和 12 个动作保持原样。只维护根目录下这一份资产。这里存放说明，两个示例插件均从已部署的 ModelCore 读取模型。

## 运行

在项目根目录用 JDK 25 构建。若已部署匹配的默认包，可以直接执行下方游戏命令。输出选择新目录。

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-plugin:jar :modelcore-api:sceneInspectorJar
.\gradlew.bat -p examples/trail-rover-plugin jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project . --output build/rover-demo
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/rover-demo
```

按[首次运行](../../docs/zh-CN/getting-started.md)部署 26.3 混合包和匹配目录。检查器与驾驶插件可以分别安装。只使用默认预览时无需这两个插件。

| 目的 | 入口 |
| --- | --- |
| 查看左门动画 | `/modelcore preview chest trail_rover door_left` |
| 查看世界动作 | `/modelcore world place trail_rover.native drive` |
| 双人查看不同部件 | 安装 [SceneInspector](../../docs/zh-CN/scene-inspector.md)，两人分别执行 `/inspectrover door` 和 `/inspectrover wheels` |
| 手动驾驶 | 安装 [TrailRover](../../docs/zh-CN/scene-motion.md)，在平地执行 `/rover spawn` 和 `/rover ride` |

## 为什么使用第 12 版

原件 892 个方块、4 个座位定位器、34 个分组。隐藏的碰撞盒不进入展示，导出 891 个方块。相比第 11 版，多了独立的 64×32 发光图和更多细节。车身贴图为 512×352。左门稳定路径为 `rover_root/chassis/body/door_l`，门板、车窗、把手和镜子随同一骨骼运动。同名配置的 `visual_components` 按几何 UUID 将它们分别映射到 `panel`、`glass`、`handle` 和 `mirror`。Ray 菜单可以单独选中把手，四者仍共用车门的运动。

`trail_rover` 提供 Ray 菜单，`trail_rover.native` 提供 16 个运动部件与 4 个座位定位器。24 格切换减面，滞回 2 格，4,379 面降到 4,147 面。40 个单面元素只能从一侧看到。导出设置保留 `idle`、`drive`、`wheel_left`、`wheel_right`、`door_left`、`door_right`。导出全部 12 个动作并开放当前运行时骨骼会超出 Native 采样预算。

## 回归

```powershell
$env:MODELCORE_TRAIL_PACK = (Resolve-Path build/rover-demo).Path
.\gradlew.bat :modelcore-plugin:test --tests "*MenuPreviewsTest.sceneComponents*" --tests "*RuntimePipelineTest.realTrailRover*"
python tools/bench/scene_gpu.py build/rover-demo build/rover-visible
```

未指定环境变量时，测试只复制这对蓝图到临时工程。GPU 脚本需沿用[离屏测试环境](../../docs/zh-CN/ray-patch.md)，输出 `comparison.png` 和 `report.json`。见[能力与实测](../../docs/zh-CN/scene-components.md)。

### Java 与 Python 参考编码器的差异

在仓库根目录执行 `python -X utf8 tools/java_equivalence.py --java-dist build/rover-demo --strict`。这个命令还检查其余三款默认模型及服饰。

首次严格比较未通过。早期样本的颜色与混合各有 16 处差异，深度 3 处，法线 2 处，计数有重叠。修正后的四款默认模型都返回 `strictMatch=true`。越野车检查 178 个姿态，姿态和角点最大误差分别为 0.04562 和 0.04624 数据单位。

固定 36,450 条射线、10,634 条共同命中的独立对照中，最后一次修正消除了左右转向各一条 Java 与 Python 的差异，未新增差异。对照未量化的源几何仍有 21 条边缘样本需要关注，原有 23 条。两种编码器通过严格对照不代表逐点复现源几何。详见[性能与回归记录](../../docs/zh-CN/performance.md)。
