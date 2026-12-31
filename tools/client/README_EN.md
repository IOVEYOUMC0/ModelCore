# Vanilla client test bench

[简体中文](README.md) · [Documentation home](../../docs/en/README.md) · [Performance](../../docs/en/performance.md)

[run.py](run.py) launches the local vanilla 26.3 client. [Bench.java](Bench.java) runs in the same JVM and follows JSON steps to open screens, capture images and measure frame times. It uses an offline single-player flat world by default. To check plugin permissions, resource pack delivery or button responses, start the [shared QA server](../../docs/en/qa.md) and use `--server A`. Neither mode requires mods or bytecode changes.

## Prepare the environment

1. Run the commands below from the repository root. Use Python 3, JDK 25, a graphical session and an existing 26.3 client installation with matching libraries, native dependencies and assets. `run.py` uses the Python standard library and compiles `Bench.java` at startup. It does not download the client.
2. The launcher uses `MODELCORE_RUNTIME` when set, then the repository's `qa/runtime/26.3/runtime.json`, then `.modelcore/runtime/26.3/runtime.json` under your home directory. Use absolute paths because the child process changes directories. The manifest needs all four fields below.
3. Single player and viewer A share `qa/client/`. A simultaneous viewer B uses `qa/client-b/`. Each profile has an exclusive lock and retains compiled classes and cached downloads. Each launch replaces options and test pack slots. Single player recreates only `saves/bench/`. Connecting leaves the server world in place. Use `--output` for results. Reusing filenames overwrites logs and captures. `compat.py` recreates its result subdirectories. Keep results outside the server and client profiles.

| Field | Value |
| --- | --- |
| `client` | Vanilla client JAR containing `version.json` for the release and world format |
| `original_classpath` | Complete classpath string including that same client JAR and its libraries. Use semicolons on Windows and colons on Linux and macOS |
| `assets` | Local assets root |
| `asset_index` | Asset index ID for the client |

`--java` takes precedence over `MODELCORE_JAVA`. Otherwise the launcher looks for `bin/java` under `JAVA_HOME`, `MODELCORE_JAVA_HOME`, then `.jdks/java-25` under your home directory. It uses the adjacent `javac` unless you set `MODELCORE_JAVAC`. For long Unix domain socket paths, set `MODELCORE_UDS` to a short directory exclusive to this run and remove it afterwards.

## Test the plugin

Start the shared server with a mixed pack containing `trail_rover` and `post_fox`. The [multiplayer script](qa-preview.json) captures the moving door and model grid.

```powershell
python -B tools/client/run.py --server A --script tools/client/qa-preview.json --output build/qa-preview
```

A multiplayer `command` records submission only. Check `wait_screen`, `state`, screenshots and server logs for the response. Multiplayer `pack_loaded` also requires an active `server/` pack. First-download cache warnings still fail strict runs. Compare the downloaded SHA-1 with the published ZIP. Reserve `tp`, `camera`, `game_time`, inline dialogs, `open_container_title` and datapack installation for single player.

## Minimal single-player scene

Prepare a results directory in PowerShell.

```powershell
$work = "build/client-scene"
New-Item -ItemType Directory -Path $work -Force
```

On Linux or macOS, run `work=build/client-scene && mkdir -p "$work"` in the shell. Save this as `scene.json` in that directory using UTF-8 without a BOM.

```json
{
  "options": {"guiScale": 2},
  "stop_on_error": true,
  "steps": [
    {"open_container_title": {"text": "ModelCore"}, "rows": 3, "items": {"13": "minecraft:compass"}},
    {"screenshot": "open.png"},
    {"close_screen": true},
    {"screenshot": "closed.png"}
  ]
}
```

Run a vanilla control first. For the second run, [build a mixed 26.3 pack](../../docs/en/building.md). Replace `dist` with the directory from that build.

```text
python -B -X utf8 tools/client/run.py --script "$work/scene.json" --output "$work/vanilla"
python -B -X utf8 tools/client/run.py --script "$work/scene.json" --pack dist/ModelCore.zip --output "$work/packed"
```

