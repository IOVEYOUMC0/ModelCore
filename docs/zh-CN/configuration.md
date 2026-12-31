# 配置服务器和分发资源包

[English](../en/configuration.md) · [文档目录](README.md) · [运行时扩展](runtime-extensions.md)

第一次启动会生成 `plugins/ModelCore/config.yml`。先决定谁负责发包。使用 `/modelcore admin modules reload` 在 Paper 上重读[功能开关](modules.md)、具名范围和渲染偏好。`/modelcore admin reload` 先应用开关，再处理目录。其他配置改动需要完整重启。

| 用途 | 设置 | 怎么判断玩家可以看模型 |
|---|---|---|
| [本地试用](getting-started.md) | `converter.enabled: false`，手放 `models.tsv` | `UNMANAGED` 放行普通预览，由人核对客户端 ZIP |
| ModelCore 发送下载请求 | 开启转换器，设置 `converter.resource-pack.url` | 玩家对本次请求返回 `SUCCESSFULLY_LOADED` |
| 其他插件分发或合包 | 开启转换器，保持 URL 为空 | 外部管理器确认本次连接加载成功，再调用 `confirmPack` |

## 部署完整工程

下面是合并到主 config.yml 的局部覆盖示例。把示例 URL 换成玩家可访问的 HTTP(S) 地址，建议使用 HTTPS。ModelCore 只发送请求，需要你自己托管 ZIP。采用外部管理器时把 URL 改为 `""`。

```yaml
converter:
  enabled: true
  project-root: "project"
  profile: mixed
  target: "26.3"
  resource-pack:
    url: "https://example.invalid/ModelCore.zip"
```

1. 将模型和同名 `.ui.json` 放在 `plugins/ModelCore/project/blueprints/` 下。也可让 `converter.project-root` 指向包含 `pack/gallery.json` 和所引用文件的完整工程。相对路径从插件数据目录起算，留空就用该目录。
2. 重启后依次执行 `/mcore pack scan`、`/mcore pack check` 和 `/mcore pack build`。等每一步完成。`check` 只试编译。`build` 校验并替换整个发布目录。`import` 还要求至少一个独立蓝图。
3. 默认输出在 `plugins/ModelCore/generated/`。若由 CLI 预构建，在停服时将同一次构建的五个文件一起放进去。保留工程源文件，后续转换仍需要它们。启动会校验已发布的目录。`models.tsv` 只含清单，单独复制会缺少 `models-report.json` 中的能力、几何和运动轨迹、`build.json` 回执以及两个 ZIP。不要向 `generated/` 添加自有文件。
4. 让下载地址直接提供本次 `ModelCore.zip`。可在玩家连接前完成首次部署，或让托管服务直接读取已发布文件。`ModelCore-module.zip` 供合成器使用。核对实际下载内容的 SHA-1，避免 CDN 仍返回上一版。`resourceVersion()` 对应这次 ModelCore ZIP 的 SHA-1。
5. 用同版客户端重新加入，确认 `packState(player)` 为 `LOADED`，再试 `/modelcore catalog info post_fox` 和预览。若下载时地址仍指向旧包，修正后重新加入。相同制品与分发设置可能复用请求，重复 `build` 不保证重发。

外部管理器应在发起请求时保存当前版本和玩家连接，记录合包包含哪一版 ModelCore。收到对应加载成功事件后再调用 `confirmPack(player, version)`。换包或重连后丢弃旧回调。内置 URL 模式、离线玩家或版本不匹配时确认会失败。见[插件 API](plugin-api.md)。

## 默认配置和调整方法

### 新安装与升级

新装以 [config.yml](../../plugin/src/config.yml) 的 `layout-version: 2` 为准，首次启动只补齐缺少的子文件。根文件里的同名键逐项覆盖子文件，其他同级键继续生效。不要把整份示例反复粘到文件末尾，重复键会导致加载失败。

| 相对插件数据目录的路径 | 内容 |
| --- | --- |
| [config.yml](../../plugin/src/config.yml) | 版本、模块、`converter.enabled` 和语言 |
| [settings/rendering.yml](../../plugin/src/settings/rendering.yml) | 展示通道、网络范围与合包、API 配额和 Native 采样 |
| [settings/pack.yml](../../plugin/src/settings/pack.yml) | 目标版本、工程、缓存、编译资源、发布和下载 |
| [settings/craftengine.yml](../../plugin/src/settings/craftengine.yml) | 可选的工作流、模型提供器、家具元素和发包开关 |
| `project/blueprints/`、`project/templates.yml` | 模型源文件、配套配置和模板。完整工程也能包含 `pack/`、`models/` 和 `fashion/` |
| `catalog/` | 手动部署的 `models.tsv` 与对应的 `ModelCore-module.zip` |
| `generated/`、`cache/models/`、`messages/` | 可整体替换的五件制品、可再生缓存和语言覆盖文件 |

旧的无版本配置继续读单文件，不自动搬迁。默认工程仍在插件根目录，缓存仍为 `.model-cache`。手动部署优先选择 `catalog/models.tsv`，再查根目录清单。CE 手动模块只从所选清单的同一目录读取，避免混用不同版本。使用已发布制品时优先读取校验过的模块。可通过 `/mcore admin paths` 核对路径。

迁移时先停服，保留原文件和源模型。将开关与语言按主配置示例合并，把各项设置放入对应子文件。要继续沿用旧路径，明确保留 `project-root: ""` 和 `cache-directory: ".model-cache"`。重启后再执行 `/mcore pack scan`。重载期间若缺少任一子文件、类型错误或输出目录与输入冲突，整批开关保持原值。已注册的 CE 行为仍需重启。

### 发包与可见范围

