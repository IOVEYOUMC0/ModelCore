# ModelCore 命令

[English](../en/commands.md) · [文档目录](README.md) · [第一次运行](getting-started.md)

玩家输入 `/modelcore` 打开模型中心。当前环境没有模型菜单时，这条命令会列出模型目录。用 `/modelcore help [分组]` 查看帮助，Tab 补全会按权限和可用视图筛选。下文用 `<...>` 表示必填参数，`[...]` 表示可选参数，输入时去掉括号和占位文字。控制台省略开头的 `/`。

`/mcore` 是 `/modelcore` 的别名。控制台直接输入 `mcore` 查看当前可用分组。玩家的帮助与补全按权限、模块和渲染通道筛选。

## 资源包与诊断

使用 `modelcore.reload` 权限，先执行 `/mcore admin paths` 核对工程与发布路径，再用 `/mcore admin status rendering` 核对通道、合包大小、可见范围和 Native 采样预算。Folia 测试包保留原有限制。

启用 `converter.enabled` 后，按顺序运行 `/mcore pack scan`、`/mcore pack check [ID]`、`/mcore pack build`。最后一步才替换整个发布目录。`pack import` 同样发布完整工程，额外要求有独立蓝图。用 `pack clips`、`pack nodes` 和 `pack pose` 查询源文件。参数与下方同名 `admin` 子命令相同，`pack build` 对应 `admin convert`。旧命令保持可用。

## 玩家渲染偏好

在 Paper 上使用。查看菜单需要 `modelcore.preview` 和菜单模块。世界试显需要 `modelcore.world`、世界模块、发包通道和当前连接的资源包加载确认。偏好只在当前连接有效。共享展示与第三方显式指定的后端保持原样。

| 命令 | 用途 |
|---|---|
| `/mcore render status [模型ID]` | 查默认和当前模式。指定 ID 时列出可用目标的实际表示、原因与恢复办法。客户端光影状态记为 unknown |
| `/mcore render quality` | 优先使用支持该目标的 Ray |
| `/mcore render performance` | 私有世界优先 Native，可回退 Ray。图鉴优先静态卡片 |
| `/mcore render compatibility` | 私有世界只用 Native，菜单优先固定缩略图，缺少时报告限制 |
| `/mcore render menu post_fox` | 查看菜单，动态图可用箭头和指南针转动 |
| `/mcore render show post_fox idle` | 仅给自己显示世界模型。动作可省略 |
| `/mcore render stop`、`/mcore render reset` | 分别结束私有世界预览、恢复服务器模式 |

服主可在 [settings/rendering.yml](configuration.md) 锁定模式。实验版 Folia 不开放这组命令。

## 玩家预览

预览和目录查询需要 `modelcore.preview`，默认所有玩家拥有。服务端要支持对应视图，玩家需加载当前资源包。26.3 `mixed` 示例使用支持 GUI 的 Ray 主条目。先执行 `/modelcore catalog info post_fox`，确认有 `gui` 和 `idle`，再用 `/modelcore preview camera post_fox` 查看松林邮差狐。动态 Native 变体 `post_fox.native` 仅用于世界展示。

| 命令 | 作用 |
| --- | --- |
| `/modelcore preview` | 直接请求模型中心，菜单不可用时会提示原因 |
| `/modelcore preview menu [模型ID]` | 模型中心 |
| `/modelcore preview grid [模型ID]` | 多模型图鉴 |
| `/modelcore preview chest [模型ID] [动作]` | 箱子预览 |
| `/modelcore preview dialog [模型ID] [动作]` | 原版 Dialog 单模型预览 |
| `/modelcore preview camera [模型ID]` | 固定大模型工作室 |
| `/modelcore preview player [时装ID]` | 玩家全身像 |
| `/modelcore preview wardrobe [时装ID]` | 玩家试衣间 |
| `/modelcore preview stop` | 停止自己的预览交互，关闭预览箱子。若对话框仍在，按 Esc 关闭 |

