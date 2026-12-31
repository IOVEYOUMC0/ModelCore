# Reuse one QA server

[简体中文](../zh-CN/qa.md) · [Build](building.md) · [Vanilla client bench](../../tools/client/README_EN.md) · [Configuration](configuration.md)

[qa.py](../../tools/qa.py) manages only `qa/server/` in this checkout. It listens on `127.0.0.1:29731` and serves the pack at `http://127.0.0.1:29732/ModelCore.zip`. This offline setup is for local tests with allow-listed AuditA and AuditB. Keep the ports private and keep offline settings out of production.

## One-time setup

Use JDK 25, Python 3.12 and the 26.3 plugin and five artifacts from [First run](getting-started.md). Replace the example path with a prepared test distribution containing an accepted EULA in `eula.txt`, `paper.jar` and matching libraries. Alternatively, supply `--classpath path` with absolute local JAR paths, one per line, server JAR first. Initialization imports the distribution and existing EULA. Plugins, player files and worlds in the original installation stay in place.

```powershell
python -B tools/qa.py init --server C:/QA/paper --version 26.3
python -B tools/qa.py deploy --pack build/fox-demo
python -B tools/qa.py serve
```

After setup, run `deploy` as needed while stopped, then `serve`. Omitting `--pack` updates only the plugin. A pack needs all five files from one build. If the main config is absent, pack deployment enables conversion and sets the loopback URL. Existing configs remain untouched. Put sources in the configured project for subsequent conversions.

## Commands and evidence

Leave the first terminal open. Once `qa/server/console.log` reports `Done` and catalog validation, use another terminal. Prepare the local 26.3 runtime as described in the [client guide](../../tools/client/README_EN.md).

```powershell
python -B tools/qa.py status
python -B tools/qa.py command "mcore admin paths"
python -B tools/qa.py command "mcore admin status rendering"
python -B tools/client/run.py --server A --script tools/client/qa-preview.json --output build/qa-preview
python -B tools/qa.py stop
```

The [multiplayer script](../../tools/client/qa-preview.json) uses regular player permissions and expects `trail_rover` and `post_fox` in a mixed pack. A reuses `qa/client/` for both single-player and multiplayer. Use `--server B` and `qa/client-b/` only for a simultaneous second viewer. Each profile has an exclusive lock. The output folder holds results and images. Same-name files are overwritten. Save relevant server logs before restarting, as each launch replaces `console.log`.

A submitted `command` still needs a chat or server acknowledgement. The `state` step records the screen, display count, active packs and actual window size. Check `results.json`, `client.log` and screenshots together. A missing or mismatched cache-file warning on first download can fail strict mode. Preserve that result and check the downloaded SHA-1, selected `server/` pack and actual image.

## Reset only the world

Ordinary restarts keep the world. For a fresh world, stop the server cleanly before running these commands.

```powershell
python -B tools/qa.py reset-world
python -B tools/qa.py serve
```

Only `qa_world`, `qa_world_nether` and `qa_world_the_end` can be removed. Plugins, settings, runtime libraries and client downloads remain. Active locks, run markers, unexpected level names and linked paths block deletion. If an interruption leaves `run.json`, check the PID, port and log and confirm the process has exited before handling the stale marker. To switch to `--version 1.21.11`, first initialize its libraries, reset the world and install the matching plugin and Native-only artifacts. The normal `serve` command preserves configuration. Set `converter.target` to `"1.21.11"` and `converter.profile` to `native-only` in `settings/pack.yml` or the legacy main config. Check root overrides and deploy with `--plugin plugin/build/paper-1.21.11/libs/ModelCore.jar`. Restore the matching target, settings, plugin and artifacts when switching back to 26.3. The client bench targets 26.3 only.

The [Actor probe](animation-runtime.md) locks the same server, resets its world and temporarily installs the example. On shutdown it restores the plugin, main config and deployment files. The probe controls its own console. This example uses the Signal project from the guide.

```powershell
python -B tools/runtime_probe.py --version 26.3 --transport packet --pack build/actor-demo/actor --java "$env:JAVA_HOME/bin/java.exe"
```

[Lifecycle tests](../../tests/test_qa_workspace.py) use temporary fixtures for locking, directory boundaries, version changes and restoration on failure. They launch no additional Minecraft servers.
