# Render Backends / 渲染后端

This document describes the implementation in the 26.3 source tree. A backend record is also
written to `models-report.json` and can be queried from Python with
`backends.capabilities(name)`.

本文以 26.3 当前源码为准。`models-report.json` 会写入后端能力，Python 开发者也可调用
`backends.capabilities(name)`。

## Capability matrix / 能力表

| Capability | Ray | Mesh (experimental) | Native |
|---|---:|---:|---:|
| Java catalog GUI preview | Yes | No | No |
| World item, hand, frame, ground and inventory carriers | Yes | Yes | Yes |
| Arbitrary box, triangle, rotation and shear | Yes | Yes | No |
| Skeletal animation | Yes | Not yet | Experimental rigid cuboid groups only |
| Texture flipbook clock | V5 per-book FPS, opt-in interpolation baking | Static materials only | Vanilla PNG animation clock |
| Directional / ambient / emissive lighting | Yes | Yes | Directional only |
| Per-face emissive | Yes | Yes | No |
| Vanilla outline carrier | Default clock only for Ray¹ | Yes | Uses the normal vanilla item model |
| Core shader required for world drawing | Yes | Yes | **No** |
| Works when Iris replaces ModelCore core programs | No | No | Native item geometry tested with eight packs |

¹ On 26.3, `ItemFeatureRenderer.prepareOutlineSubmit` replaces the per-item tint with the
outline color. The outline shader receives position, color and UV0. It cannot recover the 24-bit
animation state from this pass. The Ray outline uses clip 0 at default speed and start tick 0.
For synchronized glow during pause, speed changes or clip switches, use vanilla Native geometry.

26.3 的发光描边通道会覆盖物品的动画颜色标签。Ray 描边只能使用第一个动作、默认速度和零起点，
自定义播放时钟与描边可能错位。需要暂停或切换动作时同步描边的场景可选用 Native 几何。

A local Minecraft 26.3 client with Iris 1.11.7 and Sodium 0.9.2 displayed Native lantern and
Manta multi-entity playback under
Complementary Reimagined r5.10, BSL 10.1.10, Complementary Unbound r5.10.1, Photon 1.4,
Bliss 2.1.2, Sildur's Vibrant 2.03, MakeUp UltraFast 9.6b and Solas 3.10. Every pack
reported `selected=true` and `fallback=false`. Bliss needed `TRANSLUCENT_ENTITIES` for the
alpha strip against the sky. Solas needed `SHADOW_ENTITIES` for the ground shadows.
See [paired captures](compiler/iris-options.jpg) and [all eight packs](compiler/iris-native.jpg).

本地原有 1 个光影包，另从 Modrinth 获取 7 个。8 个包都能看到 Native 灯笼和 Manta 运动。
Bliss 的半透明实体、Solas 的实体投影需要单独设置。详见[实机测试和限制](compiler/JAVA7.md)。

## Mesh protocol / Mesh 协议

Mesh geometry lives in a 4×6 texel block per face. Each carrier element exposes two faces:
a primary south face samples the upper-left 2×2 descriptor block and an east basis face samples
the upper-right 2×2 texels. Each primary descriptor contains:

- an exact 16-bit signature;
- the model-wide lighting mode in two bits;
- signed 3-bit X and Y offsets to a 2×2 vertex record.

The carrier model uses 2×2 UV rectangles over those descriptor and basis blocks. Vanilla assigns
one UV corner to each vertex. The shader never reads `gl_VertexIndex`. The eight vertices carry
the three-dimensional CPU-baked affine pose, including ItemModel,
ItemDisplay, rotation, translation and non-uniform scale. A centered least-squares fit recovers
that affine transform, applies its inverse transpose to the authored normal, and maps the stored
model-space vertex through it. A negative determinant swaps opposite output corners to retain
authored winding.

每个 Mesh 面占一个 4×6 纹素块。载体元素包含主南面和东侧基准面，分别用 2×2 UV 采样
描述符与基准块。八个顶点共同携带 CPU 已烘焙的 ItemModel、ItemDisplay、旋转、平移和非等比
缩放矩阵。着色器通过带中心化的最小二乘恢复该仿射矩阵，用逆转置变换法线，再把模型空间
顶点映射到 CPU 姿态空间。负行列式会交换对角输出顶点以保持绕序。主面顶点仍只读取一个描述符
和四个记录纹素，普通物品在签名检查处即退出。

