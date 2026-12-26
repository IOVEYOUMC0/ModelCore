[简体中文](COMMANDS.md) | [English](COMMANDS_EN.md)

# ModelCore 命令

根命令由独立模块路由。玩家直接使用 `/modelcore` 时打开箱子预览。

## 预览

预览命令需要 `modelcore.preview`，默认所有玩家拥有。

| 命令 | 作用 |
| --- | --- |
| `/modelcore menu [模型ID]` | 模型中心 |
| `/modelcore grid [模型ID]` | 多模型图鉴 |
| `/modelcore chest [模型ID] [动作]` | 箱子预览 |
| `/modelcore dialog [模型ID] [动作]` | 单模型 Dialog 预览 |
| `/modelcore camera [模型ID]` | 固定大模型工作台与四个字体按钮 |
| `/modelcore player [时装ID]` | 玩家全身与装扮预览 |
| `/modelcore wardrobe [时装ID]` | 玩家试衣间 |
| `/modelcore list` | 列出模型、动作和时装 ID |
| `/modelcore stop` | 关闭当前预览 |

控制台可在模式后指定在线玩家：

```text
/modelcore camera <在线玩家> [模型ID]
```

## 世界预览

```text
/modelcore world <模型ID> [动作] [速度] [缩放]
/modelcore world clear
/modelcore world clear all
```

放置和清除自己的预览需要 `modelcore.world`。清除所有人的预览需要 `modelcore.world.clearall`。

## 管理

| 命令 | 作用 |
| --- | --- |
| `/modelcore reload` | 转换器关闭时重载现有目录；开启时调用构建器并热重载 |
| `/modelcore convert` | 调用配置的离线构建器，验证并热重载新制品 |
| `/modelcore help` | 显示分组命令摘要 |
| `/modelcore help preview` | 完整预览命令说明 |
| `/modelcore help world` | 世界预览说明 |
| `/modelcore help admin` | 管理与转换说明 |

管理命令需要 `modelcore.reload`。根命令不再统一要求预览权限，因此只负责 reload 或世界预览的管理员可以使用对应模块。Tab 补全会隐藏发送者无权使用的分组和子命令。

## 插件模块

- `ModelCore` 只处理 Bukkit 启用、停用和事件委托。
- `ModelCoreCommand` 是根路由器，负责模块分派、分组帮助与权限感知补全。
- `PreviewCommand` 管目录、动作、Dialog、工作室、图鉴与玩家预览。
- `WorldCommand` 管世界模型放置、数量、动作、速度和缩放参数。
- `AdminCommand` 管 reload、convert、暂存制品安装、热重载和资源包发布。
- `ModelCoreRuntime` 持有可热替换的目录、预览会话、世界展示、外部 API 与事件生命周期。
- `ModelCoreStorage` 集中处理数据目录、当前图鉴和生成目录解析。
