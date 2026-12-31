# Folia 调度与验证

[English](../en/folia-scheduling.md) · [版本选择](compatibility.md) · [插件 API](plugin-api.md) · [构建与测试](building.md)

**仅限隔离测试。** 默认发行包没有 `folia-supported`，两个包的 `supportsFolia()` 均返回 `false`。独立测试包允许 Folia 加载插件，运行时只开放已编译 Native PARTS 的虚拟展示。调度模拟和 Folia 26.3-31 实服结果分开记录。

在独立测试包中，两名自动化客户端分处 X=0.5 和 8192.5。两条区域线程分别确认自己拥有当前玩家且不拥有对方。近处加载 10 个 Native 部件，重连后恢复 10 个，关闭后为 0。菜单预检为 `DISABLED`。这组验证只覆盖特定地图、实例和调度路径。旧版 Folia、完整 CE 接入、长时间区域合并压力与所有线程交错均未验证。

## 构建与复跑

在仓库根用 JDK 25 执行。两个输出目录相互独立。

```powershell
.\gradlew.bat --no-daemon :modelcore-plugin:check :modelcore-plugin:foliaTestJar
.\gradlew.bat --no-daemon -PpaperBaseline=1.21.11 :modelcore-plugin:check :modelcore-plugin:foliaTestJar
```

| 编译基线 | 类文件 | 描述中的 API 版本 | 隔离测试包 |
| --- | --- | --- | --- |
| Paper 26.3.build.175-stable | Java 25，69 | 26.1 | `plugin/build/folia-test/ModelCore-Folia-test.jar` |
| Paper 1.21.11-R0.1-SNAPSHOT | Java 21，65 | 1.21.5 | `plugin/build/paper-1.21.11/folia-test/ModelCore-Folia-test.jar` |

`foliaTestJar` 读取对应的 `libs/ModelCore.jar`，单独修改测试包的 `plugin.yml`，并检查发行包没有声明支持。请只安装匹配服务端的一份 JAR。两条 API 基线均核对了 `ServerBuildInfo.isBrandCompatible`、`Bukkit.isOwnedByCurrentRegion`、`isGlobalTickThread` 和两个调度器的 `runAtFixedRate` 签名。运行时按 `papermc:folia` 判定，保留旧版 `RegionizedServer` 类探测。

## 功能范围

[实服记录](reports/actor-2026-12-29.md)覆盖跟随、攻击挂点与解绑。没有在线玩家，未验证客户端显示或交互。

| 平台 | packet | Bukkit 实体 | CraftEngine | GUI 与时装 | 宿主隐藏 | 跨区 |
| --- | --- | --- | --- | --- | --- | --- |
| Paper 1.21.11 | 无玩家实服与包级模拟 | 无玩家实服 | 可选适配器测试 | 已有预览回归，取决于 API 和资源包 | 受管绑定模拟 | 主线程 |
| Purpur 26.3 | 无玩家实服 | 无玩家实服 | 未实测 | 未实测 | 未实测 | 主线程 |
| Folia 测试包 | Native PARTS 调度模拟和 26.3 双区域实服 | 启动时拒绝 | 不注册工作流，不选择其传输 | 禁用 | 禁用 | 同世界移动、异区观察者与重连已实测 |

Folia 允许 `placeNative`、`display` 和 `attach` 使用已编译的 Native motion。选择 `Renderer.NATIVE` 可解析混合模型的 Native 副本。普通跟随不改变宿主可见性。真实展示、受管绑定、持久化接管、FRAMES、RAY、Mesh、共享骑乘、物品操作、GUI 和 `onRetire` 不开放。只读目录、纯 Tooltip 及模板渲染可用。传入玩家时必须拥有该玩家。此限制也适用于 `visible` 和 `geometry`，不得从宿主任务直接读取远处玩家。

## 调度边界

| 入口 | 所有者与终态 |
| --- | --- |
| `ModelCoreRuntime.start/reload/stop`、`ConverterService` | 编译和文件校验在工作线程完成。全局调度器发布已验证目录，扫描失效标记和配额。相同制品与投递设置保留实例。部署改变先失效旧代次，旧任务无法复活。停服取消任务，不再向禁用插件提交新工作 |
| `RegionalRuntime`、`ExternalDisplays`、`EntityBinding` | `attach` 在宿主调度器检查归属后读取宿主。每实例只有一个推进任务。移动时继续跟随，跨世界、调度退休或无效宿主使实例退役。退休回调只设置失效标记 |
| `placeNative`、`display` | 区域调度器检查固定锚点的区块。位置仅可在原区块内移动。区块或世界卸载收回配额。跟随实例忽略旧区块卸载 |
| `NativeDisplays`、`NativeViews`、`PacketDisplays.begin/flush` | 每实例独立持有姿态、时钟、更新期限、发送基线和编码缓存。按已发送区块索引观察者，使用数值位置快照选几何与更新频率。替代表示在入口拒绝 |
| `RegionalViewers`、`PackPublisher`、`PacketDisplays.forget` | 每条连接一个玩家任务，检查世界、已发区块、资源状态和连接身份。在线列表只用于分配玩家任务。切世界、重生、撤包使旧快照失效。相同 UUID 的新连接不会继承旧请求或删除包 |
| `DisplayPackets`、`VanillaPackets` | 生产者编码虚拟部件，玩家任务顺序提交。Folia 不走第三方发包、同步实体传送或隐藏接口。传输初始化失败则中止 |
| 命令、世界预览、Dialog、CE | 只接受控制台的 `/modelcore admin reload` 和 `/modelcore admin status`，检查 `modelcore.reload`。不注册世界预览、交互菜单及 CE 监听器 |

