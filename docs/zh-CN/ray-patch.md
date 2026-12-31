# Ray 片元优化与离屏验证

[English](../en/ray-patch.md) · [渲染后端](rendering.md) · [构建方法](building.md)

重新构建插件或 CLI，用新版重新生成含 Ray 的 26.3 资源包，部署后让客户端重新加载。单独替换服务器 JAR 不会更新客户端已经加载的着色器。纯 Native 包不使用此路径。自行合成 Iris 示例的项目也要重新生成示例包。

## 着色器变化

- [trace.glsl](../../pack/shaders/trace.glsl) 在需要局部变换时读取旋转信息。描边对盒子检查面可见性，对盒子和三角形检查透明挖孔，找到首个有效覆盖就返回。
- [GUI](../../pack/shaders/gui_fragment.glsl) 和[世界](../../pack/shaders/world_fragment.glsl)共用材质、光照模式和法线解析。自发光、环境光及纯深度通道跳过法线恢复。方向光仍保留镜像和单面薄片背面光照。
- 世界透明模型保留逐层着色与合色。每一层都可能影响颜色，抖动阈值只选择写入深度的层。Iris 阴影沿用相同的深度规则。

## 当前工作树实测

用合并前的本地着色器目录作基线，在 Intel RaptorLake-S Mobile、OpenGL 4.5.0、驱动 32.0.101.7085 上比较 453 个离屏视图，共 5,967,926 像素。每张图都有可见像素。RGBA8 颜色和启用深度的视图中读回的深度均无差异。

| 通道 | 视图 | 原显式读取次数 | 优化后 | 减少 |
| --- | ---: | ---: | ---: | ---: |
| GUI 文字 | 220 | 36,092,608 | 31,803,493 | 11.88% |
| 世界物品 | 187 | 30,677,611 | 26,884,911 | 12.36% |
| 描边 | 46 | 7,787,099 | 5,023,481 | 35.49% |
| 合计 | 453 | 74,557,318 | 63,711,885 | 14.55% |

插桩只统计最终留在每个像素上的片元执行的显式 `texelFetch`。计数不包括被丢弃或覆盖的片元，也无法推断缓存命中、带宽或帧率。场景包含大量自发光参考材质，单独的方向光补充组中 GUI 和世界物品分别减少 4.86% 和 4.66%。

对 26.3 普通包和开启 Mesh 的包，分别按两种深度范围执行 ShaderC 编译和 SPIR-V 接口反射，四组各 37 个受影响管线实例全部通过。尚未以此结果验证 Vulkan 设备管线、Iris 客户端翻译或实际游戏帧率。

## 复现

使用 JDK 25、Python、NumPy、Pillow、支持 OpenGL 4.5 的驱动。设置 `JAVA_HOME`、指向原版 26.3 客户端 JAR 的 `MODELCORE_CLIENT_JAR`，以及含 `1.21.11/runtime.json` 的 `MODELCORE_RUNTIME_ROOT`。该 JSON 的 `classpath` 需含 LWJGL、GLFW、OpenGL、本机库与 Gson。离屏工具通过显式整数顶点指针绑定 UV1 和 UV2，避免本次实测驱动在 DSA 绑定时读错覆盖层坐标。

在仓库根目录运行。第一条命令需要合并前的着色器目录，报告路径必须是新文件。第二条命令需要给三个 Wayfarers 模型开启 `menu_thumbnail` 后生成的包。

```sh
python tools/bench/ray_compare.py path/to/before/pack/shaders --report ray-comparison.json
python tools/bench/menu_gpu.py path/to/ModelCore.zip --scale 3
python -m unittest discover -s tests -p test_ray_shading.py
```

菜单测量只绘制 90×90 的选中项和三张 36×36 卡片，固定在 0.37 秒，交替执行三种策略。每种预热 10 次，再统计 100 次 GPU 时间。脚本还会逐像素检查混合页面的各区域与对应的动态或静态区域一致。
