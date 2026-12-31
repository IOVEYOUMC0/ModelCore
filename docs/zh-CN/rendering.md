# 选择渲染后端

[English](../en/rendering.md) · [文档目录](README.md)

菜单里的松林邮差狐用 Ray。玩家可能开启第三方光影时，给世界展示另备 Native。Mesh 仅用于几何实验，当前双后端实测没有画面。26.3 的 `mixed` 允许按模型选择后端，每个条目只生成它声明的输出。

| 用途 | Ray | Native | Mesh（实验） |
|---|---|---|---|
| 模型目录的三维 GUI | 支持 | 无 | 无 |
| 手持、物品栏、物品展示框、掉落物和世界展示 | 支持 | 支持 | 可编译，显示未通过 |
| 盒子、三角面、旋转和剪切 | 支持 | 仅能表示成原版元素的盒子 | 静态几何 |
| 骨骼动画 | 客户端采样 | 世界中可选刚体分组 | 无 |
| 贴图动画 | V5 按贴图设置帧率，可烘焙插值 | 原版 PNG 动画时钟 | 静态材质 |
| 光照 | 定向、环境、自发光，含逐面发光 | 定向光与[逐元素发光下限](models.md#native-light) | 与 Ray 相同 |
| 发光描边 | 默认动作时钟 | 原版物品轮廓 | 实际几何 |
| 世界绘制依赖 ModelCore 核心着色器 | 是 | 否 | 是 |

模型能力写入 `models-report.json`，可用 `/modelcore catalog info post_fox` 查询。Python 参考实现提供 `backends.capabilities(name)`。选择纯 Native 时，按[目标版本](building.md#targets)生成 `native-only` 完整目录。它拒绝非 Native 条目，保留轨迹、报告和回执。CLI 的 `native` 子命令只导出物品资源包，省去 Ray 数据头、Mesh 描述符和依赖核心着色器的 GUI、试衣间。

[玩家偏好](commands.md)只影响使用该选择的预览。客户端开启光影时可手选兼容模式。部署前先检查所需的 Native 变体和静态缩略图。对照试验中同一交叉夹具的 Native、Ray 分别覆盖约 4.90%、4.94% 画面。Mesh 载体到达后在 Vulkan 和 OpenGL 下都未看到几何。不要把空画面的耗时用于选型。

## 按渲染路径排查

先用 `/mcore admin paths` 确认工程和发布目录，再用 `/mcore admin status rendering` 查看生效的传输通道、合包大小、距离和 Native 采样设置。更改 [settings/rendering.yml](../../plugin/src/settings/rendering.yml) 中的全局距离或采样设置后重启。可在[共享测试服](qa.md)让两名玩家站在不同位置对照。

| 现象 | 检查位置 |
|---|---|
| 菜单与提示卡的构图或选区不同 | [MenuCarrier](../../plugin/src/lab/modelcore/render/menu/MenuCarrier.java) 负责视口、相机、动画相位与选区编码。[PreviewSprites](../../plugin/src/lab/modelcore/render/menu/PreviewSprites.java) 只在同一批资源内复用无染色组件和缩略图 |
| 某一名玩家看不到模型 | 先核对区块和资源包就绪状态，再查[发包范围](configuration.md)与 [DeliveryPolicy](../../plugin/src/lab/modelcore/render/packet/DeliveryPolicy.java)。半径和高度按模型原点判断，只有已显示的连接享有退出余量。Bukkit 实体走服务端追踪 |
| 模型还在但刷新频率降低 | [ViewerPlan](../../plugin/src/lab/modelcore/ViewerPlan.java) 按连接和重要性分配预算。分组 Native 的[采样与休眠](../../plugin/src/lab/modelcore/render/motion/MotionSettings.java)单独生效。[近远姿态缓存](../../plugin/src/lab/modelcore/render/motion/NativePoseFrame.java)会在父变换改变时重建展示变换 |
| 改了着色器，两个构建入口效果不同 | Java 和 Python 都从[相同清单](../../pack/shaders/includes.txt)打包。修改菜单相机、视口、光照、选区时查看 [gui/](../../pack/shaders/gui/)，世界定位看 [world/placement.glsl](../../pack/shaders/world/placement.glsl)。新增包含文件时同步登记并重建完整资源包 |

<a id="shader-box"></a>

## 开光影后只剩盒子

如果菜单里能看到模型，放到世界里却只剩一个盒子，先关掉光影再试。关掉后恢复正常的话，检查这个模型有没有生成 Native 版本。两边都异常时，先检查玩家实际启用的 ZIP、资源包顺序和[版本](compatibility.md)。

1. 仓库的[松林邮差狐蓝图](../../blueprints/wayfarers/post_fox.ui.json)已启用 `"native_variant": "motion"`。直接构建默认工程可得到 `post_fox` 和 `post_fox.native`，无需在画廊重复登记。
2. 若用独立空工程，把 [post_fox.bbmodel](../../blueprints/wayfarers/post_fox.bbmodel) 复制到 `blueprints/post_fox.bbmodel`，旁边新建 `post_fox.ui.json`，写入下面的完整内容。其中 `native_frames` 可省略。
3. 以 26.3 `mixed` [构建](building.md)，按[部署说明](configuration.md)发布完整目录，更新玩家资源包并确认加载。只复制 `models.tsv` 会丢失刚体轨迹。重新开启光影后执行下方命令，确认出现摇动尾巴的邮差狐，再清场。

```json
{"import_clips":["idle"],"native_variant":"motion","native_frames":10}
```

```text
/modelcore catalog info post_fox.native
/modelcore world place post_fox.native idle
/modelcore world clear
```

服务端收不到光影开关。插件可在创建前用 `worldModel` 请求 `ModelDisplay.Renderer.NATIVE`，缺少资源时结果为空。要按玩家选择，参阅[世界展示](world-displays.md)。原版对照和八款光影的设置见[兼容性](compatibility.md)。

## Native 的几何和动画

`"backend": "native"` 把几何还原成原版物品的 `from`、`to` 和旋转中心。26.3 的每个立方体可用一组 Euler 旋转。Java 在缩放前将源半边长下限设为 0.003 作者像素。静态贴图裁剪后向外扩展 2 个纹素并重算 UV，原版面不使用自定义模型数据的染色下标。贴图可按 90° 转动。动态贴图要有外部 PNG 及同名 `.png.mcmeta`。单面飘带从背面消失时，检查[双面平面选项](models.md#单面贴图的装饰) `native_double_sided_planes`。

三角面、镜像或负行列式、剪切、不能分解的骨骼旋转或缩放、纯环境光照和 `world.stretch` 无法按原样导出。先定位诊断中的节点，拆为正缩放的刚体盒子，或让原模型走 Ray。静态导出无需动作时明确选择 `"animation":"static"`。

开启 `native_motion` 后，`NativeMotion.plan` 以首次可见姿态为基准，比较所有所选动作中的相对变换和显隐变化。导出器会拒绝不能表示的隐藏状态。同动的盒子可以共用一个 `ItemDisplay`，分支多时可能接近每块活动骨骼一个。每个动作的各组共用一条时间轴。Python 参考入口为 `native_dynamic.plan(model, motions, options)`。

- `PARTS` 用多部件插值。近景动作优先使用。默认每个模型最多 64 个部件，24 格内每 2 刻更新一次，到 48 格每 4 刻一次，再远暂停更新，切换处有滞回。
- `FRAMES` 在 26.x 将符合条件的常速闭合循环烘焙为单实体离散帧。暂停、变速或不适用时退回分组。几何层仍需绘制，流量降幅不能换算成[帧率提升](performance.md)。
- `RAY` 可供同一发包展示的兼容玩家选用，要求 26.3 双输出和可用的核心着色器。额外表示也占用配额。

`display-transport` 控制发送方式。`auto` 依次尝试 CraftEngine、Paper 发包和 Bukkit 实体。发包模式按区块、加载确认和可见性筛选玩家，新玩家收到完整状态，之后只发变化和必要的插值触发。短位移发增量，大位移同步绝对坐标。相邻模型可合并提交，离开时按模型发移除列表。每个连接仍要接收数据。

Paper 主线程按世界处理到期队列。真实实体查询追踪者，发包模式逐刻检查观察者，没人看时跳过完整姿态更新。动作逻辑时钟由同一展示的观察者共享。骨架、动作、相位和父变换相同的相邻实例可以共用只读姿态。见[配额、显隐和回收](world-displays.md)。

## Ray 的颜色、深度和描边

[界面](dialog.md)和世界载体把动作状态放进颜色通道。着色器识别标记，读取姿态和纹理，在 BVH 空间索引中查找射线交点，输出实际表面的颜色和深度。[世界片元程序](../../pack/shaders/world_fragment.glsl) 的分层路径最多采样 6 层，按透明度合成，用 4×4 Bayer 阈值选择深度。遇到透明面消失先简化相互遮挡的面，再比较不同观察角度。

26.3 的 `ItemFeatureRenderer.prepareOutlineSubmit` 用描边色覆盖物品染色。描边程序只拿到位置、颜色和 UV0，无法恢复 24 位动画状态。Ray 轮廓按动作 0、默认速度、起始刻 0 绘制。暂停、变速、切换动作后可能错位，同步描边优先用 Native。

## Mesh 如何还原顶点

[光栅程序](../../pack/shaders/raster.glsl) 每面使用 4×6 纹素。南面和东侧基准面的 2×2 UV 分别落在左上描述块和右上基准块。描述符含 16 位签名、2 位模型光照和两个有符号 3 位偏移，指向 2×2 顶点记录。记录保存三个有符号定点坐标、有符号 11 位纹理坐标差和三个有符号字节的归一化法线。普通物品在签名检查处退出。

两面共 8 个顶点已带有 CPU 烘焙的物品、展示实体、旋转、平移和非等比缩放。顶点程序从 UV 识别角色，用中心化最小二乘恢复仿射变换，用逆转置变换法线，保留普通投影。源负缩放先修正绕序，载体行列式为负时交换对角顶点。镜像只做过离屏检查，公开展示 API 拒绝负缩放。

顶点阶段需要 `GL_KHR_shader_subgroup_basic` 和 `GL_KHR_shader_subgroup_ballot`。子组大小为 8–128，每个元素的 8 个顶点要占连续通道。程序检查角色、光照、有限值、条件和拟合残差，避免依赖 `gl_VertexIndex`。Composer 在 `#version` 后补 `enable` 并去重，遇到显式 `disable` 会拒绝。缺少扩展时会裁掉 Mesh 载体。驱动对顶点的排列仍需逐设备验证。

Mesh 使用与 Ray 相同的顶点颜色标记，材质色单独计算。定向光使用存储的法线和白色材质，环境光保留光照贴图，发光模式使顶点和光照项为白色。原版片元收尾处理染色、叠加、雾和 `ColorModulator`。

## 光影实验和技术参考

Iris 接管世界物品程序时，普通实体程序可能把代理纹理乘以颜色，阴影也只得到盒子。Complementary Reimagined r5.10 和 BSL 10.1.10 的 `gbuffers_entities.glsl`、BSL 的 `gbuffers_entities_translucent.glsl` 以及两者的 `shadow.glsl` 都缺少 Ray 求交。适配需分别处理主通道、深度、法线、材质、透明和阴影。Mesh 还需要顶点和描边路径。

从仓库根目录用 Python 生成独立的测试光影包，请指定未使用的输出名。在 Iris 中选择它，同时加载正常的 ModelCore 资源包。

```text
python -B -X utf8 tools/iris_ray.py ModelCore-Ray.zip
```

[示范程序](../../tools/iris_ray.py) 只处理 V5 Ray 世界实体和地面阴影。`frameTimeCounter` 使用客户端本地时钟，重载后循环和贴图可能重启或漂移。比较时固定暂停相位。服务端定时起播、`ONCE` 和 Mesh 均未接入。其他光影包需要各自适配。客户端扩展可以另行研究，原版路径无需安装它。

- Iris 26.3 分支 `671a5c87747d33983d7ed659461a64f46dfcb1f0` 的 `IrisRenderingPipeline.shouldOverrideShaders`、`MixinShaderManager_Overrides`、`IrisPipelines` 用于追踪物品与阴影分流。实测的 Iris 1.11.7 单独记录。
- 无观察者跳过更新参考 BetterModel `16bd997cf066d184bd9da1dc0de215bdad2feec9`。历史 `javap` 记录中，ModelEngine R4.2.0 的 `DisplayRendererImpl` 按渲染骨骼条目创建展示，`ActiveModelImpl.tick()` 无追踪时跳过动画，`DualTicker` 分开同步和异步工作。这里只比较调度思路，ModelCore 自行实现发送和生命周期管理。
