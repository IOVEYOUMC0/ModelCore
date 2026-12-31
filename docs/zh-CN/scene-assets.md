# 资源变体、独立编译与远景实验

[English](../en/scene-assets.md) · [构建指南](building.md) · [角色与挂点](model-roles.md) · [目录](README.md)

## 独立编译器

编译 CLI 需要 JDK 25，运行 JAR 可以使用 Java 21。下列命令从仓库根目录执行，不启动游戏或服务端。输出使用新目录，缓存路径相对于项目。保留上次成功构建的目录，待新目录通过 `check` 后再部署。

```sh
./gradlew :modelcore-cli:jar
java -jar cli/build/libs/ModelCore-CLI.jar validate --project examples/roles --human
java -jar cli/build/libs/ModelCore-CLI.jar inspect --project examples/roles --model pot --json
java -jar cli/build/libs/ModelCore-CLI.jar optimize --project examples/roles --model pot --output build/asset-hints
java -jar cli/build/libs/ModelCore-CLI.jar compile --project examples/roles --model pot --cache ../../build/asset-cache --output build/asset-pot
java -jar cli/build/libs/ModelCore-CLI.jar build-pack --project examples/roles --cache ../../build/asset-cache --output build/asset-demo
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/asset-demo
```

- `validate` 和 `inspect` 共用源码读取、骨骼检查和动画绑定。默认输出一个 JSON 对象，`--human` 适合终端。检查通过后还要用真实构建验证后端限制。两条命令及 `optimize` 支持 `--model` 选择资源键或物理模型 ID。
- `dependencies` 从产物指向输入，`dependents` 反向查询。`models[].inputs` 是读取过的相对路径和摘要，`-` 表示可选文件尚不存在。共享输入可能有多个消费者。模板图表示声明的依赖，最终缓存按已解析配置和实际读取的依赖判定。
- `compile` 使用物理 ID 构建一个预览及其配对后端，省略 `--model` 即完整构建。`build-pack` 生成完整包，支持原有构建参数。`optimize` 运行 Native 保守遮挡检查，列出可移除和保留的面，纯 Ray 条目解释限制。可额外写入 `optimization.json`，不改原文件。
- 检查失败时退出码非零。查看 `diagnostics` 中的资源键、文件、原因和建议。需要特定平台运行时的扩展资源须先在外部提供本地材料。CLI 不解析插件注册表。
- 使用与构建相同的 `--target`、`--profile` 及 `--ray-steps` 运行 `inspect`，读取 `models[].products[].cacheKey`。在相同项目下运行 `cache-inspect --cache ../../build/asset-cache --key <64位摘要>` 校验产物，独立读取时可直接指定绝对缓存路径。缓存必须存在，错误、过期、截断或目标不符都会失败，不会重建。

## 命名空间与继承

可选的项目根文件 `model-resources.json` 向现有目录附加变体，不改变原有 `.ui.json`。下面的项目在 `parts/` 下存放一个 `worker.geo.json`、一份 `shared.animation.json` 以及 `base.png` 和 `blue.png`。几何使用 [maid_a](../../examples/roles/blueprints/workers/maid_a.geo.json) 的骨架。只在 `models` 下列出要导出的条目。

```json
{
  "templates": {
    "demo:base": {
      "file": "parts/worker.geo.json",
      "texture": "base.png",
      "backend": "native",
      "native_motion": true,
      "animation": "idle",
      "animation_file": "shared.animation.json",
      "required_bones": ["/body/right_arm/grip"]
    }
  },
  "models": {
    "demo:one": {"extends": "demo:base", "texture": "blue.png"},
    "demo:two": {"extends": "demo:base", "references": {"animation_file": "demo:one"}},
    "other:one": {"extends": "demo:two"}
  }
}
```

`file` 从项目根目录定位，贴图和动作路径相对于几何文件夹。默认目录 ID 为 `demo__one`，也可显式指定 `id`。顺序为单一父项、`references` 从其他定义拷贝同名字段、最后应用本项覆盖。父项的 `id` 和 `name` 不继承。对象递归合并，数组整体替换，`null` 删除继承值并恢复编译器默认行为。每项独立解析，拒绝缺项、引用环和目录 ID 冲突。`required_bones` 用于检查兼容性，建议填写完整路径。

[三变体测试](../../java-pack/test/lab/modelcore/pack/ResourceVariantsTest.java) 中，只换第一套皮肤后其余两套命中成品缓存。修改公共动作后，三套都重新绑定动作和编译后端产物，复用三次绑定姿态几何。原始 JSON 和贴图仍需校验。单独的几何缓存适用于外部动画的 Bedrock 主模型。内嵌动画的 `.bbmodel` 继续采用整模型缓存，曲线更新仍按模型批次处理。

## 缓存原型与实测

沿用 `modelcore-v5` 的校验和、读写锁及临时文件替换。成品校验编译器、目标、后端和骨架、曲线、材质、产品的独立版本。旧缓存缺少版本信息会按未命中处理。几何段限定 4 MiB，单个缓存包展开上限 24 MiB。提供源文件的常规构建可以重新生成损坏的缓存。该缓存供本地工具使用，不作为发布格式。

以 `examples/roles`、26.3 混合包、JDK 25、单工作线程、512 MiB 堆上限测试。每次在新 JVM 内执行原有 `build` 命令，每轮冷构建使用新缓存，随后在另一输出目录热构建。预热一轮后采集三轮。计时使用进程墙钟和 CLI 内部计时，工作集峰值由 Windows GetProcessMemoryInfo 读取。

