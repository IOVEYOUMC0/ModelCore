# Native emissive textures

[简体中文](README.md) · [Model options](../../docs/en/models.md#native-light) · [Java example](../integration/RuntimeExtensions.java)

Use JDK 25 at the repository root and choose an empty output directory. The sample shows three lamps of the same colour in one static display.

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-api:compileIntegrationExamples :modelcore-plugin:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project examples/native-light --output build/native-light --profile native-only --target 26.3 --jobs 2
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/native-light
```

Deploy the output under `plugins/ModelCore/generated/` on an isolated server. Follow [pack delivery](../../docs/en/configuration.md) with `converter.enabled: true`, `profile: native-only` and the matching target. Load `ModelCore.zip` and confirm the pack using the selected delivery method. Enable `modules.api` and `modules.world-displays`. Compile the example class into the calling plugin. On Paper's primary thread, supply the plugin as `owner` and a loaded `Location at`.

```java
WorldDisplay strip = example.RuntimeExtensions.lamps(owner, at);
strip.brightness(new org.bukkit.entity.Display.Brightness(0, 0));
```

Look at the front in darkness. One lamp uses environmental light, one has `light_emission: 7`, and one uses `render_mode: emissive` on the front and back. Look from the side to see the last lamp's walls stay dark. The order reverses when viewed from the other direction. Call `strip.brightness(null)` for natural lighting and `strip.remove()` for cleanup.

Compare [lamps.bbmodel](pack/lamps.bbmodel) to `assets/modelcore/models/item/demo_lamps.json` inside the ZIP. Three source cubes become four elements with light floors 0, 7, 0 and 15 in source order. Zero is implicit. The two face sets on the third cube are disjoint. All 18 faces share one static atlas. The lamps do not illuminate nearby blocks.
