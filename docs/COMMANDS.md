[English](COMMANDS_EN.md)

# ModelCore 命令

命令按玩家、目录、世界展示和管理任务分组。直接输入 `/modelcore` 会打开模型中心。

## 玩家预览

预览命令需要 `modelcore.preview`，默认所有玩家拥有。

| 命令 | 作用 |
| --- | --- |
| `/modelcore preview` | 打开模型中心 |
| `/modelcore preview menu [模型ID]` | 模型中心 |
| `/modelcore preview grid [模型ID]` | 多模型图鉴 |
| `/modelcore preview chest [模型ID] [动作]` | 箱子预览 |
| `/modelcore preview dialog [模型ID] [动作]` | 原版 Dialog 单模型预览 |
| `/modelcore preview camera [模型ID]` | 固定大模型工作室 |
| `/modelcore preview player [时装ID]` | 玩家全身像 |
| `/modelcore preview wardrobe [时装ID]` | 玩家试衣间 |
| `/modelcore preview stop` | 关闭当前预览 |

控制台命令需要先指定在线玩家。

```text
/modelcore preview camera <在线玩家> [模型ID]
```

## 模型目录

| 命令 | 作用 |
| --- | --- |
| `/modelcore catalog list` | 列出模型、动作和时装 ID |
| `/modelcore catalog info <模型ID>` | 查看后端、动作时长、能力和 Native 预算 |

## 模型物品

模型物品命令需要 `modelcore.item`，默认所有玩家都能查看组件、图像与 CraftEngine 配置。
`get` 和 `give` 会在背包中生成实际物品，各自的额外权限默认只授予管理员。
授予 `modelcore.item.give` 的玩家也能将自己指定为接收者。

| 命令 | 作用 |
| --- | --- |
| `/modelcore item get <模型ID> [动作] [数量]` | 给自己发放完整动画物品，额外需要 `modelcore.item.get` |
| `/modelcore item give <玩家> <模型ID> [动作] [数量]` | 给在线玩家发放，额外需要 `modelcore.item.give` |
| `/modelcore item component <模型ID> [动作]` | 输出带悬停说明和复制动作的 Adventure 文本组件 |
| `/modelcore item image <模型ID>` | 输出 ModelCore 图像组件、CE `<image:...>` 文本和 `images` 配置片段 |
| `/modelcore item ce <模型ID>` | 输出可粘贴到 CraftEngine 的静态 `item_model` 定义 |

CraftEngine 的公开 `custom_model_data` 处理器是整数路径，不能表达 ModelCore 的动画颜色载体。
因此 `item ce` 只输出静态物品模型的配置片段，动态动作应继续使用 `item get/give` 或
`ModelCoreService.renderItem(...)`。

`item image` 适合聊天、Lore、GUI 标题和其他需要图像文本的位置。它会同时输出三项内容。Adventure
组件在 ModelCore 资源包加载后可以直接发送。`<image:modelcore:item/<模型ID>>` 是 CraftEngine 语法，
必须先在 CE 配置中加入命令输出的 `images` 片段。Paper 和原版客户端不会自行解析 `<image:...>`。
该 CE 图像是模型 PNG 的静态视图，不携带 ModelCore 几何动画时钟。

## 世界展示

```text
/modelcore world place <模型ID> [动作] [速度] [缩放]
/modelcore world clear
/modelcore world clear all
```

放置和清除自己的预览需要 `modelcore.world`。清除所有人的预览需要 `modelcore.world.clearall`。

## 管理

| 命令 | 作用 |
| --- | --- |
| `/modelcore admin reload` | 重载当前目录，转换器开启时先生成新制品 |
| `/modelcore admin convert` | 调用 Java 构建器、校验并热重载新制品 |
| `/modelcore help [分组]` | 查看总览或某个分组的帮助 |

管理命令需要 `modelcore.reload`。Tab 补全只显示发送者有权限使用的分组和参数。

## 实现模块

- `ModelCoreCommand` 负责分组路由、权限过滤、帮助和补全。
- `PreviewCommand` 负责模型、玩家和时装预览。
- `ItemCommand` 负责渲染组件、CraftEngine 配置和物品发放。
- `WorldCommand` 负责世界模型放置与清理。
- `AdminCommand` 负责目录重载、转换、校验、资源包发布和热重载。
