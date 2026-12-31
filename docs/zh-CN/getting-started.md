# 在测试服预览松林邮差狐

[English](../en/getting-started.md) · [文档目录](README.md)

先在没有开启光影的原版 26.3 客户端上试一次。准备一个独立的 Paper 或 Purpur 26.3 测试服、JDK 25 和一个有 `modelcore.world` 权限的测试账号。下面用仓库自带的 `mixed` 画廊和手动预装方式，不需要建下载站。其他客户端请先看[版本选择](compatibility.md)。

## 1. 从仓库根目录构建

确认 `java -version` 和 Gradle 使用同一套 JDK 25。Windows 用第一条命令，Linux 和 macOS 用第二条。

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-plugin:jar
```

```sh
./gradlew :modelcore-cli:jar :modelcore-plugin:jar
```

接着在同一目录执行三条 Java 命令。输出目录必须是新的或空的，已经有同名目录就换一个名称，后续路径也一起换。

```text
java -jar cli/build/libs/ModelCore-CLI.jar scan
java -jar cli/build/libs/ModelCore-CLI.jar build --output build/fox-demo
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/fox-demo
```

[默认蓝图](../../blueprints/wayfarers/)有 `brass_skiff`、`post_fox`、`tide_coffer` 和 `trail_rover`，各生成一个 Ray 条目和一个 `.native` 条目。`scan` 还会列出本地导入的模型。检查 `build/fox-demo/models.tsv` 中 `post_fox` 这一行有 `idle`、`walk`、`sniff`，确认 `check` 返回 `"ok":true`。

## 2. 手动安装这一份构建

1. 正常停服。把 `plugin/build/libs/ModelCore.jar` 放入测试服的 `plugins/`，建立 `plugins/ModelCore/catalog/`，把 `build/fox-demo/models.tsv` 放在其中。保留默认的 `converter.enabled: false`。
2. 将同一输出目录的 `ModelCore.zip` 原样放入测试客户端的 `resourcepacks/`，在游戏中启用并等待加载完成。不要把 `ModelCore-module.zip` 当作客户端包。
3. 启动服务器，确认日志显示已载入 ModelCore 和模型数量，再用测试账号加入。手动模式下服务端无法确认玩家是否装对了包。要自动下发、使用动态 Native 轨迹或模板，请按[正式部署](configuration.md)加载完整制品。

## 3. 逐步检查画面

在游戏内执行以下命令。预览和目录默认开放，放置与清场默认需要管理员权限。

| 输入 | 应看到的结果 |
|---|---|
| `/modelcore catalog list` | 已加载的目录包含 `post_fox` 和 `idle` |
| `/modelcore preview camera post_fox` | 大模型工作室。点箭头转 15°，试一次缩放，再按 Esc |
| `/modelcore preview chest post_fox` | 箱子界面出现同一只松林邮差狐。关闭界面，必要时用 `/modelcore preview stop` 结束会话 |
| `/modelcore preview chest trail_rover door_left` | 用同一个资源包查看越野车驾驶侧车门的动作。完整部署后还可试用[部件检查器](scene-inspector.md)和[驾驶示例](scene-motion.md) |
| `/modelcore world place post_fox idle` | 前方已加载区块中出现播放待机动作的模型 |
| `/modelcore world clear` | 自己的放置和跟随预览消失，其他玩家的预览保留 |

没有模型时，先用 `/modelcore catalog info post_fox` 检查 ID，再对照客户端启用的 ZIP。只在世界里出现盒子时，按[光影排查](rendering.md#shader-box)生成 Native 变体。试用结束后可以停服移除这次安装的测试插件和目录，在客户端停用示例包。

## 4. 在自己的插件中使用

先执行 `/mcore render status post_fox` 检查菜单和世界各能用哪种表示。若光影下只看到盒子，执行 `/mcore render compatibility`，再用 `/mcore render show post_fox` 检查私有 Native 展示。需要对应世界权限和发包通道。试完用 `/mcore render stop` 和 `/mcore render reset` 恢复。

按[第一个机器插件](plugin-resources.md)安装 Workshop。`/machine status` 显示已发布且玩家加载完成后，执行 `/machine menu`。用同一份资源练习[双视口](preview-controls.md)，或安装 [PressLesson](scene-tutorial.md) 体验机械与厨锅两种教学。