玩家只能为自己打开预览。`/modelcore preview post_fox idle` 是 `/modelcore preview chest post_fox idle` 的简写。模型 ID 与视图名或 `stop` 重名时，写全 `chest`。只有 `chest` 和 `dialog` 接受动作参数。

控制台打开界面时，在视图名后写在线玩家的完整名字。将 `Alex` 换成实际玩家名。提交或发送成功后，仍要让玩家确认看到了模型。`preview stop` 只供玩家本人使用。

```text
modelcore preview camera Alex post_fox
modelcore preview chest Alex post_fox idle
```

## 模型目录

玩家和控制台都可以查当前生效的目录。`/modelcore catalog` 等同于 `/modelcore catalog list`。要查还没发布的源文件，用 `admin scan`。

| 命令 | 作用 |
| --- | --- |
| `/modelcore catalog list` | 列出模型、动作和时装 ID |
| `/modelcore catalog info <模型ID>` | 查看物品模型键和动作时长。有编译报告时还可查后端、能力和 Native 预算 |

## 模型物品

命令都需要 `modelcore.item`，默认所有玩家都能查看组件、图像和 CraftEngine 配置。`get` 和 `give` 还分别检查一项权限，默认只授予管理员。拥有 `modelcore.item.give` 的玩家也能把自己写成接收者。

| 命令 | 用法 |
| --- | --- |
| `/modelcore item get <模型ID> [动作] [数量]` | 给自己发放动画物品，仅限玩家，另需 `modelcore.item.get` |
| `/modelcore item give <玩家> <模型ID> [动作] [数量]` | 给指定在线玩家发放，使用完整玩家名，另需 `modelcore.item.give` |
| `/modelcore item component <模型ID> [动作]` | 输出可悬停、点击复制的 Adventure 文本组件和静态物品配置。组件使用动作起始帧的载体值，控制台需要至少一个已加载的世界 |
| `/modelcore item image <模型ID>` | 输出静态图像标签和 `images` 片段。服务端支持 Adventure 图像组件时还会输出组件 |
| `/modelcore item ce <模型ID> [动作]` | 输出 CraftEngine 静态 `item_model` 配置。可选动作只用于检查名称或序号 |

### 数量和补发

动作默认取序号 0，数量默认为 1，范围为整数 1 到 99。指定数量时必须先填动作。`/modelcore item get post_fox 5` 会查动作 5。要领 5 个，请用 `/modelcore item get post_fox idle 5`。

背包只放得下 3 个时，命令会报告已发放 3 个、剩余 2 个。已发放的物品留在背包里，剩余物品不会掉落或自动补发。腾出空间后只执行 `/modelcore item get post_fox idle 2`。再次发 5 个会多给 3 个。

控制台可用 `modelcore item give Alex post_fox idle 5`。在启用区域调度的环境中，跨区域发放只接受控制台请求，并交给接收玩家的调度器执行。玩家先离线可能使请求失效。没收到结果时先核对背包，再决定补发量。发放成功也不能证明客户端已加载资源包。

分组播放的 Native 模型由多个部件组成，无法直接做成独立动画物品。请改用 `/modelcore world place` 或 [`ModelCoreService.placeNative(...)`](world-displays.md)。

### CraftEngine 静态图像与物品

生成片段无需安装 CraftEngine（CE）。`item image` 适合聊天、Lore 和 GUI 标题。编译目录中先查 `text_image` 能力，使用手动目录时请自行确认资源包有独立 PNG。加载 ModelCore 资源包后可直接发送 Adventure 图像组件。

要在 CE 文本里使用松林邮差狐，运行 `/modelcore item image post_fox`。默认资源的标签为 `<image:modelcore:item/post_fox>`，下方为对应的 CE 配置片段。手动目录可能把别名映射到别的资源，请使用命令输出的实际路径。

```yaml
images:
  modelcore:item/post_fox:
    file: modelcore:item/post_fox.png
    font: modelcore:images
```

让 CE 构建时能读到 `assets/modelcore/textures/item/post_fox.png`，在 CE 配置里注册该图像，重建并[分发资源包](configuration.md)。让玩家加载新包，再在由 CE 解析的文本中使用标签。Paper 和原版客户端不会主动解析这个标签。

