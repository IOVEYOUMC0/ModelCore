# CraftEngine API stubs

[简体中文](README.md) · [Documentation home](../../docs/en/README.md)

The plugin uses the real `net.momirealms:craft-engine-core:26.12` as a nontransitive `compileOnly` dependency. Gradle excludes the old core stubs. Only the legacy [Bukkit workflow event](net/momirealms/craftengine/bukkit/) uses a local signature. Neither CE nor its stubs ship inside ModelCore. The server can run without CE.

## Build and test

Run the first command from the repository root with JDK 25 to build the plugin. After changing a signature, run the second command to test against real CraftEngine classes.

```powershell
.\gradlew.bat :modelcore-plugin:jar
.\gradlew.bat :modelcore-plugin:test
```

On Linux and macOS use `./gradlew`. The [Gradle build](../../build.gradle) compiles `stubs` as a separate source set. Main code uses `compileOnly sourceSets.stubs.output`. Inspect the default artifact with `jar tf plugin/build/libs/ModelCore.jar`. Expect `lab/modelcore/CraftEngineShaders.class` and no classes under `net/momirealms/`.

[plugin/build.ps1](../build.ps1) invokes only `:modelcore-plugin:jar`, then overwrites `plugin/ModelCore.jar`. If `build/paper-libs/` exists at the repository root, the script passes it to Gradle as `-PpaperLibs`. `-Jdk` sets `JAVA_HOME`. The legacy `-Server` and `-Jimfs` options only print warnings. The script does not look for cached CraftEngine artifacts, repeat compilation or run tests.

## Where the signatures are used

[plugin.yml](../src/plugin.yml) lists CraftEngine under `softdepend`. When [ModelCore.onLoad()](../src/lab/modelcore/ModelCore.java) finds CraftEngine, [CraftEngineShaders](../src/lab/modelcore/CraftEngineShaders.java) registers `modelcore:shaders`. The workflow uses signatures from `PackWorkflow`, `ConfigSection` and `AsyncResourcePackGenerateEvent`. Keep only the declarations the integration calls.

Gradle uses `net.momirealms:craft-engine-core:26.12` for `testImplementation` and `net.momirealms:craft-engine-bukkit:26.12` for `testRuntimeOnly`. The first resolution needs repository access. Offline tests require the matching dependency cache.

- [StandaloneTest](../../gradle/test/StandaloneTest.java) discovers [CraftEngineTest](../test/CraftEngineTest.java). It parses steps with real workflow classes and runs them on an in-memory pack with a simulated context.
- The world display adapter [CraftEnginePackets](../src/lab/modelcore/CraftEnginePackets.java) resolves packet interfaces by reflection at runtime. [CraftEnginePacketsTest](../test/CraftEnginePacketsTest.java) checks binding, missing users and submission counts.
- [CraftFurnitureTest](../test/CraftFurnitureTest.java) exercises registration, the real CE element parser, conditions, duplicate keys and the provider contract. See [furniture setup](../../docs/en/runtime-extensions.md).

These tests run without a game server. Before deploying, check [compatibility](../../docs/en/compatibility.md) for versions, the reference commit, license and scope. Use the [build guide](../../docs/en/building.md) to verify the target artifact. The external reference source is for inspection only.
