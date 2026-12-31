# Live lesson captions and 3D anchors

[简体中文](README.md) · [Lesson configuration](classroom.yml) · [English dictionary](i18n/en.yml) · [Source notes](REFERENCE.md) · [Production lesson API](../../../docs/en/scene-tutorial.md)

This separate **Minecraft Java 26.3 QA project** shows two gears, a press, a workpiece and a moving door handle. One item in slot 22 of a six-row chest carries pose, camera, anchor and horizontal text updates. Changing the caption keeps the same window open. Rendering requires a vanilla client and the matching pack. The production plugin does not load `LiveGui.jar`, parse this YAML or register `/liveqa`.

## Run in the shared test environment

From the repository root, set `JAVA_HOME` to a JDK 25 installation. Prepare Paper 26.3, `qa/runtime/26.3/runtime.json` and `qa/client/classes/classpath.arg` using the [managed QA guide](../../../docs/en/qa.md). Use an idle, recoverable local environment and preserve its configuration, worlds, plugins and player inventories. Pick a fresh output directory for each build.

```powershell
$lesson = 'tools/experiments/ponder'
$runner = 'tools/experiments/live_gui'
$root = 'build/lesson-qa'
$out = "$root/captions"
python -m pip install -r "$lesson/requirements.txt"
.\gradlew.bat :modelcore-cli:jar :modelcore-api:jar :modelcore-plugin:jar
python -B "$lesson/fixture.py" $root
python -B "$runner/compile.py" $out --lesson
python -B "$lesson/pack.py" $out --data "$root/data"
python -B "$lesson/cases.py" $out
```

1. `fixture.py` stages copies of the models. [Deploy](../../../docs/en/configuration.md) the complete `$root/data` output and matching ModelCore plugin to the test server. Leave `converter.resource-pack.url` in `settings/pack.yml` empty for this test only.
2. While the server is stopped, place `$out/LiveGui.jar` in `plugins/` and its matching `live.zip` and `catalog.json` in `plugins/LiveGui/`. The test plugin serves the pack on loopback port 29739. Use the local QA operators AuditA and AuditB. Wait for the pack to load. Only the optional OpenGL measurement harness uses `Readback.jar`.
3. Open `/liveqa guide gears 40 fixed` in game. Slots 36–44 seek along the timeline. Slots 45–53 turn left, orbit, zoom, pause or resume, switch layout, seek to the previous or next keyframe, replay and close. Run the following in the same window.

```text
/liveqa guide mode near
/liveqa guide mode dual
/liveqa guide locale en_us
/liveqa guide key live.speed rpm=274 gear=2
/liveqa guide style readout
/liveqa guide locale auto
/liveqa guide use press 20 fixed
/liveqa guide use door 0 fixed
/liveqa guide play
```

4. For an automated capture use `python -B "$runner/run.py" $out rehearsal "$out/cases/rehearsal.json" --fps 60 --names-only` then `python -B "$lesson/measure.py" "$out/rehearsal"`. `--capture vanilla` disables extra pixel readback while retaining automated input. `tracking` measures drift against independent surface marks. After recording `movie`, use `python -B "$runner/video.py" "$out/movie" ffmpeg` for a silent recording. Use a unique name per run.
5. Stop the test server, remove the test plugin and pack from the deployment and restore the original settings, worlds, player data and artifacts. This test overrides the item shader. Keep it separate from packs that also replace that entry.

## Lessons and text

After editing [classroom.yml](classroom.yml), dictionaries or fonts, regenerate and deploy the matching pack and catalog together. Commands such as `style`, `locale`, `key`, `message` and `seek` operate on the compiled assets at runtime.