每实例最多排队 64 条命令。每个展示到每条连接最多保留 4 组待发消息，每连接合计最多 4096 个虚拟 ID。乱序、过载或发送失败会废弃增量基线。旧部件清理完成后按最新姿态完整重建。移除失败按 1 至 40 个玩家 tick 退避重试。客户端断线或世界重置后直接丢弃旧连接的工作。插件已停用时无法保证把最后的删除包送达，残影可能保留至重新连接。全程不隐藏宿主，也不生成真实替代实体。

## 调用与诊断

在宿主实体调度器上创建展示，并保存返回句柄。以下片段假定 `service` 为当前 `ModelCoreService`，`owner` 为调用插件，`host` 为普通实体。

```java
ModelDisplay display = service.attach(owner, host, "actor", ModelDisplay.Renderer.NATIVE,
    DisplayAnimation.looping(0), 1f, EntityAttachment.FEET);
display.controller().marker("attack_hit", event ->
    owner.getLogger().info(event.seconds() + " " + event.locator()));
```

异区调用通过 `submit` 排到下一次实例更新。回调只操作该实例及所属区域，不等待其他调度器。直接异区调用旧同步方法会抛出 `IllegalStateException`。队列满或实例已退役时检查异步失败，未执行的命令在退役时取消。

```java
service.submit(display, d -> {
    d.controller().trigger("attack");
    owner.getLogger().info(d.controller().snapshot().toString());
}).whenComplete((ignored, error) -> {
    if (error != null) owner.getLogger().warning(error.toString());
});
```

`snapshot()` 返回采样当时的逻辑时间、状态、轨道、权重、事件数和诊断。触发后的状态应在后续 tick 读取。控制台 `admin status` 汇总实例、跟随数、计费部件、待执行命令、连接、客户端 ID 和累计拒绝、重建、异常、退役数。不同区域同时更新时各计数可能相差一次采样。Paper 同命令显示当前受管绑定、Native 实例、计费部件和控制器数。

## 自动化证据与隔离服复现

[RegionalRuntimeTest](../../plugin/test/RegionalRuntimeTest.java) 用真实编译器、制品读取和公开 API 接入模拟调度器。Actor 的两名观察者分别在 4 和 35 格，采样频率相差四倍，收到近、远不同部件资源。宿主在 0.40 秒收到 1 次 `attack_hit` 和有效挂点。另有两个线程争用最后一个配额、跨区块、跨世界退役、锚点卸载、同 UUID 重新确认资源、禁用调用方与重载测试。[RegionDispatchTest](../../plugin/test/RegionDispatchTest.java) 注入乱序、延迟、撤销和发送失败。[ImportCommandTest](../../plugin/test/ImportCommandTest.java) 覆盖提交前取消和调度拒绝后的迟到回调。

1. 使用获准的独占测试目录、世界和端口。按[完整工程部署](configuration.md)预构建 [Actor](../../examples/actor/pack/gallery.json)，选择 26.3、`mixed` 和 `display-transport: packet`。将完整制品和匹配测试包在停服状态下安装，完整启动并记录实际服务端构建、Java、插件和 ZIP 哈希。1.21.11 单独使用对应的 Native-only 工程与资源包。
2. 由声明支持 Folia 的测试调用插件在宿主调度器执行上面的代码。两名同版本客户端各有独立玩家与控制端口。分别在玩家调度器确认 `packState`，并记录宿主与玩家调度器上的 `Bukkit.isOwnedByCurrentRegion` 结果。先让玩家可见，另行构造真实跨区位置。距离不能证明区域独立。无法同时获得分区和可见性时分开记录。
3. 让宿主步行跨区，互换近远玩家，测试拒包、同 UUID 重连、播放中重载和宿主退休。由测试调用方在合法宿主线程发起 `teleportAsync`，完成后重新进入实体调度器检查跨世界退役。全程不阻塞等待。核对事件次数、资源选择、移除结果、配额和失效任务。
4. 先禁用调用方，等待玩家调度器完成删除，再停服。确认可见宿主未被隐藏，活动实例和客户端 ID 归零。记录真人或自动化控制方式及未覆盖项。上方实机结果仅覆盖所列的 Folia 测试包和场景。其他服务端、不同版本的 NMS 适配、更多传送时序、光影及帧率需要分别验证。

参考 [Paper Folia 指南](https://docs.papermc.io/paper/dev/folia-support/)、[区域与传送模型](https://docs.papermc.io/folia/reference/overview/)、[1.21.11 EntityScheduler](https://jd.papermc.io/paper/1.21.11/io/papermc/paper/threadedregions/scheduler/EntityScheduler.html) 和 [26.3 EntityScheduler](https://jd.papermc.io/paper/26.3/io/papermc/paper/threadedregions/scheduler/EntityScheduler.html)。