Vertex records contain:

- three raw ItemModel-space coordinates in signed fixed point;
- an 11-bit signed texture-coordinate delta from the descriptor;
- a normalized face normal in three signed bytes.

The carrier geometry submitted by Minecraft is already CPU-transformed by the ItemStack render
state. Mesh inference uses that actual incoming vertex space rather than assuming that all
ItemDisplay transforms remain in `ModelViewMat`. Camera projection remains in the ordinary
`Projection * ModelViewMat` path.

Model-space negative scale reverses face winding before normals are stored. A negative determinant
in the CPU-baked carrier affine also swaps output corners. The public world options still reject
negative display scales, but the Mesh inference path was tested off-screen with a mirrored CPU
matrix.

The pose fit requires vertex-stage subgroup ballot/broadcast. Mesh-enabled packs declare
`GL_KHR_shader_subgroup_basic` and `GL_KHR_shader_subgroup_ballot` to `item.vsh` and the outline
vertex program with `enable`, not `require`, and cover subgroup sizes from 8 through 128.
Composer inserts missing declarations after `#version`, preserves existing declarations,
deduplicates repeats and refuses explicit `disable`. Without the extensions the pack still
compiles, but signed Mesh carriers are clipped instead of showing tiny proxy boxes. Ray and Native
do not require subgroup operations. Each carrier element must occupy eight consecutive subgroup
lanes, as vanilla baked quads do.
The explicit UV signatures identify primary and basis vertices; no `gl_VertexIndex` arithmetic is
used to derive the model face. Active roles, lighting agreement, conditioning, finite inputs and
least-squares residual are checked before geometry is emitted. Driver lane ordering remains a
device contract, so Mesh stays experimental.

## Lighting and material color / 光照与材质色

Ray and Mesh both carry the Ray server tag in vertex `Color`. Mesh never treats that tag as
material colour. Directional lighting uses the stored normal and white material colour, ambient
lighting keeps the sampled lightmap, and emissive mode writes white lightmap/vertex terms.
Item dye/overlay, fog and `ColorModulator` remain in the vanilla fragment epilogue. The Mesh
outline path submits the same real vertices and does not ray-trace the old proxy shape.

## Native backend / Native 后端

`backend: "native"` folds the unified IR back into ordinary Minecraft item-model elements. Each
unrotated `from/to` box may carry one 26.3 Euler cuboid rotation around its pivot. Static textures share a packed sprite. Animated textures retain their own vanilla schedules and face UV quarter turns. It refuses:

- triangles;
- bone rotation, scale or shear that cannot become one cuboid rotation;
- mirrored or negative-determinant elements;
- emissive faces;
- animated textures without an external PNG and `.png.mcmeta` pair;
- `world.stretch`;
- non-directional lighting and animation outside the opt-in rigid group path.

Java packs the cropped static artwork with two texels of edge extrusion. Native model faces omit custom-model-data tint indices.