`item image` 显示静态贴图，`item ce` 生成使用 `paper` 的静态物品定义。整数 `custom_model_data` 无法表达 ModelCore 写入 `custom_model_data.colors[0]` 的动画时钟。要播放动作，用 `item get`、`item give` 或 [`ModelCoreService.renderItem(...)`](plugin-api.md)。

## 世界展示

```text
/modelcore world place <模型ID> [动作] [速度] [缩放]
/modelcore world follow <模型ID> [待机动作] [移动动作] [缩放]
/modelcore world follow <模型ID> <动作> - <缩放>
/modelcore world clear
/modelcore world clear all
```

`modelcore.world` 默认授予管理员。玩家加载当前资源包后可用 `place` 和 `follow`，每人合计最多 16 个。玩家执行 `world clear` 或离线时，会移除自己用这两条命令创建的预览。玩家或控制台执行 `world clear all` 还需要 `modelcore.world.clearall`，也默认授予管理员。它会清除所有玩家的命令预览，保留外部插件通过 API 创建的展示、背包物品和预览界面。

- `place` 在玩家前面放置模型。速度默认 1，可选 `0`（暂停）、`0.25`、`0.5`、`0.75`、`1`、`1.5`、`2`、`3`。要改缩放，先写动作和速度，例如 `/modelcore world place post_fox idle 1 0.5`。
- `follow` 在脚边横向 1.5 格处跟随玩家的位置和偏航角，动作以常速循环。省略动作时使用序号 0。只填一个动作时始终播放它。要同时设置缩放，在移动动作位置写 `-`，例如 `/modelcore world follow post_fox idle - 0.5`。玩家跨世界或跟随目标区块未加载时，跟随结束。
- 两个动作必须已导出，名称唯一且互不相同。模型起初待机，玩家水平移动时切换到行走，停下后恢复待机。动作可以填名称或从 0 开始的序号。名称含空格或移动动作名为 `-` 时请用序号。详见[切换阈值](world-displays.md#随宿主移动切换待机和行走)。
- 两种预览的缩放默认都是 1，范围为 0.1 到 16，最多三位小数。双输出模型按完整目录 ID 选择后端。用 `/modelcore world follow post_fox.native idle walk 1.5` 测试动态 Native，在同一物理条目里用序号 `0 1` 也可以。用 `/modelcore world place brass_skiff.native cruise 1 0.75` 播放晴空邮艇的巡航动作。

## 管理

以下命令供持有 `modelcore.reload` 的玩家和控制台使用，默认授予管理员。查询源文件、试编译和发布前，在 `plugins/ModelCore/config.yml` 里启用 `converter.enabled`，把 `converter.target` 设为服务端版本。变更目标或配置档后重启，只改开关时执行 `/modelcore admin modules reload`。`converter.profile` 选 `mixed` 时目标为 26.3，其他受支持版本用 `native-only`。`converter.project-root` 留空时使用 `plugins/ModelCore/`。

| 命令 | 作用 |
| --- | --- |
| `/modelcore admin scan [页]` | 扫描工程中的 ID、后端和相对路径，刷新源模型 ID 补全。此步不解码模型和图片 |
| `/modelcore admin clips <ID> [页]` | 在动作筛选和骨骼绑定前查看源动作名，便于从共享动画库选择动作 |
| `/modelcore admin nodes <ID> [页]` | 解析模型及附件，列出骨骼和挂点选择器 |
| `/modelcore admin pose <ID> <动作或-> <秒> <节点>` | 查询指定时刻的源姿态，返回可见性和模型空间坐标，单位为作者像素。`-` 表示主动作 |
| `/modelcore admin check [ID]` | 暂存试编译并校验，结束后清理，保留当前发布版本。指定 ID 时只编译该源模型及成对变体，跳过时装 |
| `/modelcore admin import` | 要求 `blueprints/` 下存在参与编译的模型，校验并发布**完整工程** |
| `/modelcore admin convert` | 编译、校验并发布完整工程，也可用于仅有 `models/` 或 `pack/gallery.json` 的工程 |
| `/modelcore admin modules [reload]` | 查看已关闭的模块和发包通道。加 `reload` 只[应用开关](modules.md)，不更换目录 |
| `/modelcore admin reload` | 先应用开关，再按转换器状态选择完整转换或重读手动目录 `models.tsv` |
| `/modelcore admin status [animation]` | 查看当前受管绑定、Native 实例、计费部件和运行时控制器的数量。Paper 加 `animation` 可查看前八个[控制器快照](animation-runtime.md)。[Folia 测试包](folia-scheduling.md)仅在控制台显示区域统计 |
| `/modelcore admin inspect <ID> [缩放] [动作]` | 从已校验的当前报告读取几何、逻辑展示数、尺寸、采样误差和诊断。默认缩放 1，默认范围覆盖全部动作 |
| `/modelcore admin diagnose cost start [ticks]`、`cost top [metric]`、`cost clear` | [按调用方采样成本](scene-components.md)，默认 200 刻，可选 1 至 1,200 刻 |
| `/modelcore admin diagnose <玩家> <模型ID> [实例] [details] [--clip <动作名>] [--view <parts\|frames\|ray>]` | 只读排查模型可见性。默认显示首个阻塞原因和下一步 |
| `/modelcore admin compat <玩家> <模型ID> [动作]` | 邀请该玩家试用临时的私有 Native 展示 |

`scan`、`clips` 和 `nodes` 每页 10 项，从第 1 页开始。`pose` 的秒数必须有限且非负，节点参数可含空格。
`inspect` 可用动作名或从 0 开始的动作序号。缩放和动作只影响显示的包围盒尺寸，单位为格。
手动目录缺少编译报告，无法使用 `inspect`。后台查询与构建同一时间只运行一项，等上一项返回后再执行下一项。

`admin reload` 不会重读 `config.yml` 或刷新运行中的模板。编译、校验和安装期间请等待最终结果。验证失败时修正输入再试，成功发布后仍需确认玩家已经加载新包。更换发布版本时会清理原有命令预览。

### 排查模型可见性

在 Paper 上，持有 `modelcore.reload` 的玩家和控制台可以诊断在线玩家。Folia 测试版不开放诊断或试显。模型和动作来自已发布的目录。省略实例时只检查资源、模块和能力，包括当前版本的资源包回执。实例参数接受 Tab 补全的短标识（`d-` 加 12 位十六进制字符），也接受现有展示部件的 UUID。实例重新创建后请重新补全。

管理员也可以从模型中心诊断自己的当前模型，或在 `catalog info` 和 `admin status` 找到命令入口。模型中心的结果发到聊天栏。

```text
/modelcore admin diagnose Alex post_fox --clip idle
/modelcore admin diagnose Alex post_fox d-0123456789ab details --view frames
```

将 `Alex` 换成玩家的完整名字，将示例短标识换成 Tab 补全给出的实例。`--clip` 检查指定动作是否已发布。`--view` 要求选中实例，用于检查当前实例与动作是否支持指定表示。这两个选项都不会切换动作或显示方式。动作名有空格时用双引号，例如 `--clip "walk cycle"`。默认的 `post_fox` 示例没有导出 `native_frames`，因此 `--view frames` 可用于检查该表示不可用的情况。

`details` 会显示资源包分发方、期望与部署版本的摘要和最近回执。选中实例后还会显示实际渲染方式、回退原因、区块发送、展示传输和隔离。输出区分服务端记录、推断和未知。展示传输单独列出 Bukkit 实体、Paper 发包或 CraftEngine 发包。诊断省略签名 URL、绝对路径、原始 UUID、玩家私有配置和观察者名单。

`LOADED` 表示当前连接对该资源版本有成功回执或外部确认。`UNMANAGED` 时客户端加载状态未知。资源包回执和服务端的投递记录都无法确认玩家看到了什么，也无法识别 Iris。

### 临时兼容试显

如果当前资源包已获确认，玩家仍只看到代理盒，可以在 Paper 上邀请本人试显。例如，已发布 26.3 `mixed` 示例且包含 `post_fox` 的 Native 变体时，可运行下面的命令。

```text
/modelcore admin compat Alex post_fox idle
```

目标玩家点击邀请后，服务端才会在玩家面前创建临时试显，并且只向该连接发包。动态 Native 资源使用 `PARTS`，静态 Native 资源使用单个物品展示。看到画面后，点击单独的确认按钮记住本次连接的偏好。

确认后，持有 `modelcore.world` 的玩家可以用 `/modelcore compat show post_fox idle` 自己发起新的临时试显。`/modelcore compat reset` 会结束当前试显并清除自己的偏好。断线或关闭世界展示模块也会清除偏好。试显邀请有效 60 秒，展示最多保留 30 秒。已有实例和其他玩家的显示保持原样。

试显需要启用世界展示模块，且当前资源包、Native 资源和所选动作都要通过检查。只有可按连接隔离的发包传输才允许试显。Bukkit 实体路径会拒绝这项请求，避免将私有内容公开展示。因此，服务端可用 Native 模型和该玩家可进行私有试显是两项独立的检查。

### 模板管理

这三条命令同样需要 `modelcore.reload`，可在关闭转换器时使用。

| 命令 | 作用 |
| --- | --- |
| `/modelcore admin template reload` | 后台重读当前语言文件、工程根目录的 `templates.yml` 和 `templates/images/`。等待完成提示 |
| `/modelcore admin template list` | 列出已加载的模板 ID |
| `/modelcore admin template info <ID>` | 用默认变量解析模板，查询模型 ID、画布宽高、模型大小及前后景层数 |

模板校验失败时保留原模板。若 `templates.yml` 不存在，重载会得到空模板列表。语言文件在检查模板前生效。`info` 不检查模型是否已经发布，也不会打开预览。修改图片或字体依赖的布局后，按[模板说明](templates.md)重新构建和分发资源包，再刷新模板。

在 `/modelcore admin template info` 后输入空格再按 Tab，可补全已加载的模板 ID。

### 导入一个带动作的模型

仓库的 [示例蓝图](../../blueprints/wayfarers/) 已包含三对 `.bbmodel` 和同名 `.ui.json`。使用仓库根目录作为 26.3 `mixed` 工程时可直接运行下面的命令。另建工程时将三对文件一起放到 `blueprints/wayfarers/`。[默认清单](../../pack/gallery.json) 为 `[]`，无需重复登记。源文件查询使用主 ID，发布后用 `.native` 查询动态 Native 变体。

```text
/modelcore admin scan
/modelcore admin clips post_fox
/modelcore admin nodes post_fox
/modelcore admin pose post_fox sniff 0.5 bone:head
/modelcore admin pose brass_skiff cruise 0.5 bone:rudder
/modelcore admin pose tide_coffer open 1 locator:lid_handle
/modelcore admin check post_fox
/modelcore admin import
/modelcore admin inspect post_fox.native 1 walk
```

`check` 可以预热缓存。`import`、`convert` 和开启转换器时的 `reload` 会检查输入和已发布制品，完整命中可跳过重建。另见[配置和资源包分发](configuration.md)及[附件与动作筛选](models.md)。

## 实现模块

- [`ModelCoreCommand`](../../plugin/src/lab/modelcore/ModelCoreCommand.java) 负责分组路由、权限过滤、帮助和补全。
- [`PreviewCommand`](../../plugin/src/lab/modelcore/PreviewCommand.java) 负责模型、玩家和时装预览。
- [`ItemCommand`](../../plugin/src/lab/modelcore/ItemCommand.java) 负责渲染组件、CraftEngine 配置和物品发放。
- [`WorldCommand`](../../plugin/src/lab/modelcore/WorldCommand.java) 负责世界模型放置、跟随与清理。
- [`AdminCommand`](../../plugin/src/lab/modelcore/AdminCommand.java) 处理管理命令与查询结果，[`ConverterService`](../../plugin/src/lab/modelcore/ConverterService.java) 在后台执行查询、试编译和发布前校验。
