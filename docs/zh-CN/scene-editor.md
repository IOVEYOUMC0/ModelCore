# 从 Blockbench 到教学菜单

[English](../en/scene-editor.md) · [安装教学插件](scene-tutorial.md) · [机器示例](plugin-resources.md) · [方块结构](block-structures.md)

[ModelCore Scenes](../../tools/blockbench/modelcore_scene.js) 是可选的编辑器原型。使用 Blockbench 的本地插件入口加载该文件，从「工具」打开 **ModelCore Scene Timeline**。另一个 **ModelCore Scenes** 命令用于检查当前模型。实测版本为 Blockbench 5.2.4。

## 两个模型的练习

1. 打开 [paired.json](../../examples/tutorial/scenes/paired.json)，或新建 `workshop:paired`，时长 80 刻。添加 `drive` 和 `output`，模型分别填 `workshop:crusher` 和 `local:crusher`，视口分别填 `left` 和 `meter`。
2. **Model / NBT** 可读本地 bbmodel、Bedrock 几何或 Java 结构文件。也可选当前项目，载入动作，再选定位器。拖动节点，用 X、Y、Z 对齐同级节点，或用 Undo、Redo 回退。方框预览用于检查布局、相机和顺序，最终材质、半透明、文字、遮挡和动画均以游戏实测为准。
3. 两个 `play` 事件从 0 刻开始，`working` 动作分别正向和反向运行。添加相机过渡，8 刻给 `drive` 的 `gear` 染色，16 刻标注 `output` 的 `gear`。在 40 刻放 `wait_for_input` 并设置步骤 `lesson:pause`，继续后让相机回到全景。拖动播放头、播放和暂停检查轨道。
4. 用 **Export JSON** 写到新文件，重开后再导出核对。场景文件保存资源引用，编辑器临时预览数据不写回模型。拒绝载入的未知字段或版本应保留原文件。CLI 第一次只查语法、引用关系、时间和轨道。第二次把 `build/scenes-published` 换成含两种模型和相应视口的完整发布目录。

```powershell
node --test tools/blockbench/modelcore_scene.test.js
java -jar cli/build/libs/ModelCore-CLI.jar scene --file examples/tutorial/scenes/paired.json
java -jar cli/build/libs/ModelCore-CLI.jar scene --file examples/tutorial/scenes/paired.json --output build/scenes-published
```

安装 [Workshop](plugin-resources.md)，并将同一机器的 `models` 目录复制到 `plugins/Workshop/extra/models`，重建并加载合包。若旧目录没有 `meter`，重新部署示例侧车。把场景放入 `plugins/PressLesson/scenes/paired.json`。有 `presslesson.use`、`presslesson.file` 和 `modelcore.preview` 的玩家可执行 `/presslesson file paired`。示例会在 40 刻等待，继续至 80 刻结束。多模型教学用标题采样，仍会重开箱子。

暂停在第 40 刻时，标题应同时显示“输出轮”和“观察转向”。悬停在绿色染料上检查完整文字，重播后第 16 刻之前不应残留标注。另见[世界挂点与文字](scene-tutorial.md)。

## 在自己的插件中使用

版本 1 使用 `version`、`id`、`duration`、`models` 和 `timeline`。文本事件可带本地化键、`text` 与 `zh`。文件大小最多 1 MiB。使用 API 2 修订 6 和配套 Composer。在拥有线程校验新目录后再切换场景。

```java
var document = lab.modelcore.composer.SceneDocument.parse("paired.json", json);
var program = SceneProgram.resolveMenu(api, document);
try (var session = program.timeline().play(startTick, false)) {
    var state = session.advance(startTick);
    var page = program.menu(state, program.camera(state));
    var caption = program.caption(state, java.util.Locale.ENGLISH);
}
```

上例只读取第一帧。保留每名观察者各自的 session，持续传入单调递增的服务器 tick，并通过 [只读菜单](plugin-resources.md) 提交新页。退出时关闭会话与展示。目录换代时检查 `program.current(api)`。解析失败保留原程序，不要把旧引用继续套在新资源上。世界展示使用 `SceneProgram.resolve`、`scene()` 和 `apply`，由插件负责绑定实际展示。`hint`、`item` 是表现数据，调用者决定呈现方式。
