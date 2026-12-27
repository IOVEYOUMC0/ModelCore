# Backend measurements / 后端性能记录

## Moving models in Minecraft 26.3 / 移动模型实机测试

**百个婚纱女仆同屏时，单实体切帧将下行流量降低了 93.7%，客户端依然只有约 11 FPS。**
切帧减少了实体和变换包，每帧仍需绘制全部模型层。需要流畅近景动画时保留 PARTS 骨骼插值。
未使用第三方光影且模型在画面中较小时，Ray 的开销明显较低。大面积近景需单独评估。

One automated Fabric 26.3 client connected to Purpur 26.3 build 2660 on the same machine.
Java 25, Paper packet transport, Iris 1.11.7, Sodium 0.9.2, RTX 5070 Laptop, driver 610.62,
1280×720 OpenGL, VSync off, active window. The client loaded a local pack matching the server
receipt and confirmed it through the API. The plugin JAR SHA-256 starts with `e7eedcabcb80`,
the pack with `f84c7c2c991c`. Only the isolated load test raised display quotas to 3,200.

The private wedding maid fixture has 1,696 bones and 1,547 cuboids. Of 28 source walk tracks,
17 have a matching target. The test fixture uses those 17 and the complete `beg` clip.
The compiler still rejects unbound tracks in the original file. Every model moved each tick
while looping `walk`. The grid used scale 0.28 at about 11.5 blocks to fit all 100 in view.
Separate front and back checks used scale 0.65 at four blocks. Frame changes were opt-in at
10 Hz. PARTS kept interpolation and the default scheduler. Both drew 7,280 faces per model
including the 14 reverse faces enabled by [the plane option](../MODEL_OPTIONS_EN.md#decorations-with-one-textured-face).

| Moving models | Ray FPS | PARTS FPS | FRAMES FPS | Complementary PARTS FPS | Complementary FRAMES FPS |
|---:|---:|---:|---:|---:|---:|
| 1 | 852.8 | 457.8 | 431.6 | — | — |
| 10 | 851.3 | 90.6 | 93.2 | 29.9 | 30.6 |
| 25 | 826.2 | 38.8 | 39.1 | 12.5 | 13.0 |
| 50 | 794.9 | 20.0 | 20.9 | — | — |
| 100 | 615.8 | 10.2 | 10.8 | 2.8 | 3.5 |

FPS uses consecutive render-frame entry timestamps over 4 s for 1–25 models and 6 s for
50–100, with screenshots taken outside those windows. Dashes indicate unmeasured cells for
this build. Complementary Reimagined r5.10 had only 13 and 19 frame intervals at 100 models.
BSL 10.1.10 reached 12.4 and 12.9 FPS at 25. Both packs displayed Native geometry. World Ray
showed a proxy box with both packs, so its shader-pack FPS is excluded. See [Iris routing](RENDER_BACKENDS.md#iris-levels--iris-兼容层级).

### 100 个移动模型，关闭光影

| 后端 | 展示实体 | 帧间隔 P95 / P99 ms | 平均 MSPT | Tick P95 / P99 ms | 出站包/s | KiB/s |
|---|---:|---:|---:|---:|---:|---:|
| Ray | 100 | 2.42 / 3.48 | 1.180 | 1.76 / 2.75 | 2,050 | 23.6 |
| Native PARTS | 2,000 | 107.69 / 121.48 | 1.209 | 1.67 / 1.96 | 62,075 | 1,361.7 |
| Native FRAMES | 100 | 97.74 / 99.40 | 1.178 | 1.72 / 1.99 | 3,048 | 86.1 |

展示数按客户端实体增量记录。Netty 统计整条连接的出站包对象和实际写出的缓冲区字节，含背景流量，
不含 TCP/IP 开销。服务端测量整个 tick。三行分别只有 3,693、61、63 个帧间隔，尾部统计仅供定位。
运行全程含启动和光影切换，G1 日志中服务端 66 次暂停共 444 ms，客户端 567 次共 1,967 ms。
两端暂停最大值分别为 30.9 和 32.0 ms。GC 前堆占用采样最高为 520 和 612 MiB，无法据此推算进程峰值或插件独占内存。
单机、单观察者、短时间自动化结果没有覆盖多人、长时间运行、真人操作、其他显卡或完整材质排序。

### 编译、界面与重载

- 原始 `beg` 此前超出采样预算。折叠恒定刚性子树后，27 根骨骼参与采样，8 个运动组，最大轨迹误差 0.04837 作者像素。
  测试夹具的 `walk + beg` 使用 36 根采样骨骼、20 组、772 次采样，误差 0.04037。保留全部 1,547 个元素。
  测试未覆盖全部 120 个动作，原始 `idle` 仍包含 Native 无法表示的退化缩放。
- 同配置下，紧凑 JSON 将混合包从 673,383 B 减至 644,886 B，解压后从 3,689,441 B 减至 2,664,981 B。
  120 个条目中变化的 36 份 JSON 逐项解析后结构和数值一致。两次冷构建各为 2,137 和 2,155 ms，
  未呈现提速。最终另开启双面装饰后为 644,853 B，仅三份 Native 模型文件发生变化。
- JFR 在首次打开时采到 JAR 验证、Dialog 编解码和 ItemStack 初始化。无在线玩家时预热后，
  婚纱菜单首次命令耗时从 122.1 降至 31.1 ms，图鉴从 48.3 降至 14.3 ms。再次打开分别为 5.0 和 3.0 ms。
  首次进入对应客户端界面类的帧起点从 150 / 80 ms 提前至 56 / 38 ms，不含显示器呈现延迟。
  放置示例命令从 7.1 变为 8.2 ms。各为独立启动的单次观测，预热会转移部分成本到启动阶段。
- 同内容转换和重载后，菜单保持开启，随后清理命令移除一个已有展示。实测包括切换动作、暂停及恢复。
  此处使用本地资源包，未测外网重复下载或异内容热更新。

## Static scene / 静态离屏场景

These measurements are reproducible with `tools/benchmark_backends.py`. They describe a synthetic
static scene, not a complete Minecraft frame. GPU timings come from the off-screen LWJGL harness
on the development machine and do not include world rendering, GUI, entity updates or resource
loading.

### Scene

- 24 non-overlapping axis-aligned cubes, 144 faces.
- One opaque 32×32 random texture shared by every face.
- No animation.
- PNG compression level from `make_pack.png`.
- Median after one warm-up build.

## CPU build and resource size

Measured on 2026-12-25, Python 3.14:

| Backend | Encode median | PNG | Decoded RGBA | Geometry JSON |
|---|---:|---:|---:|---:|
| Same scene as compact vanilla template | — | 3,721 B | 4,096 B | 7,226 B |
| Ray | 60.942 ms | 4,496 B | 9,984 B | 0 B |
| Mesh before this review | 159.784 ms | 6,916 B | 47,104 B | not stored |
| Mesh current CPU-pose protocol | 183.394 ms | 8,256 B | 23,808 B | 39,014 B |
| Native | 84.274 ms | 4,508 B | 10,496 B | 16,228 B |

The new Mesh protocol uses half the decoded texture memory of the old rectangular table because
it fits six faces across a 64-pixel row. Its encoded PNG and JSON are larger because each face has
explicit descriptors and compact records, and unused cells inside the 4×6 blocks compress poorly.
Its compiler cost is about 15% higher in this scene. The extra JSON and descriptor bytes come from
the second carrier face needed to recover CPU-baked rotation and non-uniform scale. This is a
correctness tradeoff, not a compression improvement.

Native uses less texture area than Mesh and costs close to Ray to build, but the full pack still
carries Ray header/data rows because its GUI preview uses the same sprite. It is therefore larger
than a dedicated vanilla model. `--native-only` now crops the sprite to padded artwork, rebases
UVs and removes Ray headers, geometry/animation tables and Mesh descriptors.

## Off-screen draw timing

One 128×96 off-screen item draw containing the 144 Mesh carrier faces was repeated 400 times on
an NVIDIA RTX 5070 Laptop GPU through OpenGL 4.5:

| Mesh implementation | Median draw | p95 | Mean |
|---|---:|---:|---:|
| Previous scan-based vertices | 1.28 µs | 1.51 µs | 1.43 µs |
| Explicit descriptors + affine CPU-pose fit | 1.09 µs | 1.66 µs | 1.30 µs |

The current vertex stage performs fixed subgroup broadcasts and a 3×3 affine fit, so its median
and mean remain close to the old implementation while its tail is noisier. This is an independent
tiny draw timing. It is not a whole-frame FPS result and must not be presented as Minecraft client
frame time.

## Global effect on ordinary items and text

The resource pack now enables the Mesh branch only when at least one catalog model uses
`backend: "mesh"`. The default gallery and Ray/Native-only packs define no `LAB_ENABLE_RASTER`,
so their `core/item` and outline programs contain no descriptor fetch for ordinary items.

In a pack that does contain a Mesh model:

- plain text does not compile the Mesh branch;
- ordinary items pay one descriptor-signature texel fetch and reject before the four record
  fetches;
- the old up-to-1024-texel scan is gone.

An off-screen ordinary item quad, repeated 500 times on the same GPU, measured 0.992 µs median
with the Ray-only pack and 0.960 µs with the Mesh-enabled program. Mean values were 1.257 µs and
1.264 µs. The descriptor rejection is therefore inside measurement noise for this tiny draw, not
a demonstrated frame-time improvement.

No complete-client frame-time claim is made for that mixed pack. A real OpenGL/Vulkan client,
Sodium and Iris benchmark is still required.

## Whole-client measurements outstanding on 2026-12-25

The development environment used for this change had a 26.3 shader archive and LWJGL, but no
complete playable Minecraft client directory. The following were outside that run:

- full frame CPU and GPU time in the client;
- ordinary text and item baseline over many frames;
- varying model and instance counts in-world;
- ZIP installation and resource reload time;
- ItemDisplay resize/upload and server tick cost for dynamic Native;
- Sodium and Vulkan client frame time;
- Iris shader-pack behavior.
