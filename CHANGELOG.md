# ModelCore 更新日志

[English](CHANGELOG_EN.md) · [项目首页](README.md) · [使用文档](docs/zh-CN/README.md)

## 开发中

### 服主与模型作者

- 默认工程包含[邮艇、邮差狐、秘匣和越野车](examples/README.md)。每款模型都有独立导出配置。旧示例保留在测试夹具中，自定义工程可以继续使用现有目录。
- [蓝图与资源工程](docs/zh-CN/models.md)支持动作筛选、几何 LOD、组件选区和 [Native 发光纹理](docs/zh-CN/models.md#native-light)。[模板](docs/zh-CN/templates.md)可以叠加图片、模型和提示文字。
- [模块开关](docs/zh-CN/modules.md)按功能释放命令、服务、监听器和实例。已注册的 CraftEngine 行为需要重启服务器才能变更。使用[命令与权限](docs/zh-CN/commands.md)检查路径、资源状态和可见性。
- [世界展示](docs/zh-CN/world-displays.md)支持按观察者选择显示方式、控制更新预算、绑定实体和诊断。部署前核对[版本与光影限制](docs/zh-CN/compatibility.md)。

### 插件开发者

- [API 2 修订 6](docs/zh-CN/plugin-api.md)提供能力协商、[插件资源注册](docs/zh-CN/plugin-resources.md)、只读菜单和场景控制。独立示例从打包后的 API 编译。
- [多模型动画同步](docs/zh-CN/plugin-api.md#多模型动画同步)支持时间、进度、累计位移和自定义驱动，处理变速、倒放、相位偏移、批量绑定和中途加入。按后端预检精度与限制。
- [运行时扩展](docs/zh-CN/runtime-extensions.md)覆盖骨骼采样、挂点、附件、通道混合、个人外观与弹簧。CraftEngine 的模型提供方和家具元素均可选。
- [教学场景](docs/zh-CN/scene-tutorial.md)和 [Blockbench 编辑工具](docs/zh-CN/scene-editor.md)支持时间轴、相机和目标投影。[方块结构](docs/zh-CN/block-structures.md)可引用原版纹理、剔除相邻封闭面并通过可选适配读取自定义方块。

### 验证与实验

- [双基线构建](docs/zh-CN/building.md)分别输出 Java 25 和 Java 21 制品。[Folia 测试包](docs/zh-CN/folia-scheduling.md)在 26.3-31 验证了两个区域的调度与重连。正式插件仍不支持 Folia。
- 26.3 的 [Mesh 实机试验](docs/zh-CN/rendering.md)在 OpenGL 和 Vulkan 均出现空白。四款模型的 Java 与 Python 严格对照通过，越野车与源几何仍有 [21 条边缘样本](examples/rover/README.md)。
- [单窗教学标注](tools/experiments/ponder/README.md)在独立 26.3 测试包中验证了随动引线、双语排版、动态数字和可选 PlaceholderAPI。发行插件不加载这套实验代码。

## 基础能力

- 渲染管线包含 Ray、实验性 Mesh 和原版 Native，使用 Java 编译器、Composer 与 CLI 生成和校验资源包，保留 Python 参考编码器。
- V5 动画编码支持刚性网格、附件、跳变关键帧与翻页贴图。共享采样端点、折叠刚性子树和构建缓存降低重复开销。
- Paper 插件提供资源包分发、菜单预览、物品和世界展示。Native 可按目标版本导出，数据包展示可共享，资源不变时可保留预览。