Check that both `open.png` captures show a three-row chest with a compass in the center. Both `closed.png` captures should show the world again. This checks opening and closing the screen. To inspect a specific model, [generate model scenes](#generate-model-scenes).

## Check the result

Read `results.json` in each output directory and compare its entries with the screenshots and `client.log`. `steps.json` contains the expanded script. Raw measurements go to `measure-<name>.json`.

- By default, exit code 0 requires `passed`, `finished`, `ok` and `pack_loaded` to be true, with no run error or classified log findings. Verify `environment.version`, `environment.backend`, `environment.packs`, `gpu`, `driver`, `width`, `height` and `gui_scale`. `backend_requested` records the requested backend. `pack_loaded` checks selected pack names and a specific load error. It cannot verify model appearance or the contents of the requested release.
- Each step records `step`, `ok` and `ms`, plus `result` or `error` where available. Screenshots record fields including `screen`, `camera` and `game_time`. The `log` field groups repeated findings under `shader`, `texture`, `model`, `font`, `pack` and `crash`.
- If no results file appears, check the environment, script and compiler output. Startup failures can leave `load-failed.png`, `crash-<attempt>.txt` or `hs_err-<attempt>.log`. Retries recreate the single-player world and preserve multiplayer server state. Logs and same-name captures can be overwritten. Verify `attempt`, `exit_code` and the recorded steps before relying on any leftover files.
- Retain only necessary results with private information removed. The client exits when its driver disappears. On timeout the driver stops only the child process it started.

### Recheck a historical scene

The [V3 test project](../../tests/fixtures/v3/) contains `manta`. For the default pack, use the postal fox example below. Fix the camera at `[0, 1.1, -4, 0, 0]`, hide the HUD, freeze time and capture an empty scene. Use `summon` from [scenes.py](scenes.py) to create the display. Capture `game_time` 0 and 10. Open a chest with `chest_title` and `CHEST_ITEMS`, close it and capture another frame. Remove the test display, restore time to 0 and compare the empty scene.

One automated single-player run used vanilla 26.3 OpenGL, Java 25.0.3, an RTX 5070 Laptop, NVIDIA 610.62, 1280×720 and GUI scale 3. The client JAR and resource pack SHA-256 prefixes were `4508d006323f` and `3da0c6c7fbbe`. All 21 steps passed. The two fin poses differed by 27,744 RGB pixels. The closed chest matched tick 10 and the final clear matched the initial scene, with 0 changed pixels in each pair. Camera and driver changes affect counts. Keep controls from the same run.

## Launch options

| Option | Behavior |
| --- | --- |
| `--script`, `--output` | Required script file and run directory |
| `--server A`, `--server B` | Connect to the loopback server as AuditA or AuditB. Omit for single player |
| `--pack` | Local resource pack ZIP or directory. Repeat for higher-priority packs. Omit for vanilla in single player |
| `--datapack` | Repeatable datapack ZIP or directory. Paths under `datapacks` in a script resolve relative to that script |
| `--backend` | `opengl` by default, or `vulkan` |
| `--width`, `--height` | Default 1280×720 with GUI scale 3 |
| `--java`, `--jvm=-Xint` | Java executable and additional JVM arguments. Repeat `--jvm` as needed. The example argument is for debugging only |
| `--timeout`, `--retries` | Default 300 seconds per launch and at most 2 attempts including the first for known native crashes. Set at least 1 attempt |
| `--lenient` | Record classified warnings and errors without counting them against the exit code. Step and pack failures still count |
| `--keep` | Accepted for compatibility. Profile reuse is automatic |
| `--visible` | Windows moves the default window off-screen and tries to avoid stealing focus. Set this option to show it. Other systems lack the same hiding mechanism |

## Scripts

Use an array of steps or an object with `steps`, `options`, `datapacks` and `stop_on_error`. The launcher writes `options` to `options.txt`. Put the action first in every step object. The script normally continues after a failure. Set `"stop_on_error": true` to stop on a required failure. Mark optional steps with `"optional": true`. Omit `optional` on required steps. The current implementation checks for the key's presence, so even `false` makes a failure optional.

The table shows step fragments. Replace `x`, `y`, `z`, `yaw`, `pitch`, `n` and ellipses. Commands run with full permissions in the single-player world. Use trusted scripts and keep screenshot and measurement names relative to the output directory.

| Step | Meaning |
|---|---|
| `{"command": "summon …"}`, `{"commands": […]}` | Runs with full permissions in single player and fails the step on command failure. Multiplayer submits with the player’s own permissions. |
| `{"wait_screen": "ContainerScreen"}`, `{"state": true}` | Wait up to 15 seconds for a screen, or record the screen, display count, packs and actual view settings |
| `{"tp": [x,y,z,yaw,pitch]}` | Teleports the player's feet, keeps the player airborne, and waits for chunk compilation. Ground level is y=0 and yaw 0 faces +Z. |
| `{"camera": [x,y,z,yaw,pitch]}` | Same as `tp`, but the coordinates specify the eye position. |
| `{"screenshot": "a.png"}` | Reads the main framebuffer after three rendered frames, or after `"frames": n`, with exact pixel output. |
| `{"open_dialog": "ns:id"}` or inline JSON | Opens a dialog. Use `"pause": false` to keep the integrated server running. |
| `{"open_container_title": {"text":"ModelCore"}, "rows": 6, "items": {"49": "minecraft:compass"}}` | Opens a chest with 1 to 6 rows and zero-based slots. Items may be complete ItemStack JSON. |
| `{"close_screen": true}` | Closes the screen and returns the pointer to its default position. |
| `{"hover": [x,y]}`, `{"click": [x,y], "button": 1}`, `{"drag": [x0,y0,x1,y1]}`, `{"scroll": -3, "at": [x,y]}` | GUI input in screen coordinates. Button 1 is left, 2 middle and 3 right. The pointer starts at (0,0). |
| `{"gui_scale": n}`, `{"window": [w,h]}`, `{"hide_hud": true}` | Window and GUI scale changes report the effective values. Vanilla may reduce a GUI scale that does not fit. |
| `{"time": "noon"}` | Sets the world time. The default is noon with time frozen. |
| `{"freeze": true}`, `{"tick_step": n}` | Equivalent to `tick freeze` and single-stepping. Newly created display entities need several ticks before they become visible while frozen. |
| `{"game_time": n}` | Sets game time. While frozen, the shader's `GameTime` follows n/24000 within a 24000-tick window. |
| `{"measure": {"name": "x", "frames": 600, "warmup": 200, "max_seconds": 60}}` | Collects a frame-time measurement as described below. |
| `{"reload": true}` | Reloads resource packs, like F3+T. |
| `{"wait_ticks": n}`, `{"wait_frames": n}`, `{"wait_ms": n}`, `{"log": "…"}` | Waits or records a diagnostic marker. |
| `{"for": "t", "in": [0,5,10], "steps": [{"game_time": "${t}"}, {"screenshot": "f${t}.png"}]}` | Expands a loop. |

## Generate model scenes

For [scenes.py](scenes.py) and [performance.py](performance.py), `--pack` takes the directory containing `models.tsv`. For `run.py`, pass the matching `ModelCore.zip` or an extracted resource pack directory. With the stock gallery, start with a capture of the postal fox dialog.

```text
python -B -X utf8 tools/client/scenes.py gui --pack dist --only dialog-post_fox --output "$work/gui.json"
python -B -X utf8 tools/client/run.py --pack dist/ModelCore.zip --script "$work/gui.json" --output "$work/gui"
python -B -X utf8 tools/client/scenes.py world --pack dist --only front --output "$work/world.json"
python -B -X utf8 tools/client/performance.py world --pack dist --models post_fox --output "$work/timing.json"
```

Expect `gui/dialog-post_fox.png` from the first pair. The last two commands only write scripts. Pass each to `run.py` with a separate results directory. These scripts read the TSV in order and cannot reproduce server scheduling for grouped Native models. Check that the generated `steps` include the expected captures or measurements.

- `scenes.py gui` reads `models-report.json` and generates individual scenes for the first 6 GUI-capable models, using only the primary page of a clip library. Legacy catalogs without a report use the TSV as supplied. `--only` matches scene name prefixes. The `world` mode uses the first 5 models and takes exact view names from `front`, `left`, `right`, `back` and `top`. `--time` defaults to 100.
- `performance.py gui` and `world` measure moving clips. `--models` accepts comma-separated IDs and rejects unknown IDs or models that cannot render in the selected scene. Empty scenes serve as controls. World tests also include 16, 64 and 256 vanilla displays. Each measurement requests 150 warmup frames and 1500 measured frames within 12 seconds total. On slower machines increase `max_seconds` in the generated script and, if needed, `--timeout`.

## Measurements

A single `measure` step defaults to 200 warmup frames, 600 measured frames and a 60-second limit. VSync is off by default. `Bench.java` changes the frame limit setting from 60 to 260 for measurement, then restores it. Check `throttle` alongside the raw timings.

- `frame_ms` is the time between consecutive frames. `render_cpu_ms` is the client's reported CPU render time. Both use milliseconds.
- `gpu_ms` comes from the client's `TimerQuery` on OpenGL and Vulkan, covering frame drawing through the swap-chain copy. The bench records only fresh timer results, so `gpu_ms.n` can be smaller than the frame count. A count of 0 means no GPU measurement.
- Light scenes can be CPU-bound. Compare `gpu_ms.p50` against an empty scene in the same run. `gpu_before` records pre-launch GPU state when `nvidia-smi` is available. Other workloads can raise the mean and `p95`.

## Shader compatibility tests

[compat.py](compat.py) compares composed vanilla resource pack core shaders. It does not load an Iris shader pack. Install NumPy and Pillow from [requirements.txt](../../requirements.txt) and [build](../../docs/en/building.md) `composer/build/libs/ModelCore-Composer.jar`. Point `MODELCORE_CLIENT_JAR` at the same 26.3 client JAR used by `MODELCORE_RUNTIME`.

The `--pack` directory must contain `ModelCore.zip`, `ModelCore-module.zip` and a `models.tsv` with at least 3 models, including one with GUI support. Keep the matching `models-report.json` so the script can distinguish GUI models from world entries. Supply `--libraries` with the client library directory to enable compilation checks.

```text
python -B -X utf8 tools/client/compat.py --pack dist --output "$work/compat" --backend opengl
```

The default runs 6 groups in sequence, `vanilla`, `ours`, `hud`, `hud+`, `heads` and `heads+`. Point `--baseline` at a previous build directory to add 1 group. Each `--other` ZIP adds 2 groups. Use distinct filenames that do not conflict with built-in group names. `--only` limits launches and can skip comparisons when a control is absent. Open `compat.json` and verify that `failed` is empty and `rows` contains the required comparisons. Each row lists both groups, filename, differing pixel count and maximum RGB channel difference. Expect 0 differing pixels. A count of `-1` indicates a size mismatch or missing images.

| Comparison | Requirement |
|---|---|
| Vanilla / this pack | Text, shadows, fonts, avatars, titles, signs, items, enchantment glint, outlines, glass, display entities, and other captures must match. |
| Third-party pack / composed third-party pack | The same regions must match while retaining the third-party effects. |
| This pack / composed third-party pack | Model rendering must match. |
| This pack / previous version | Image names and RGB values must all match. Missing images fail the check. |
| Before / after reload in each run | Captures must match. |

- The control copy contains the same models and textures but omits the shader. Atlas layout changes can legitimately affect enchantment-glint phase and reduced texture sampling.
- Third-party samples come from [tests/shaderpacks.py](../../tests/shaderpacks.py) and are written for this project. `--other` only reads a real resource pack and composes a copy. Warnings already present in that pack are ignored. Newly introduced warnings fail the run.
- Flowing water changes between frames and is excluded from pixel comparison. Enchantment-glint speed is set to zero.

## Known Issues

- On one Windows test machine, roughly half of early vanilla client launches terminated silently with 0xC0000005 while loading resources, even without a custom pack. Under a debugger, the fault was a JIT write eight pages below the stack in a shaderc compiler thread. The evidence points to a deep stack conflicting with the HotSpot shadow area. `run.py` adds `-XX:StackShadowPages=38`, after which 27 launches completed without another occurrence. Retries remain a fallback.
- The vignette is disabled by default because its brightness changes tick by tick and prevents identical captures. Set `"vignette": true` in `options` when needed.
- Single player requires equivalent title or dialog JSON. Use the shared server to test custom click responses.