`backend: "native"` 接受静止盒子以及 26.3 方块元素支持的 Euler 旋转、UV 四分之一转和多材质。
无法准确表示的三角面、骨骼旋转缩放、剪切、镜像负缩放和发光面都会
明确拒绝。[外部动画贴图](../MODEL_OPTIONS.md#外部-png-动画) 由原版图集播放。静态贴图保留原始像素并外扩两纹素边缘，减少 mipmap 串色。

The Java reader clamps source half extents to at least 0.003 author pixels before rescaling.
Native item faces are front-facing. For a two-sided decoration with only one textured face,
see [native_double_sided_planes](../MODEL_OPTIONS_EN.md#decorations-with-one-textured-face).
原版物品会剔除背面，只有一面贴图的装饰可选用[双面输出](../MODEL_OPTIONS.md#单面贴图的装饰)。

Use `java -jar cli/build/libs/ModelCore-CLI.jar native --project PROJECT --output native.zip` to generate a ZIP that
contains no core-shader override. The static sprite is cropped to the padded artwork and UVs are rebased,
removing Ray headers, geometry/animation tables and Mesh descriptors. The archive deliberately
omits the glyph GUI and Wardrobe preview, which depend on ModelCore core shaders.

For a complete server directory whose client ZIP is Native-only, use
`java -jar cli/build/libs/ModelCore-CLI.jar build --project PROJECT --output build/native-only --profile native-only`.
The profile rejects non-Native gallery entries, keeps the report, Native tracks and receipt, and is
also available to the plugin converter as `converter.profile: native-only`.

## Dynamic native / 动态 Native

The Java compiler exports a validated rigid-motion report. Each distinct rigid motion group uses
one ItemDisplay on the client. Static or co-moving cubes can share that display.
Each clip stores one shared timeline with a transform per group. During playback the server updates
only moving groups. A display retires when a physical part is removed, its world or chunk unloads,
its rig or resources change, or the owner plugin disables.

This reduces entity count when many cubes share a rigid body, but hierarchy branches can approach
one entity per moving bone. Each entity costs an item display spawn, transformation updates,
client interpolation, culling and network traffic.

`native_dynamic.plan(model,motions,options)` remains the Python reference. The Java planner
`NativeMotion.plan` compares each bone's transform relative to its first visible pose across all
selected clips, including visibility transitions. The exporter rejects unsupported hidden bones,
reflection, shear, non-decomposable scaling and emissive materials with diagnostics.
The default policy allows 64 displays, updates every 2 ticks within 24 blocks and every 4 ticks
up to 48 blocks, and stops beyond that distance, subject to distance hysteresis. API quotas count
display parts, including virtual ones,
and `NativeDisplay` exposes pause, resume, scale, visibility and lifecycle operations.

Java 的 `NativeMotion.plan` 按相对变换和可见性分组。每组共用一条轨迹和一个客户端 ItemDisplay。
插件负责播放和距离 LOD，移动不会重置动画逻辑时钟。虚拟与真实展示都按部件数占用配额。
玩家数量、更新次数和部件数可用于规划负载，实际网络字节与客户端开销仍需在目标环境测量。

### World display transport / 世界展示传输

The plugin's top-level `display-transport` setting takes effect at server startup for world previews,
`place()` and `placeNative()`. The default `auto` tries CraftEngine's packet API when available, then
Paper's connection, then Bukkit entities. `packet` requires one of the packet transports. `bukkit`
forces server-side ItemDisplays. This choice is independent of the rendering backend and shader workflow.
See [display transport and viewers](PLUGIN_API_EN.md#display-transport-and-viewers).

Packet mode uses server-allocated IDs with no world entities. It checks viewers by occupied chunk,
including chunk delivery, pack readiness and per-player visibility. A new viewer receives spawn and initial
metadata. Existing viewers share the same update packets, with only changed metadata and required interpolation
triggers. Small movements use relative deltas. Larger moves synchronize absolute position. ModelCore can bundle
adjacent models with the same audience and sends one removal list per model when a viewer leaves. Each viewer still receives
the data over their connection. Counting bundles alone cannot measure bandwidth.

插件在启动时读取 `display-transport`，世界预览、`place()` 和 `placeNative()` 共用该设置。
默认 `auto` 依次尝试 CraftEngine 发包、Paper 连接和真实 Bukkit 实体。`packet` 必须成功绑定发包接口，
`bukkit` 强制创建真实实体。修改后重启服务端。渲染后端和资源包合成工作流各自独立。
详见[展示传输与观察者](PLUGIN_API.md#展示传输与观察者)。

发包模式向服务端申请实体编号，世界内不创建实体。目标区块须已加载。插件按区块检查玩家是否收到区块、
资源包是否就绪以及是否允许显示。新观察者收到创建包和完整元数据，已有观察者复用同一组更新包，
只发送有变化的字段与必要的插值触发值。短距离移动使用相对位移，超出范围则同步绝对位置。
连续处理的多个模型若观察者相同，可合并提交。玩家离开可见范围时按模型发送移除列表。
每个玩家仍需分别接收数据，合并提交次数无法代表网络字节数。

Native scheduling follows the local BetterModel source (`BetterModel-src`, commit
`16bd997cf066d184bd9da1dc0de215bdad2feec9`) in skipping full animation updates without viewers.
One server-thread ticker uses a due queue per world. The Bukkit path checks the real entity's trackers.
The packet path refreshes viewer membership each tick and can wake a sleeping model as a viewer enters.
Adjacent instances with matching rig, clip, phase and parent transform can share immutable poses.
All viewers of a display share its logical clock.

The local `ModelEngine-R4.2.0.jar` was inspected with `javap`. Its `DisplayRendererImpl` creates an
`ItemDisplay` for each rendered bone model entry, while `ActiveModelImpl.tick()` skips animation
work when the base entity reports no tracking. Its `DualTicker` separates synchronous model work
from asynchronous auxiliary work. ModelCore keeps its single Bukkit-thread ownership rule and
does not copy ModelEngine's packet/NMS layer. ModelEngine's implementation, packet counts and
Iris behavior are not treated as ModelCore compatibility evidence.

Native 调度参考 BetterModel 源码，无观察者时跳过完整动画更新。一个 Bukkit 主线程任务按世界维护到期队列。
Bukkit 模式查询真实实体的追踪者，发包模式每 tick 刷新观察者，玩家进入时可唤醒休眠模型。
相邻实例的骨架、动作、相位和父变换一致时可共享只读姿态。每个展示的所有观察者共享同一逻辑时钟。

本地 `ModelEngine-R4.2.0.jar` 已用 `javap` 检查。`DisplayRendererImpl` 会为每个渲染骨骼模型
条目创建 `ItemDisplay`，`ActiveModelImpl.tick()` 在基础实体没有追踪者时跳过动画工作，
`DualTicker` 将同步模型工作与异步辅助工作分开。ModelCore 保持 Bukkit 主线程所有权规则，
不复制 ModelEngine 的 packet/NMS 层。ModelEngine 的实现、发包数量和 Iris 表现均不作为
ModelCore 兼容性证据。

## Iris levels / Iris 兼容层级

1. **Iris installed, shader pack off:** ordinary vanilla core programs run. Ray, Mesh and Native
   are expected to run, subject to normal resource-pack rules.
2. **Iris with a third-party shader pack:** the pack replaces core programs. Native item geometry
   still follows its vanilla item program. Ray and Mesh do not run their ModelCore logic.
3. **Pack-specific adapter:** would need a separate Iris program integration for Mesh vertex,
   normal, depth, shadow, translucent and glowing passes. No universal GLSL merge can produce it.
4. **Optional client compatibility mod:** may provide a real vertex/mesh interface, but is outside
   the vanilla-only core goal.

On the Iris 26.3 branch at `671a5c87747d33983d7ed659461a64f46dfcb1f0`,
`IrisRenderingPipeline.shouldOverrideShaders` gates the world overrides.
`MixinShaderManager_Overrides` and `IrisPipelines` route cutout and translucent items to
pack programs, with a separate shadow path. The installed 1.11.7 client was checked separately.
The branch revision is a source reference, not an identified release build.

在 26.3 实机上，Complementary Reimagined r5.10 与 BSL 10.1.10 的世界 Ray 均露出代理盒。
两款光影的 `gbuffers_entities.glsl` 使用普通物品的纹理与顶点色。BSL 另有
`gbuffers_entities_translucent.glsl`。两者的 `shadow.glsl` 也没有 Ray 求交逻辑。
同一客户端的菜单仍能绘制 Ray。见[移动模型实测](PERFORMANCE.md)和[按观察者选用不同表示](PLUGIN_API.md)。

26.3 的 Ray 物品依赖核心程序识别代理盒的纹理标记、解码顶点色中的动画时钟、计算交点和写入深度。
Iris 接管世界物品管线后，普通实体程序可能把标记纹理与顶点色直接相乘，形成暗盒，阴影通道也只收到盒子。
调整颜色或透明度无法恢复真实几何。专门适配某款光影时，需要分别实现主通道和阴影求交，并按目标光影的
约定写入深度、法线、材质与透明数据。Mesh 同样需要专用的几何和阴影路径。

For shader-pack users, resolve `ModelDisplay.Renderer.NATIVE` before spawning. This also selects the Native
variant of a dual-output Ray model. If that resource is absent, `worldModel` returns empty. In packet mode
the caller may explicitly opt a viewer into `Representation.RAY` on a compatible grouped display.
Resource pack confirmation carries no information about Iris. Frame items are an opt-in 26.x alternative
for eligible loops, with discrete poses and no skeletal interpolation.
