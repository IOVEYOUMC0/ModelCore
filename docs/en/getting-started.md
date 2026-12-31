# Preview the postal fox on a test server

[简体中文](../zh-CN/getting-started.md) · [Documentation](README.md)

Use a vanilla 26.3 client with shader packs off, a separate Paper or Purpur 26.3 test server, JDK 25 and a test account with `modelcore.world`. This walkthrough uses the bundled `mixed` gallery and a locally installed pack. You can try it without a download server. For other releases, start with [Compatibility](compatibility.md).

## 1. Build from the repository root

Check that `java -version` and Gradle use JDK 25. Run the first command on Windows or the second on Linux and macOS.

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-plugin:jar
```

```sh
./gradlew :modelcore-cli:jar :modelcore-plugin:jar
```

Run these three commands in the same directory. Choose a new or empty output directory. If the example path already contains files, change it throughout the walkthrough.

```text
java -jar cli/build/libs/ModelCore-CLI.jar scan
java -jar cli/build/libs/ModelCore-CLI.jar build --output build/fox-demo
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/fox-demo
```

The [bundled blueprints](../../blueprints/wayfarers/) are `brass_skiff`, `post_fox`, `tide_coffer` and `trail_rover`. Each generates a Ray entry and a `.native` entry. Local imports also appear in `scan`. Find `idle`, `walk` and `sniff` on the `post_fox` row in `build/fox-demo/models.tsv` and look for `"ok":true` from `check`.

## 2. Install one matching build

1. Stop the test server normally. Copy `plugin/build/libs/ModelCore.jar` to the server's `plugins/` folder. Create `plugins/ModelCore/catalog/` and copy `build/fox-demo/models.tsv` into it. Leave `converter.enabled: false` at its default.
2. Copy `ModelCore.zip` from the same output directory into the test client's `resourcepacks/` folder. Enable the ZIP in the game and let it finish loading. Keep `ModelCore-module.zip` for the shader tools.
3. Start the server. Check the startup log for ModelCore and the model count, then join. Manual mode cannot tell which pack the player enabled. For automatic delivery, animated Native tracks or templates, [deploy the complete build](configuration.md).

## 3. Check each view

Run the commands in game. Players get the catalog and previews by default. Placing and clearing displays require operator privileges by default.

| Command | What to look for |
|---|---|
| `/modelcore catalog list` | The active catalog lists `post_fox` and `idle` |
| `/modelcore preview camera post_fox` | The studio shows a large model. Turn it 15° with an arrow, try zooming, then press Esc |
| `/modelcore preview chest post_fox` | The same fox appears in a chest. Close the screen or run `/modelcore preview stop` to end the session |
| `/modelcore preview chest trail_rover door_left` | Watch the driver door move in the same pack. After full deployment, try the [component inspector](scene-inspector.md) and [driving demo](scene-motion.md) |
| `/modelcore world place post_fox idle` | The fox plays its idle animation in a loaded chunk in front of you |
| `/modelcore world clear` | Your placed and following previews disappear. Other players keep theirs |

If the model is missing, check `/modelcore catalog info post_fox` and the ZIP enabled on the client. If only the world view shows a box, follow the [Native variant steps](rendering.md#shader-box). To undo the trial, stop the test server, remove the plugin and folder you added for this trial, and disable the sample pack on the client.

## 4. Use the model from another plugin

Run `/mcore render status post_fox` to see the available menu and world representations. If a shader pack exposes a box, try `/mcore render compatibility` followed by `/mcore render show post_fox`. Private Native previews require world permission and packet transport. Finish with `/mcore render stop` and `/mcore render reset`.

Install Workshop using [the machine plugin guide](plugin-resources.md). When `/machine status` shows a published source and a loaded player pack, run `/machine menu`. Try [two views](preview-controls.md) of that machine or install [PressLesson](scene-tutorial.md) for the press and kitchen lessons.