| Control | Settings |
|---|---|
| Animation and camera | `model`, `clip`, `clipTicks`, `range`, `duration`, `wait` and three `keys`. Set `rootYaw`, `pitch`, `scale` and `offset` under `camera`. Initial `yaw` uses 5.625° steps and `zoomStep` ranges from 0 to 7 |
| Target and timing | Start `cues` at tick 0. Include `from` and exclude `until`. Set `target` to a key such as `bone:output_gear` or `visual:handle`. Use a local `offset` and set `fadeTicks` |
| Layout | `fixed` sidebar, `near` target, `number` badge, `independent` hint or `dual` pair using `companion` and `short`. Use `line` for the leader alone and `"off"` for the control run |
| Highlight and leader | `highlight.mode` accepts `"off"`, `tint`, `dim` or `outline` with `color`, `strength` and `width`. Use `lineColor`, `lineWidth`, `route`, `icon` and `radius` for straight or elbow lines with a ring, diamond, dot or no marker |
| Typography | Override `base` fields in `styles`. Select a `font`. After `scale`, the title is 6–16 and body 6–14 logical pixels. Set `titleSize`, `bodySize`, independent colors and alignment, `tracking`, `leading`, `shadow`, `snap`, `textAlpha`, `maxLines` and `reserveDigits` |
| Card | `area` excludes its right and bottom edges. Zero `width` or `height` sizes to content. Adjust `minWidth`, `maxWidth`, `padding`, `margin`, `offsetX`, `offsetY`, background, opacity and border. Use `texture` and `slice` on a fixed rectangle for nine-slice scaling |

The 162×90 canvas reserves title, hint and progress space. The fixed sidebar fits inside `[83,12,162,79]`. Near-target placement uses precomputed positions. Dual mode uses an authored pair. Leaders are overlays and may cross other geometry. The prototype allows two Ray data tiles up to 512×400 each, 511 display variants, 255 layouts per language and lessons spanning 1–254 ticks.

### Translation, placeholders and overflow

The chest title and buttons use native resource-pack translation keys. Ray resolves a player's locale, base language, default dictionary and then lesson literals. Compile up to four languages. A `localeKey` can supply `name`, `body`, `short` and `hint`. A manual lesson locale leaves the client's language unchanged. The fixed sidebar supports dynamic `liveKey` and `args`. Near, independent and dual layouts use compiled text. See the `stroke` lesson and [dictionary](i18n/en.yml).

```yaml
# Lesson configuration
placeholders:
  papi: true
  fallback: '?'
  refreshTicks: 10
```

```yaml
# Dictionary entries
live:
  speed:
    name: '{part}'
    body: "Speed {rpm} RPM\nGear <arg:gear>"
  external:
    name: '{part}'
    body: "%mcqa_rpm% RPM\nViewer %mcqa_viewer%"
```

- Built-ins include `{player}`, `{part}`, `{step}`, `{tick}` and `{lesson}`. Authors can add named arguments. Optional PlaceholderAPI resolves variables from installed expansions. The [test expansion](checks/MeterExpansion.java) supplies `mcqa`. Version 2.12.3 loaded on Paper 26.3-175. Version 2.11.6 failed during server version parsing.
- Each external token resolves once per pass. Missing values and provider errors use the fallback. Substitutions and manual `message` input remain plain text. External polling runs on the server thread. Unchanged values reuse the layout. Clock-only refresh stops on pause.
- Layout uses measured advances after substitution. One title line and up to five body lines must also fit the height and 54 visible glyph limit. Static overflow fails the build. Runtime overflow uses `…` and keeps whole English words where possible. There is no automatic scrolling or paging. Missing glyphs use `?`. Set `reserveDigits` to stabilize numeric fields.
- The item shader cannot sample `minecraft:default` glyph pages directly. By default, lessons and dictionaries select a Unifont subset. Supplement it with `extra`, `--chars` or repeated `--text` inputs. `fonts` accepts 1, 2, 4 or 8 bit masks and custom outline fonts. Check `sizes.json` for missing glyphs, duplicates and actual sizes. The pack includes the Unifont notice under `font-notices/`. Verify redistribution rights and supply `license` for custom fonts. Use `--font` for local measurements only.

[Font and source notes](REFERENCE.md) · [Single-slot baseline](../live_gui/README.md) · [Regression checks](checks/test_caption.py)
