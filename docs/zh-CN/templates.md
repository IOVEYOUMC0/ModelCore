# 用 YAML 制作模型提示卡

[English](../en/templates.md) · [文档目录](README.md)

这张提示卡把松林邮差狐放在中央，左上角有一个小方框。第二张卡在右上角和左下角各加一颗星。服主可以直接调画布、模型和装饰。现有命令能重载和查询模板，**显示卡片还需要插件调用 `renderTemplate`**。只放一个 YAML 文件不会自动给物品添加 Lore。

## 安装示例

1. 在 26.3 `mixed` 工程中保留 [post_fox.bbmodel](../../blueprints/wayfarers/post_fox.bbmodel) 和 [post_fox.ui.json](../../blueprints/wayfarers/post_fox.ui.json)。提示卡默认用 Ray 条目 `post_fox` 的 `idle`。动态 Native 变体 `post_fox.native` 不支持 GUI 和模型提示卡。按[正式部署](configuration.md)设置 `converter.project-root`，新装默认为 `plugins/ModelCore/project/`，留空时工程根为 `plugins/ModelCore/`。
2. 将 [templates.yml](../examples/templates.yml) 放在工程根目录。将 [frame.png](../examples/images/frame.png) 放到 `templates/images/frame.png`，将 [star.png](../examples/images/badge/star.png) 放到 `templates/images/badge/star.png`。不要省略 `badge/`。
3. 用 `/modelcore admin check` 试编译，成功后执行 `/modelcore admin convert`。也可以用 [CLI](building.md) 编译并部署完整目录。让玩家加载正确的 ZIP，确认 `LOADED`。
4. 以有 `modelcore.reload` 权限的身份依次执行下列[命令](commands.md)，等重载结束再查询。核对 `base_card` 和 `animated_card` 两个 ID，再用 `/modelcore catalog info post_fox` 核对 `model_tooltip` 能力与 `idle`。模板注册时检查定义和布局，渲染时才查模型和动作。

```text
/modelcore admin template reload
/modelcore admin template list
/modelcore admin template info base_card
```

## 完整文件

```yaml
templates:
  base_card:
    variables:
      model: post_fox
      clip: idle
    canvas:
      width: 112
      height: 98
    model:
      id: "${model}"
      animation: "${clip}"
      size: 64
      x: 0
      y: 2
      scale: 1
      speed: 1
      auto-rotate: true
      yaw: 0
      pitch: 10
      background: transparent
      borderless: false
    background:
      - image: frame
        x: 4
        y: 4
        scale: 1

  animated_card:
    extends: base_card
    variables:
      clip: idle
    model:
      speed: 1.5
      auto-rotate: false
      yaw: 35
      pitch: 5
    background:
      - image: frame
        x: 4
        y: 4
        scale: 1
      - image: badge/star
        x: 83
        y: 8
        scale: .75
    foreground:
      - image: badge/star
        x: 8
        y: 76
        scale: .5
```

`animated_card` 继承方框和模型设置，关闭自动旋转，以 1.5 倍速播放。`extends` 只能引用同一文件中的模板。映射逐层合并，列表整组替换，所以子模板的背景列表要再写一次方框。

## 调整布局和动作

| 字段 | 单位、默认值与范围 |
|---|---|
| `canvas.width`、`canvas.height` | GUI 像素，默认 96 × 88，宽 24–160，高 24–158。实际高度按 `ceil((height + 2) / 10) * 10 - 2` 向上对齐 |
| `model.id`、`model.animation` | ID 必填。留空动作使用序号 0，指定名称时须在所有动作页中唯一 |
| `model.size`、`model.x`、`model.y` | 默认边长 48。相对中心向右、向下为正，默认偏移均为 0。每轴扣除两倍偏移绝对值后至少留 18 像素。显式边长至少 18 且要放得下，0 自动适配，带框时自动边长再减 2 |
| `model.scale` | 在模型框内缩放，默认 1，范围 0.5–2。不会改变画布 |
| `model.auto-rotate`、`model.yaw`、`model.pitch` | 默认自动旋转。固定朝向时设为 `false`。偏航默认 0°，取有限数值。俯仰默认 10°，范围 −70° 到 70° |
| `model.speed`、`model.paused` | 默认 1、`false`。可用 0、0.25、0.5、0.75、1、1.5、2、3。速度为 0 或暂停时停在首帧并停转 |
| `model.background`、`model.border` | 底色默认 `transparent`，边框默认 `'#72628f'`。颜色用带引号的 `'#RRGGBB'` 或 RGB 整数。边框需不透明 |
| `background`、`foreground` | 图层合计最多 32。`image` 不带扩展名。`x`、`y` 从左上角起算，默认 0。`scale` 默认为 1，范围 0.5–2，步长 0.25。缩放后须完整落在画布内 |