下面列出 `settings/rendering.yml` 中的默认值。修改全局距离与合包大小后重启。用 `/mcore admin status rendering` 查看当前生效值。

```yaml
network:
  render-mode: quality
  player-render-mode: true
  bundle-size: 2048
  max-distance: 0
  max-vertical-distance: 0
  hysteresis: 2
```

距离按玩家位置与模型原点计算。球形半径和独立高度差均接受 0 到 4096 格，0 关闭对应过滤。只对已经看到模型的连接增加 0 到 64 格退出余量。例如半径 8、余量 2 时，玩家在 8 格内进入视野，超过 10 格才移除，返回 9 格时仍需靠近到 8 格。区块、资源包和独立可见性检查仍然有效。大型模型或挂点偏移明显时要为几何留出空间。

`bundle-size` 接受 1 到 4096，限制同一组观察者的相邻消息合并。一次模型更新保持完整，可能超过这个软上限。原版协议硬上限仍为 4096 条。Bukkit 真实实体使用服务器追踪规则。Native 休眠和几何 LOD 继续使用各自的距离设置。

### 为模型选择显示范围

`network.render-mode` 可填 `quality`、`performance` 或 `compatibility`。`player-render-mode: false` 锁定服主选择。使用[玩家渲染命令](commands.md)检查当前选择和回退原因。在 `settings/rendering.yml` 顶层加入需要的发包范围。例如只给越野车设置距离限制时可以使用以下配置。

```yaml
render-profiles:
  vehicle:
    models: [trail_rover]
    max-distance: 96
    max-vertical-distance: 48
    hysteresis: 6
```

示例数值只用于演示。按实例指定的策略、物理 ID、去掉 `.native` 后缀的 ID、全局设置依次查找。每项省略的数值继承全局值。一个物理 ID 只能列一次，最多 128 种策略。距离通过后仍须通过区块追踪、玩家权限和预算检查。

在 Paper 上用 `/mcore admin modules reload` 重载具名范围和渲染偏好，再查 `/mcore admin status rendering`。非法或仍被实例使用却遭删除的策略会阻止本次更改。全局范围与合包大小仍需重启。实验版 Folia 更改策略也需重启。

### 运行时限制

- `display-transport` 决定世界展示如何创建。`auto` 依次尝试 CraftEngine 发包、Paper 发包、Bukkit 实体。`packet` 要求发包可用，`bukkit` 固定使用真实实体。详见[世界展示](world-displays.md)。
- [开关说明](modules.md)列出每项关闭时回收的资源。`craftengine.shader-workflow` 控制工作流注册。安装 CraftEngine 时，热变更该键或任一家具注册键会拒绝整次重载并提示重启。`craftengine.packets` 可以在线切换 CE 与 Paper 发送通道。
- 安装 CraftEngine 后，`craftengine.model-provider` 注册 `modelcore/` 蓝图前缀，`craftengine.furniture-elements` 注册 `modelcore:model` 独立元素。两项可单独关闭，重启生效。元素需要能隔离观察者的发包传输。关闭家具接入不会关闭着色器工作流或发包适配。
- `craftengine.max-pending` 限制待创建目标数，范围 1 至 16384。`craftengine.checks-per-tick` 分别限制每步处理的更新、创建和存活检查数，范围 1 至 1024。增大预算可缩短大量家具切换变体后的清理延迟。详见[挂载与家具配置](runtime-extensions.md)。
- `api` 按外部插件和全局统计真实或虚拟部件。超出 `max-culling-extent`（格）的展示关闭视锥裁剪。动态 Native 同时受每模型和总实体限额约束。
- `native-motion` 默认近处每秒更新 10 次，超过 24 格减半，48 格外暂停，切换距离有 2 格滞回。`hysteresis` 必须小于 `distance` 的四分之一。`adaptive-error-mrad` 为零时关闭额外降频，启用后 `max-interval` 限制间隔刻数。`shared-movement` 是 26.3 Paper 发包实验选项。
- `target` 必须与服务端版本精确匹配。`mixed` 限 26.3，其他[目标](building.md#targets)用 `native-only`。`jobs` 限 1–16，`memory-mb` 限 64–65536，`ray-steps` 限 900–8192，`timeout-seconds` 限 10–3600。内存预算是估算值。超时会请求取消，阻塞调用可能晚些才返回。
- `cache-directory` 相对于插件数据目录，独立于源工程。`output-directory` 必须是插件数据目录的直接子目录，避开源文件与缓存。`prompt` 是客户端提示，`force` 控制是否要求接受资源包。
- 服主可将 `language.locale` 设为 `en` 或 `zh_cn`。在 `language.directory` 指定的相对目录修改对应的 `en.yml` 或 `zh_cn.yml`，保留 `{name}` 或 `<arg:name>` 参数。外部同名键优先，缺失时查内置语言和简体中文，最后显示键名。部分旧命令和界面仍有固定中文。单独改语言文件可用 `/modelcore admin template reload` 一并重读[模板](templates.md)。

## 发布失败和重试

转换器关闭时 `admin reload` 读取手动清单，`admin convert` 不可用。开启后两者都编译完整工程。试编译、查询和发布一次只能执行一项。修正诊断再重试，无需先删缓存。发布前校验失败不会替换已运行的版本。启动时已有残缺生成目录会先等待校验，应恢复完整备份或重新构建。上线后个别玩家下载失败不会回滚全服。

手动试用时，首次启动从本地清单读取模型，状态为 `UNMANAGED`。重读相同清单可以保持这个状态。重载变更过的清单后，插件会用 `catalog-` 加清单的 SHA-256 作为版本，玩家可能进入 `WAITING`。此时需由外部管理器核对新包并确认。没有管理器的测试服可以停服，换好配套清单和客户端 ZIP，再完整启动。
