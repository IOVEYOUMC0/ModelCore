# Rotor locator and independent furniture elements

[简体中文](README.md) · [Runtime extensions](../../docs/en/runtime-extensions.md) · [Java example](../integration/RuntimeExtensions.java)

Use JDK 25 in the repository root with a new or empty directory.

```powershell
.\gradlew.bat :modelcore-cli:jar :modelcore-api:compileIntegrationExamples :modelcore-plugin:jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project examples/runtime-extension --output build/rotor-example --profile native-only --jobs 2
java -jar cli/build/libs/ModelCore-CLI.jar check --output build/rotor-example
```

Start with an isolated Paper server running ModelCore without CraftEngine. Put the output under `plugins/ModelCore/generated/`, load the matching `ModelCore.zip` and verify that startup selected Paper packets. Include [RuntimeExtensions.java](../integration/RuntimeExtensions.java) in your plugin. Run on the Paper main thread after resource validation. Here `a` and `b` are live viewers.

```java
var scene = new example.RuntimeExtensions(owner, at, new ItemStack(Material.DIAMOND));
var hideB = scene.hideBadge(b);
```

1. `spin` turns the base. The upper layer writes rotation only on `hinge`. The `tab` spring follows its input. A sees a diamond at `tip` and B sees just the rotor.
2. Call `scene.tilt(false)` at the fourth logical tick to interrupt the fade. `scene.readWorld(out)` writes the point into 12 doubles. Use `scene.driveTab(10)` and `scene.resetTab()` for the spring.
3. `var liftA = scene.showLift(a)` changes A's action. Wait several ticks, then call `liftA.close()` while the badge remains hidden from B. Call `hideB.close()` to restore the shared appearance. Test `scene.mount(child, ModelAttachment.Ownership.BORROW)` and check independent control of the child after closing the slot. Close the scene and the borrowed child at the end.
4. For optional CE testing, install the [craftengine folder](craftengine/pack.yml) as a separate pack under `plugins/CraftEngine/resources/modelcore_demo/` while stopped. Restart and check both registrations. Place `demo:rotor` and `demo:assembly` using CE's `ground` variant. Call `RuntimeExtensions.setHostedTilt(api, hostUuid, "rotor")` to control the latter's rotor alone. The `gated` variant requires `modelcore.example.view`. Revoke permission, switch to `empty`, unload or remove, then check both clients and `hostedModels`.
