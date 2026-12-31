# 教学标注源码对照

以下对照基于 2026 年 12 月 31 日读取的两个 `mc1.21.1/dev` 源码快照。复查时请使用下方链接中的版本。

- [Ponder](https://github.com/Creators-of-Create/Ponder/tree/43a97d70d04de90896d42939a4306aab88c3a185/common/src/main/java/net/createmod/ponder) 于 `43a97d70d04de90896d42939a4306aab88c3a185`。下表 P 从该包起算。
- [Create](https://github.com/Creators-of-Create/Create/tree/c09e7a396d1a979ccd8637fd85551fa54132c33a/src/main/java/com/simibubi/create/infrastructure/ponder) 于 `c09e7a396d1a979ccd8637fd85551fa54132c33a`。下表 C 从该包起算。[gradle.properties 31–33](https://github.com/Creators-of-Create/Create/blob/c09e7a396d1a979ccd8637fd85551fa54132c33a/gradle.properties#L31-L33) 指定 Ponder 1.0.92。没有把两个 HEAD 当作配套发行版，没有运行模组或引入其源码、素材和依赖。

下表省略 Java 后缀。P 的默认目录为 `foundation/`，C 的脚本在 `scenes/`。本地 Java API 在 `plugin/src/lab/modelcore/api/`，例子在 `examples/integration/`，着色器在 `pack/shaders/`。

| 上游方法 | 解决的问题 | 本地实现与行号 | 借鉴 | 单槽载体要验证的部分 |
|---|---|---|---|---|
| C AllCreatePonderScenes 79–82、143–145 | 组件进入教学 | SceneProgram 25–35 | 选择教学和节点分离 | 同窗换场景能否清理旧说明 |
| C KineticsScenes.cogAsRelay 117–157 | 齿轮转向 | SceneLesson 81–97、paired.json 10–59 | 先演示动力接通，再同时指示两根轴，最后设可读关键帧。两段文字各停留 60、100 刻 | 用同台机器的真实齿轮对照，不能把两个独立预览当成接触 |
| C ProcessingScenes.pressing 272–330、337–364 | 工序与观察对象 | SceneProgram 160–185、press.json 20–33 | 机身、下方平台、工件、动作和结果逐步接力 | 切点时高亮、线、文字一并切换 |
| P api/scene/SceneBuilder.idle 106–124 | 编排等待 | SceneTimeline 55–69、132–171 | 排程间隔让已有动画继续，互动停顿冻结时间 | 相机可否独立旋转 |
| P PonderSceneBuilder.PonderOverlayInstructions 261–272 | 独立与联合说明 | SceneProgram 143–170、221–229 | 框选和说明共用一个目标 | 选择实际表面，避免两条路径争抢参数 |
| P element/TextWindowElement.Builder 60–123 | 目标、近置、独立、语言与书签 | SceneAnnotation 8–33、SceneLesson 84–97 | 内容、位置偏好与标记分离。pointAt 保存场景坐标 | 活动骨骼须另行求值 |
| P element/TextWindowElement.render 126–190 | 文字测宽和线 | SceneAnnotation 19–35、gui/viewport.glsl 14–52 | 先投影，按字体宽度拆行，静止时像素对齐。上游一般把框放右侧并画水平线 | 资源包没有 Font 和 GuiGraphics，需校验屏幕内留白、字库与换行 |
| P PonderScene.SceneTransform.apply、sceneToScreen 555–587、620–632 | 3D 到 GUI | ModelScene 92–122、gui_fit.glsl 5–55 | 场景和说明使用同一帧矩阵 | 复用 Ray 的中心、坐标轴、镜头与姿态，单独测偏心标记 |
| P instruction/TextInstruction 17–54 | 生命周期和颜色 | SceneProgram 160–185、gui/selection.glsl 49–71 | 同步显隐、同色。轮廓开关与文字透明度并不完全相同 | 隐藏后残影和切换清理 |
| P instruction/FadeInOutInstruction 5–44、element/AnimatedOverlayElementBase 15–23 | 淡入、保持、淡出 | SceneTimeline 12–21、108–114 | 上游停留期外另加两侧各 5 刻，二次曲线 | 按绝对时间求值，跳入和暂停仍可读 |
| P instruction/KeyframeInstruction 7–28、PonderScene 349–352 | 可读书签 | SceneTimeline 61–69、93 | 延后型在上游加 6 刻，本地选择稳定画面 | 关键帧不能落在初始透明帧 |
| P PonderScene.renderScene、renderOverlay 261–287 | 层级 | gui_fragment.glsl 29–57、gui/model_fragment.glsl 1–23 | 模型先画，屏幕空间叠加说明 | 提示线可越过几何，不能据此声称真实遮挡 |
| P ui/PonderProgressBar.onClick、getHoveredKeyframeIndex 56–96、128–157 | 进度导航 | SceneTimeline 93、152–165 | 区间选取前一书签，起终点独立 | 原版箱子按槽位分段，不能读逐像素鼠标 |
| P ui/PonderUI 466–485、513–520、546–570 | 暂停、回退与重播 | SceneTimeline 152–174 | 上游检查模式停止推进，舒适阅读降速，倒跳先重启场景 | 本地保留直接求值，玩家暂停与教学等待分开 |
| P PonderScene.begin、tick、seekToTime 219–246、299–338 | 恢复状态 | SceneTimeline 108–114、132–158，SceneProgram 132–135 | 上游重建后只向前补 tick | 本地不重放一次性事件，对照同刻画面与输入次数 |

## 26.3 渲染边界

核对本机 26.3 客户端源码。路径从 `net/minecraft/client` 起算。

- `renderer/GlobalSettingsUniform.java` 的 update 写入取模 24000 后加部分刻的时间。服务器时钟与渲染帧不相等。
- `renderer/item/CuboidItemModelWrapper.java` 的 update 会逐个读取颜色源，颜色进入模型缓存身份，动画面标记可使其重绘。`color/item/CustomModelDataSource.java` 的 calculate 按索引取不透明 RGB。
- `renderer/state/gui/GuiItemRenderState.java` 的 calculateOversizedItemBounds 用变换后的包围盒分配逻辑矩形。`gui/render/pip/OversizedItemRenderer.java` 的 renderToTexture 与 textureIsReadyToBlit 决定偏移与缓存。画到离屏纹理外的部分不会跟随槽位一起出现。
- 本地 `compiler/src/lab/modelcore/compiler/RayTile.java` 142–187、211–240 维护图元选区、几何骨骼、运动实例、局部枢轴。`scene.glsl` 选择时间窗，`pose.glsl` 解码刚体和仿射轨道，`trace.glsl` 109–134 用逆变换求交。[project.glsl](project.glsl) 用同一帧的正向姿态计算引线起点。

## 原版字体和单槽文字

| 核对位置 | 26.3 客户端行为 | 本项目的处理 |
|---|---|---|
| `assets/minecraft/font/default.json`、`font/include/default.json`、`font/include/unifont.json` 和资源索引 34 | 默认字体使用多个提供器，实际选择取决于资源包顺序和语言选项 | 原版箱子标题和按钮继续使用翻译组件，由客户端排版 |
| `gui/font/FontManager.java` 209–226、`FontSet.java` 137–185 | 按选项重载提供器，按码点查询、缓存并延迟烘焙字形 | 服务器不能预先取得某位玩家的实际缓存页和坐标 |
| `gui/font/FontTexture.java` 21–33、`glyphs/BakedSheetGlyph.java` | 256×256 的 R8 或 RGBA8 字形页，绘制时才知道页和 UV | [typeface.py](typeface.py) 提取独立字形子集。运行时按本包内的索引访问 |
| `gui/render/GuiRenderer.java`、`shaders/core/text.vsh` 与 `text.fsh` | 生成字形绘制状态，按每次绘制绑定 `Sampler0`。物品和字体使用不同纹理 | [native.glsl](native.glsl) 只做单独的静态标题位置对照。Ray 物品着色器不能查询客户端字体页 |
| `multiplayer/ClientPacketListener.handleOpenScreen` 和 `handleContainerSetSlot` | 前者把标题传给新建菜单，后者更新槽位内容 | 保留原版标题。动态说明通过单个物品上的颜色数据传入 [ink.glsl](ink.glsl)，不需要重建菜单 |

默认、强制 Unicode 和玩家自定义字体包都做了原版标题实机对照。原版标题可以移到侧栏，字体变化也会改变字宽和相对位置。物品数量可更新数字，但锚点固定，会挤占文字区。独立字库可更新多行文字，字形不随玩家字体包变化。两条路径的适用范围见[使用说明](README.md)。

## 从上游设计到实机检查

- 投影和提示层分别由 [project.glsl](project.glsl) 和 [overlay.glsl](overlay.glsl) 实现。固定框、邻近框、独立提示和双框共享同一个时间轴。首尾、倒放和等待状态均可直接求值，按槽位选择进度。
- [Layout.java](Layout.java) 使用公开的 SceneAnnotation 布局能力。[Glyphs.java](Glyphs.java) 给预编译与运行时路径提供统一字宽、断行与省略逻辑。[LessonPlugin.java](LessonPlugin.java) 为每位玩家保存独立状态。
- [measure.py](measure.py) 在真实窗口逐帧测量独立表面标记和引线圆环。偏心齿轮、压头和把手共 1,334 帧，全部可测，运动帧的中心距离 P95 为 0.247、最大 0.275 个 GUI 逻辑像素。独立服务端采样对照在切换目标时可读到上一个样本，不能替代同帧投影。此结果仅覆盖该组 26.3 测试模型、视角和分辨率。
