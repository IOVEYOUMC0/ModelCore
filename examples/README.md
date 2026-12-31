# ModelCore 示例

[English](README_EN.md) · [主文档](../docs/zh-CN/README.md) · [插件 API](../docs/zh-CN/plugin-api.md)

仓库根目录是默认工程。[四款蓝图](../blueprints/wayfarers/)都有配套选项，构建方式见[首次运行](../docs/zh-CN/getting-started.md)。

| ID | 模型设置 | 用途 |
| --- | --- | --- |
| `post_fox` | [松林邮差狐](../blueprints/wayfarers/post_fox.ui.json) | 预览和步行 |
| `brass_skiff` | [晴空邮艇](../blueprints/wayfarers/brass_skiff.ui.json) | 驱动和巡航 |
| `tide_coffer` | [潮汐秘匣](../blueprints/wayfarers/tide_coffer.ui.json) | 非循环开合 |
| `trail_rover` | [林野越野车](../blueprints/wayfarers/trail_rover.ui.json) | [复杂模型](rover/README.md)、发光贴图、车门与四轮 |

## 场景与工具

| 类型 | 资源或代码 | 从哪里开始 |
| --- | --- | --- |
| 菜单检查器 | [SceneInspector](integration/SceneInspector.java) · [SceneControls](integration/SceneControls.java) | [选择部件和管理个人视图](../docs/zh-CN/scene-inspector.md) |
| 驾驶 | [独立 Paper 工程](trail-rover-plugin/) | [直接使用根工程的越野车](rover/README.md) |
| 独立机器 | [Workshop](machine-plugin/) · [接入类](machine-plugin/src/main/java/example/workshop/Integration.java) | [注册资源](../docs/zh-CN/plugin-resources.md) · [多视口](../docs/zh-CN/preview-controls.md) |
| 双模型场景 | [paired.json](tutorial/scenes/paired.json) | [Blockbench 编辑与导出](../docs/zh-CN/scene-editor.md) |
| 方块墙 | [生成几何](tutorial/BlockGallery.java) · [可选 CE 读取](runtime-extension/CraftEngineCells.java) | [纹理引用和相邻面剔除](../docs/zh-CN/block-structures.md) |
| 冲压与厨锅 | [教学蓝图](tutorial/) · [时间轴](integration/SceneLesson.java) · [插件](integration/SceneExample.java) | [播放、投影、搭建检查](../docs/zh-CN/scene-tutorial.md) |
| 单窗教学实验 | [齿轮、压头与车门](../tools/experiments/ponder/classroom.yml) | [单独构建与验证](../tools/experiments/ponder/README.md)，仅限 26.3 QA |
| 动作复用 | [两个人形骨架](retargeting/) | [重定向和约束](../docs/zh-CN/scene-motion.md) |
| 角色与资源 | [角色工程](roles/) · [Blockbench 插件](../tools/blockbench/modelcore_scene.js) | [CLI、变体、缓存与编辑器](../docs/zh-CN/scene-assets.md) |
| 实体绑定 | [Actor](actor/) · [消费者](integration/ManagedActor.java) | [动画运行时](../docs/zh-CN/animation-runtime.md) |

## 独立小工程

- [三个转盘](sync/README.md)演示多时长、反转、变速、加入、解绑、拖动和累计位移。
- [旋转挂点](runtime-extension/README.md)演示物品与子模型、混合打断、个人外观、弹簧和可选的 CraftEngine 家具。
- [Native 三灯](native-light/README.md)对比亮度下限 0、7、15，并展示同一物品上的普通面和发光面。
- [Pilot](../docs/zh-CN/runtime.md)和 [Signal](../docs/zh-CN/animation-config.md)分别演示几何 LOD 与多轨状态机。
- [调用插件源码](integration/)由 `:modelcore-api:compileIntegrationExamples` 用发布 API JAR 编译。

各工程的目录独立。把 `--project` 指向对应工程，`--output` 指向新的空目录。若同服演示多套资源，先合并互不冲突的目录条目并重新构建。
