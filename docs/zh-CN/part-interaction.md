# 模型部位右键交互

使用 Paper 主线程上的 `ModelCoreService.partInteractions()`。需要启用 `modules.api` 和 `modules.world-displays`。Folia 上返回空。传入宿主实体、现有显示实例和区域列表即可。ModelCore 不为部件创建碰撞实体，也不安排逐 tick 的射线检测。

```java
PartInteractions parts = api.partInteractions().orElseThrow();
PartInteractions.Binding clicks = parts.bind(owner, host, display, List.of(
    PartRegion.box("lid", "lid_joint", new BoneBox(-5, -1, -5, 5, 1, 5)),
    PartRegion.sphere("contents", "food_anchor", 0, 0, 0, 4)
), 4.0, (player, part) -> player.hasPermission("example.use." + part), hit -> {
    // 玩法插件在这里检查归属、容器状态等，再处理交互。
    owner.getLogger().info(hit.host() + " " + hit.partId() + " " + hit.distance());
});
// 切换映射或销毁页面时调用 clicks.close()。
```

示例节点名应换成模型导出的骨骼路径或定位点。每个显示实例同时允许一份注册，1 至 128 个区域，最大距离由插件指定，范围为 (0, 8] 格。注册不会改变宿主或显示的摆放方式。移动模型请使用 [实体绑定](entity-bindings.md) 或 `attach`。独立摆放时请选附近的真实实体作为宿主。

已有角色映射时，先通过 `api.role(modelId)` 取得 `ModelRole`。检查 `role.ready()`、`!role.regions().isEmpty()`，再将示例里的 `List.of(...)` 换成 `role.regions()`。这样换模型时由映射表提供新节点和区域。可用 `display.runtimeSupport(ModelCoreService.Feature.PART_INTERACTIONS)` 预检 Native 实例的骨架支持情况。

- 有名节点使用相对枢轴的作者像素，需要 `modules.bone-points` 以及导出的 Native 骨架。开盖后区域跟随节点，射线就能命中后面的内容物。检查取当前观察者的服务端姿态和显隐，客户端插值、FRAMES 离散帧和 Ray 显示有可能与逻辑姿态存在差异。
- 空节点名 `""` 表示相对于显示根变换的固定区域，单位为缩放前的格。独立 Ray、Mesh 或静态物品只接受这一种形式。缺失、歧义或不支持的有名节点会拒绝注册。某位观察者换装后没有对应节点时，跳过该区域。
- `PartHit` 包含 `player()`、宿主 UUID `host()`、`display()`、`partId()`、`hand()`、`worldHit()`、`localHit()`、`distance()`。距离从眼睛起算。位置和局部向量为副本。权限谓词只做判断，操作放在命中回调中。
- ModelCore 在收到实体、方块或空气右键时求交。实体和显式转发直接查宿主。空气或方块点击从眼睛周围各轴 10 格内的真实宿主中粗筛。以服务器眼睛与朝向重建射线，校验显示已送达、观察者权限、距离和方块遮挡，回调最近的有效部位。每个连接每个游戏刻最多派发一次，主副手共用记录。不会取消原事件。客户端没有发出右键输入时无法检测。
- CraftEngine 可用时，从 `api.hostedModels(host.getUniqueId())` 取显示实例，宿主使用家具的元数据实体。CE 家具优先读取未取消的同步 `FurnitureInteractEvent`，保留 CE 自己的交互与碰撞体配置。其他适配可在已授权的右键事件里调用 `parts.rightClick(player, host, hand)`，共用检查和去重。
- 宿主移除、实体区块卸载、显示退役、插件停用、相关模块关闭时旧注册失效。用 `clicks.active()` 检查。显示替换或切换 CE 变体后重新查询并注册。重复关闭旧句柄不会影响新注册。

定向测试见 [PartInteractionsTest](../../plugin/test/PartInteractionsTest.java)。它在编译后的示例骨架上模拟两条连接，验证开闭盖、背包权限、遮挡、距离、双手去重、固定区域与清理。CE 测试检查监听器对实际事件类的链接，未模拟完整的家具放置流程。
