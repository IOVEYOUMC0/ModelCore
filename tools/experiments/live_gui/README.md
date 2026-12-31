# 单窗口预览实验 · Live inventory preview

带引线和文字的独立教学实验使用第 22 槽，见[中文说明](../ponder/README.md)或 [English guide](../ponder/README_EN.md)。

这是独立的 26.3 可行性实验，只用于本机共享 QA。生产插件没有加载这些类。不要把测试 ZIP 用作服主资源包。它会接管 cutout 物品入口，其他物品走原版分支。动态标题、第三方光影和任意模型都没有在这个实验中获得通用支持。

The production renderer and API do not load this experiment. It drives an ordinary 54-slot chest through a real server-owned item in slot 20. One model variant plus one RGB tint changes the whole view atomically. No client extension is required to render it. The optional read-only probe measures screen lifetime and pixels before presentation. This is a local test pack for the 26.3 item pipeline. Keep it off public servers.

## 准备与还原 / Setup and rollback

1. 在仓库根目录检查 `python -B tools/qa.py status`。仅用空闲、可恢复的[共享测试端](../../../docs/zh-CN/qa.md)。保留原插件、包、配置、世界和测试玩家物品。使用 Java 25、Python、Pillow、NumPy，准备 26.3 Paper 的 `qa/server/runtime/26.3` 和已编译的 `qa/client/classes/classpath.arg`。本地端口 29739 仅绑定回环。
2. 使用与测试工程配套的 26.3 mixed 包，含 `trail_rover`、`post_fox`、`gear_lesson`。车的第 4 号动作、门选区第 2 位、狐狸和教学第 1 号动作是夹具约定。保留选择导出。C 版验证动作和选区，D 版仅测时钟与过渡。换模型或改变动作顺序时先核对对应的 `models.tsv` 和报告。
3. 在没有同名文件的新输出目录生成插件、脚本、两种实验包。下例使用 PowerShell。把 `$source` 改成已有 mixed 包的实际路径。

```powershell
$test = 'tools/experiments/live_gui'
$out = 'build/gui-qa'
$source = 'build/gui-source/ModelCore.zip'
.\gradlew.bat :modelcore-plugin:jar :modelcore-api:jar :modelcore-api:sceneInspectorJar :modelcore-api:pressLessonJar
python -B "$test/compile.py" $out
python -B "$test/cases.py" $out
python -B "$test/pack.py" $source "$out/live.zip"
python -B "$test/pack.py" $source "$out/timed.zip" --transition
```

4. 在已停机的测试端部署匹配的 ModelCore 与原始制品目录。将 `api/build/examples/` 下的 `PressLesson.jar`、`SceneInspector.jar` 和 `$out/LiveGui.jar` 放入测试端插件目录。将 C 版 `live.zip` 放入 `plugins/LiveGui/live.zip`。仅在测试配置中暂时留空 `settings/pack.yml` 的 `converter.resource-pack.url`，由测试插件在加载成功后确认。仅本机 AuditA、AuditB 测试玩家可用，需有 QA 操作权限。运行 `python -B tools/qa.py serve --version 26.3`，等服务端和目录均就绪。
5. 从另一个终端在同一目录按需运行。每次使用新用例名。获取数据后正常关闭测试端，移出 LiveGui 测试插件及测试包，恢复原始配置、制品和存档。`inventory` 会发给测试角色 11 个黏土球，`clock` 会变更测试世界时间和冻结状态。运行前查询并记下游戏规则，异常退出时执行 `tick unfreeze` 并恢复 `advance_time` 原值。没有这两项的独立环境时跳过对应脚本。

Use an idle managed QA workspace, prebuilt Java 25 client harness and Paper 26.3 runtime. Deploy the matching server catalog and example JARs. Put the experimental JAR in the QA plugins directory and its archive in `plugins/LiveGui/live.zip`. Leave only the QA pack URL blank. Use loopback operators AuditA and AuditB. Keep a copy of all prior QA files. The inventory case adds 11 clay balls. The clock case changes the QA world time and freezes ticks. Unfreeze on interruption and restore the original game rule, world, packs, settings and plugins when done.

## Reproduction / 单独复跑

```powershell
python -B "$test/run.py" $out baseline "$out/cases/baseline.json"
python -B "$test/run.py" $out vanilla "$out/cases/vanilla.json" --capture vanilla
python -B "$test/run.py" $out script "$out/cases/script.json"
python -B "$test/analyze.py" "$out/baseline" "$out/vanilla" "$out/script"
python -B "$test/sheet.py" "$out/script"
python -B "$test/video.py" "$out/script" ffmpeg
python -B "$test/reference.py" $source "$out/script"
```

- `baseline` compares the fixed title, PressLesson and ordinary item updates. `trace` follows the original title caller. `probes` tests clocks and four colours. `latency`, `motion` and `cost` measure latency, 5/10/20 Hz updates, title refresh and idle. `lesson`, `clicks`, `inventory`, `cycles`, `disconnect` and `resize` cover interaction. `small` needs `--width 1280 --height 720`. `large` requests GUI scale 4 at 1920×1080. Use `python -B "$test/pair.py" $out mixed --alternate` for OpenGL A plus Vulkan B. `--capture vanilla` removes the pixel probe. The QA input harness still automates the game.
- For D, with no connected players switch the test file to `timed.zip` under the name `live.zip`. A new join reads it. Use `transition`, `smooth`, `sample60`, `lowfps` and `clock`. For long motion cases use `--capture motion`. Set `--fps 60` for `sample60` and `--fps 25` for `lowfps`.
- For `overlap` and `wrap` use a fresh run directory such as `$out/D2` and run `compile.py` and `cases.py` there too. Use the same timed pack, `--fps 60 --capture motion`. Start `wrap` about a minute before a multiple of 24000 actual game ticks. Check `time query gametime`. Setting the daylight clock does not move this counter. Require the recorded start at tick 23994 and a completed segment.
- Run `analyze.py` on each captured directory. `review.py $out` consumes the full named C and D suite and creates `review.json` and `transitions.csv`. Use `links.csv` for discrete controls. The visible-change threshold excludes the parameter stripe and counts more than 50 interior pixels with a channel difference over 10. A state change alone does not count.
- 在各次运行的输出目录检查记录。`events.jsonl` 和 `packets.csv` 来自测试服。`frames.csv`、`init.csv`、`clock.csv` 和 `pixels.zlib` 来自可选探针。`results.json` 记录实际设置和驱动执行结果。无探针组保留游戏截图，不伪造缺失的逐帧数据。
