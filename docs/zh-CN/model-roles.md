# 角色映射、批量预检与机器参数

[English](../en/model-roles.md) · [完整配置与模型](../../examples/roles/templates.yml) · [插件示例](../../examples/integration/RoleExample.java) · [部位交互](part-interaction.md) · [箱子预览](menu-preview.md)

## 四个可构建的样例

用 Java 21 或更高版本在仓库根目录执行以下命令。默认混合包面向原版 26.3 客户端。项目包含三套原创简化角色和一台带活动锅盖、内容物及蒸汽的机器。每个逻辑模型都有 Ray 主条目和 Native 动态变体。

```sh
java -jar cli/build/libs/ModelCore-CLI.jar roles --project examples/roles
java -jar cli/build/libs/ModelCore-CLI.jar build --project examples/roles --output build/roles-demo
```

在服务端使用同一个项目目录的 `templates.yml`，按[构建和部署说明](building.md)部署生成物。模板加载和资源包部署各有生命周期。重载任一项后，重新取得角色，按需重建交互注册和显示投影。调用方检查 API 2 修订 4 和 `MODEL_ROLES`。需要启用 `modules.api` 与 `modules.templates`，精确挂点还需 `modules.bone-points` 和已导出的 Native 骨架。

## 解析规则

1. 在项目的 `templates.yml` 中，`role-defaults` 的键是以斜杠结尾的项目相对目录。父目录先应用。随后合并现有预览模板上声明的角色字段，按模板 ID 排序，使用默认变量展开得到的模型 ID。最后按 `roles.<模型 ID>` 覆盖。子映射递归合并，数组整体替换。一个逻辑模型对应一个角色。
2. `slots` 的 `point` 支持完整路径、规范键、唯一短名或 ID。完整路径可省略开头的斜杠。短名歧义会列出候选。挂载的 `offset` 使用局部方块单位，`rotation` 是 XYZ 角度，`scale` 为正比例。交互区域直接以挂点为原点，使用作者像素，独立于物品校准。
3. 挂点默认可选，动作默认必需。缺少必需项时 `ready()` 为假，原模型仍能展示。可选缺项保留在 `issues()` 中。动作按 `clips` 顺序挑选第一个唯一匹配。命名标记取最早时刻，缺失时 `fallback-phase` 乘实际时长得到秒数。没有回退就报告缺项。回退时间不会产生虚构的 Bukkit 事件。
4. `api.role(id)` 查询当前部署。可通过 `api.role(id, mapping)` 直接提供同结构的 Java Map。两者和 CLI 都调用同一个解析器。预检命令读取源文件，按逻辑模型分组，报告几何、动画、映射、候选和问题。运行时根据实际导出节点、动作页和标记再次检查。源文件中存在的节点可能没有导出。

| 逻辑模型 | 主手 | 工作动作 | 触发时刻 |
| --- | --- | --- | --- |
| maid_a | body/right_arm/grip | harvest | impact，0.55 秒 |
| maid_b | Body/RightArm/ItemR | hoe_use | impact，0.55 秒 |
| maid_c | ri_tlm_item_right | swing 备选 | 回退到 55% |
| pot | bowl 物品槽 | fill、raise_lid | 外部进度值 |

导入获得授权的 BM 或 MEG 导出资产时，先准备 ModelCore 的通用 manifest 和策略文件，再用 `import --format manifest --project DIR --policy FILE --output NEW_DIR --roles TEMPLATE_FILE`。输出的 `preflight` 给出分项报告。导入器不会改写来源或自动安装建议。原项目专有行为和脚本仍由调用方处理。导入后的目录为 `blueprints/model-<id>/`，请据此填写目录规则。

## 调用方法

```java
var role = api.role(display.modelId()).orElseThrow();
if (!role.ready()) {
    owner.getLogger().warning(role.modelId() + " " + role.issues());
    return;
}
var state = role.parametersState().set("progress", 0.65)
    .set("lid_open", true).item("contents", food);
var world = state.project(display);
var limitations = world.apply();
var page = new MenuPreview.Page(role.modelId()).frame(state.frame());
```

`state` 由调用方持有，所有修改和显示操作在所属线程完成。每批写入后调用 `apply()`，检查返回的逐项限制。关闭展示时调用 `world.close()`，它只释放自己持有的轨道、挂载和同步组。传 `null` 清空物品。物品和菜单帧都会复制。菜单句柄使用 `update(state.frame())` 获取新的只读快照。设置 `steaming` 后使用 `world.show(owner, player, priority)` 安装可独立关闭的观察者图层，后续调用句柄的 `update(state.appearance(), priority)`。

| 路径 | 支持范围 |
| --- | --- |
| Native PARTS | 开启 runtime_animation 后，数值和开关分别驱动暂停轨道并静默定位。图层名称、优先级和目标动作由映射决定。动态挂载和观察者图层需要相应模块及发包传输。 |
| Native FRAMES | 对允许离散采样的闭合循环，先写入进度，再使用 `state.projectLoop(display, sync, owner, groupId, "progress")`。用 `display.representation(player, FRAMES)` 选择观察者。缺帧、程序化修正、不兼容的循环会拒绝绑定。 |
| Ray 或单动作载体 | 仅显示一个暂停动作。优先使用 `menu: true` 指定的动作，其次按优先级选择。其余值仍存在状态里。三维挂载和任意部位遮罩需要 Native。菜单无对应能力时使用已生成的静态图。 |

用 `state.inspect(display, kind)` 查看支持、近似或资源缺失原因。Ray 需要匹配的客户端资源包。独立 Ray 只支持显式固定交互区。要保留动态命中区域，使用 Native 逻辑实例并按能力选择观察者表现。外观替换后若节点名不兼容，旧部位和挂载不能自动迁移，需使用新角色重新绑定。

角色任务可参照 `RoleExample.Operation`。由玩法插件为一次操作保存一个逻辑时钟和已处理标志，变更外观、观察者或 LOD 不创建新任务。若使用真实标记订阅，限定到当前实例和播放代次，避免同时把逻辑时钟和渲染事件用作触发源。预览不运行玩法逻辑。