`model.borderless` 默认为 `true`。示例设为 `false` 显示边框，可同时用 `model.border` 指定颜色。Java 构建器的 `border(...)` 会开启边框，要隐藏时最后调用 `borderless(true)`。

`templates.yml` 最大 1 MiB，最多 256 个模板，ID 满足 `[a-z0-9_-]{1,48}`。图片 ID 用小写字母、数字、下划线、连字符和分目录的 `/`，最长 96 字符。最多 32 张源 PNG，单张不超过 4 MiB，宽高各不超过 128 像素。只打包用到的图片规格。

## 传变量并显示卡片

在 `variables` 中提供所有占位符的默认值。调用方可按名称覆盖。`${model}` 等占位符只放在 `model` 下接受字符串的字段，如 ID、动作名或十六进制颜色。替换结果是字符串。`speed: "${v}"` 即使给 `v` 数值默认值也会报错，请直接写 `speed: 1.5`。布尔值也直接写。画布和图片布局不支持变量。

在 Paper 主线程上，使用[查到的服务](plugin-api.md) `service` 和在线玩家 `viewer`，引入 `java.util.Map` 和 `net.kyori.adventure.text.Component`。玩家悬停聊天里的 松林邮差狐 就能看卡片。换成 `animated_card` 可检查星星位置。

```java
var variables = Map.of("model", "post_fox", "clip", "idle");
var card = service.renderTemplate(viewer, "base_card", variables, Component.text("松林邮差狐"));
viewer.sendMessage(Component.text("松林邮差狐").hoverEvent(card.hoverEvent()));
```

保留另外两对示例文件时，传入 `Map.of("model", "brass_skiff", "clip", "cruise")` 可预览晴空邮艇，`Map.of("model", "tide_coffer", "clip", "reveal")` 可预览潮汐秘匣。记得同步修改聊天文字和备用文本。

`service.template(id, variables)` 可先取解析结果。`TemplateRenderer` 复用 `TooltipRenderer`，把两组图按列表顺序分别追加到首行和末行。字体用独立的 `U+E000` 字形。避免靠同一行的重叠顺序遮住模型。物品逐行用 `lore()`，Dialog 用 `component()`。资源包更新后重新生成组件。

`card.status()` 为 `READY` 才有模型。`PACK_NOT_LOADED` 先查玩家本次连接，`UNKNOWN_MODEL`、`UNKNOWN_ANIMATION` 或 `AMBIGUOUS_ANIMATION` 查目录。`UNSUPPORTED_MODEL`、`UNSUPPORTED_PACK` 或 `UNSUPPORTED_CLIENT` 要核对 Ray、Tooltip 元数据和客户端支持。服务或模板不可用时还可能得到 `UNAVAILABLE`。失败时只显示传入的备用文本。

## 改完后重载什么

- 只改现有模型的动作、朝向、大小、偏移或图片的水平位置，执行 `/modelcore admin template reload`，再生成卡片。
- 换 PNG、图片缩放、纵坐标、顺序、数量、模板 ID 或前景起始行时，重新构建、分发并确认包，再重载模板。字体名含模板、区域和下标。字体的 `ascent` 为 `7 - y + baseline`，背景基线为 0，前景为 `(rows - 1) * 10`，改画布高度也可能影响它。`convert` 不刷新运行中的模板列表。
- 图片缺失时先看相对路径和大小写。越界时把缩放后的宽高加到坐标上检查。继承环或解析失败会保留上次有效模板，语言文件可能已独立更新。移走或清空模板文件再重载会清空列表。
