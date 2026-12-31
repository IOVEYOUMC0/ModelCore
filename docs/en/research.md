# Model animation experiments from 2026-12-27

[简体中文](../zh-CN/research.md) · [Documentation](README.md)

These measurements came from the December 27, 2026 working tree at 22b3820. Only samples relevant to current design decisions are retained here. See [world displays](world-displays.md), [performance](performance.md) and [compatibility](compatibility.md) for deployment guidance.

| Comparison | What the data shows |
|---|---|
| [Viewer scans](../compiler/archive/scans.csv) | For 1,024 groups in one chunk and 80 stationary simulated viewers, P50 per tick fell from 1.546 to 0.169 ms. Sparse scenes barely changed. Frequent reconnects cost slightly more |
| [Steady-state metadata](../compiler/archive/codec-summary.json) | At 10 Hz, each viewer went from 3,800 to 350 B/s, a 90.8% reduction before compression, excluding initial spawns and resource downloads |
| [Client item resolution](../compiler/archive/cpu-summary.json) | In 26.3, ten entities took about 705 ns and one took about 477 ns. Both still drew 10 model layers |
| [Off-screen GPU](../compiler/archive/gpu-backends.json) | RTX 5070 Laptop, 640×360, 3 blocks away, pretransformed batches without Iris. Ray took 69.84 μs, Native alone 3.55 μs and Native in a mixed pack 4.29 μs. These timings cannot predict game FPS |

The [eight shader pack captures](../compiler/archive/shader-grid.png) cover only 26.3 OpenGL world models. The historical experimental project and raw archives are separate from plugin distribution.
