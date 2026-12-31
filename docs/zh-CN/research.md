# 2026-12-27 模型动画实验

[English](../en/research.md) · [文档目录](README.md)

这组实验使用 2026 年 12 月 27 日的 22b3820 工作树。下表只保留用于解释现有设计的样本。当前部署应查阅[世界展示](world-displays.md)、[性能测量](performance.md)和[兼容性](compatibility.md)。

| 对照 | 可以从数据确认的结果 |
|---|---|
| [观察者扫描](../compiler/archive/scans.csv) | 同区块 1,024 组、80 名静止模拟观察者，每刻 P50 从 1.546 降到 0.169 ms。稀疏场景接近，频繁重连略升 |
| [稳态元数据](../compiler/archive/codec-summary.json) | 10 Hz 下每名观察者从 3,800 降到 350 B/s，减少 90.8%。不含压缩、入场和资源下载 |
| [客户端解析](../compiler/archive/cpu-summary.json) | 26.3 十实体约 705 ns，单实体约 477 ns，两者仍有 10 个模型层 |
| [离屏 GPU](../compiler/archive/gpu-backends.json) | RTX 5070 Laptop，640×360，距离 3 格，预变换合批且未开 Iris。Ray 69.84 μs，纯 Native 3.55 μs，混合包 Native 4.29 μs。不能推算整机 FPS |

[八款光影对照](../compiler/archive/shader-grid.png)只覆盖 26.3 OpenGL 世界模型。旧实验工程与原始归档不随插件分发。