| 项目 | 冷构建 | 热构建 |
| --- | --- | --- |
| 进程耗时中位数（范围），ms | 1962（1916–1991） | 1422（1377–1446） |
| 构建内部中位数（范围），ms | 1188（1146–1225） | 663（639–680） |
| 工作集峰值范围，MiB | 184.7–191.9 | 142.7–148.7 |
| 成品缓存命中 | 0/8 | 8/8 |

测量时缓存目录为 278725–278730 B，资源包 106138 B。每一对冷热 ZIP 逐字节一致。改动前旧缓存也能跨进程命中 8/8，三轮内部中位数为 1191/639 ms。两轮工作树内嵌着色器不同，这些数据只说明跨进程复用有效，不能证明新格式加速。

## Blockbench 工具原型

1. 在插件管理器中从本地文件加载 [modelcore_scene.js](../../tools/blockbench/modelcore_scene.js)，打开自己的模型。在工具菜单选择 **ModelCore Scenes**。
2. 检查立方体、动态骨骼、估计 RGBA 字节及可能隐藏的面。候选仅依据同组未旋转立方体重合的接触平面，透明、换装和动画仍需人工核验。工具不会删除几何。选择骨骼并确认 **Select bone** 可在编辑器定位。
3. 填写目录 ID、挂点或标签，使用 **Set slot or add tag**。各项目拥有独立缓冲和 20 步撤销，支持重做。关闭项目前使用 **Export companion** 保存。**Import JSON companion** 只读本工具生成的 JSON 形式 YAML，保留未知字段。请勿用它覆盖已有的普通 YAML。
4. 将导出的 `roles` 合并到 `templates.yml` 后执行 `roles` 和 `build-pack`。调用插件读取 `component-tags.<模型 ID>` 为 `Map<String,List<String>>`，传给 `Components.Query.tag(name, tags)`。组件标签由调用者提供，服务端不会自动安装。
5. [离线测试](../../tools/blockbench/modelcore_scene.test.js) 通过 8 项，覆盖模型检查和场景时间轴。另在 Blockbench 5.2.4 实际打开[场景编辑器](scene-editor.md)，导出双机器教学，重开后第二次导出一致。经 CLI 校验后在游戏中播放，等待点为第 40 刻。编辑器显示源立方体，CLI 可能按可见性、导入选项或发光面拆分得到不同结果。

## 八方向远景替身

[独立实验](../../tools/bench/impostor.py) 仅在手动运行时生成资源。准备 JDK 25、Python、NumPy、Pillow、OpenGL 4.5 和 [离屏运行库](ray-patch.md)，设置 `JAVA_HOME` 与 `MODELCORE_RUNTIME_ROOT`，后者包含 `1.21.11/runtime.json`。执行 `python tools/bench/impostor.py build/impostor-trial`，使用新目录。结果包括八张透明 PNG、`cards.png` 与 `results.json`。

取现有潮汐秘匣的静止姿态，在构建目录内编译真实 Native 网格。按根骨骼自动去掉不超过 3.75 作者像素的细节，306 面降至 174 面。固定正交视口、12° 俯视、45° 一档、单光源、最近邻采样。八张 96×96 PNG 共 11245 B，未压缩 RGBA 占 294912 B，原图 PNG 为 1364 B。未计图集填充和 mip 级别。

NVIDIA GeForce RTX 5070 Laptop、OpenGL 4.5、610.62。使用 GlBench 离屏计时查询，预热 20 次后交替绘制三轮，每轮 100 次。表中为单批 GPU 时间 P50 / P95 / P99 / 峰值（µs）。这里使用简化光照、真实导出几何和贴图，未计客户端其他阶段。

| 场景 | 全精度 | 减面 | 替身 |
| --- | --- | --- | --- |
| 1 × 192² | 2.688 / 3.008 / 3.139 / 5.536 | 2.400 / 2.560 / 2.592 / 3.968 | 1.536 / 1.600 / 1.760 / 6.656 |
| 100 × 48² | 16.832 / 17.218 / 17.408 / 21.664 | 12.672 / 12.928 / 13.060 / 19.488 | 3.616 / 3.840 / 3.969 / 5.664 |
| 4 × 192² (overlap) | 4.832 / 4.898 / 5.088 / 5.952 | 4.224 / 4.258 / 4.353 / 6.592 | 2.368 / 2.432 / 2.563 / 5.312 |

精确正面替身与源离屏图逐像素一致，八个方向均无裁边。转到 22° 仍保持正面时有 553 个像素透明状态不同，直接跨一档有 723 个。改变灯光后的重叠区 RGB 平均绝对误差为 20.751/255。相同正面减面网格与完整网格相差 28 个透明像素，重叠区误差为 1.767/255。

模拟两名相邻观察者，初始 21° 和 24° 选不同方向，随后使用 2.5° 角度滞回。16 和 32 格两级阈值各有 2 格滞回。选中、交互或要求精确骨骼时恢复完整几何。一圈匀速旋转时，替身需额外切换 8 次，固定减面网格为 0 次。这里只计变化次数。真实服务器流量、客户端帧时间和光影兼容性未实测。由于视角跳变、固定光照和同步成本，保持独立实验，不启用自动切换。

## 定向回归

```sh
./gradlew :modelcore-pack:test --tests '*ResourceVariantsTest' --tests '*CachedProductTest' --tests '*CacheTest' :modelcore-cli:test --tests '*AssetCommandsTest'
node --test tools/blockbench/modelcore_scene.test.js
```
