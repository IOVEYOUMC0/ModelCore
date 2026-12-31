# 功能开关与重载

[English](../en/modules.md) · [完整默认配置](configuration.md) · [命令](commands.md) · [运行时 API](runtime-extensions.md) · [发光与开关验收](reports/native-modules-2026-12-29.md)

新安装的 CE 开关位于 [settings/craftengine.yml](../../plugin/src/settings/craftengine.yml)。主配置可以单独覆盖某个键。重载会先验证全部文件，在 Paper 上应用开关、[具名范围和渲染偏好](configuration.md)，并列出仍需重启的键。

在 `plugins/ModelCore/config.yml` 修改开关。已有配置无需迁移，缺省值见[内置文件](../../plugin/src/config.yml)。`converter.enabled` 默认为 `false`，其余开关默认为 `true`。安装、平台、模型资源和权限仍会限制实际可用性。

## 操作步骤

1. 用 `modelcore.reload` 权限执行 `/modelcore admin modules`。它显示当前关闭的开关及实际展示通道。`/modelcore admin status` 还会显示绑定和实例统计。
2. 合并下面的示例，保留已有的同级配置和缩进。执行 `/modelcore admin modules reload` 同时重读开关、具名范围和渲染偏好，不编译、不替换目录、不要求玩家重新下载相同的包。可用 `/modelcore admin reload` 先应用开关，再按新状态转换或重读手动目录。目录发布和开关变更分别生效，之后目录校验失败会保留旧目录以及已经成功应用的开关。
3. 查看命令补全、状态和调用插件的能力检查。重新开启模块需要重新获取已释放的对象。请单独安排完整重启来应用路径、目标、额度、`display-transport` 等其他参数。

```yaml
modules:
  items: false
  channel-mixing: true
  bone-springs: false
converter:
  enabled: false
craftengine:
  packets: false
```

开关使用 YAML 布尔值。空文件、重复键、未知 `modules` 子项和字符串 `"false"` 会导致校验失败，保留当前状态。配置读取和模板准备在后台执行。转换或另一次重载占用执行器时会提示稍后重试。真正的注册、注销和实例回收在 Paper 主线程执行。Folia 测试包只能在启动时更改开关。

## 关闭后的行为

| 配置键 | 关闭后的效果 |
| --- | --- |
| `modules.preview` | 注销预览事件，关闭已有交互和独立预览，移除 `preview` 命令。独立预览收到 `RELOADED`。 |
| `modules.catalog` | 移除 `catalog` 命令。其他功能继续读取共享目录。 |
| `modules.world-displays` | 注销世界命令和监听器，释放命令与第三方放置、跟随及实体绑定。已持久化声明可在重新开启后显式恢复。CE 私有宿主独立运行。 |
| `modules.items` | 移除 `item` 命令，拒绝新建物品与独立播放，失效现有独立播放。GUI 槽位写入返回 `STALE`。已交付的物品副本仍归持有者所有。 |
| `modules.templates` | 移除模板命令，释放模板注册表和图像描述。重新开启前验证模板。消息和基本 Tooltip 可继续使用。 |
| `converter.enabled` | 移除扫描、源查询、试编译和转换发布命令。保留手动部署、目录校验、已编译模型检查。`prepareBones` 仍需要源工程与已启用的转换器。 |
| `modules.api` | 在 Bukkit 注销 `ModelCoreService`，回收第三方显示、同步组、独立预览和等待中的展示任务。暴露过句柄的 CE 显示在宿主仍有效时重新创建。命令和 CE 使用内部运行时。 |
| `modules.animation-sync` | 关闭组、绑定、监听和所持驱动器，保留显示当前姿态。启用后创建新的同步服务。需要 `modules.api`。 |
| `modules.bone-points` | A。实时查询与采样停止，旧骨点失效。新离线采样器不暴露骨点，已交付的不可变资源快照可独立使用。挂载与物理的内部骨架仍可工作。 |
| `modules.attachments` | B。释放动态槽和物品，恢复 `BORROW` 子模型的独立状态，回收 `TRANSFER` 子模型。编译期组合保留。 |
| `modules.channel-mixing` | C。停止使用非空 `Channels` 列表的轨道并释放相应过渡。若其占用同步基础轨道，同时解除绑定。普通轨道、预设骨骼遮罩和自动状态机仍可用。 |
| `modules.viewer-appearance` | D。撤销每条连接的外观层，回收镜像和附件副本，恢复当前基础表示。 |
| `modules.bone-springs` | E。停用并释放弹簧，清除残留偏移。重开时从已编译的 `runtime_springs` 重新初始化，调用插件自行重建临时弹簧。 |
| `craftengine.packets` | 在已支持 CE 的发包通道上解绑 CE 发送器并切回 Paper，保留客户端实体 ID。重开时重新绑定，可用性取决于 CE 和平台。Bukkit 实体通道不变。 |

## CraftEngine 注册项

安装 CraftEngine 时，`craftengine.model-provider`、`craftengine.furniture-elements`、`craftengine.shader-workflow` 分别控制 `modelcore/` 蓝图、`modelcore:model` 家具元素和着色器工作流。三项独立，在启动时注册。CE 无法在运行中对称注销它们。修改任一注册项都会拒绝整次热变更，列出相关键并提示完整重启服务器。其他开关及运行中的目录保持不变。需要先应用其他开关时，先在文件中恢复注册项的当前值。`/ce reload` 不会替代重启。

## 第三方插件

监听 Bukkit 的 `ServiceRegisterEvent` 和 `ServiceUnregisterEvent`，或在创建展示前从 `ServicesManager` 取得服务。注销后丢弃旧服务，重开会产生新对象。`features()` 反映开放的入口，`runtimeSupport` 检查具体模型、表示和传输。调用方仍需处理 `Optional.empty()`、`UNSUPPORTED` 和已退役对象。不要用已关闭的驱动器或句柄恢复状态。可在关闭前保存同步检查点，重开后用新驱动器和当前模型重建。
