# Retargeting, visual constraints and a stand-alone driving example

[简体中文](../zh-CN/scene-motion.md) · [Plugin API](plugin-api.md) · [Bone control](runtime.md) · [Viewer layers and springs](runtime-extensions.md)

Use API 2 revision 5. These operations are opt-in. Enable `modules.api`, `modules.world-displays` and `modules.bone-points`. Viewer layers require Paper packet transport and `modules.viewer-appearance`. Mutate displays and viewer layers on their owner thread. Workers may read immutable resource snapshots. Use one cursor per thread.

## SC-14 · Explicit retargeting prototype

[Walker and Longstride](../../examples/retargeting/blueprints/rigs/) have different bone names and arm bind angles. Longstride has 1.5 times the leg length. Build the standalone project `examples/retargeting`, deploy it and create a Native `longstride` target via `placeNative`. The following snippets use `lab.modelcore.api.*`, `java.util.Map`, the service `api` and a Native display called `target`.

```java
var source = api.nativeSampler("walker").orElseThrow();
var dest = api.nativeSampler("longstride").orElseThrow();
var bind = new Retargeting.Reference(0, 0);
var map = Map.of(
    "shoulder", Retargeting.Joint.rotation("arm_l", "Left"),
    "root", new Retargeting.Joint("hips", "Pelvis", true, false, true,
        1.5, false, new BoneOverride.Rotation(0, 0, 0, 1)));
var plan = new Retargeting.Cache().bind(source, bind, dest, bind, map);
if (plan.status() == Retargeting.Status.UNAVAILABLE)
    throw new IllegalArgumentException(plan.issues().toString());
var cursor = plan.cursor();
target.setBoneOverrides(cursor.sample(2, 0.5));
// On completion, release only the joints reserved by this caller.
target.clearBoneOverride("Left");
target.clearBoneOverride("Pelvis");
```

- Specify a physical clip index and phase for each reference pose. The rotation channel removes the source reference rotation, transforms the delta by `axes` and applies it to the target reference. The translation channel uses displacement relative to the source reference in rotated axes, multiplied by `lengthRatio`. It writes a local offset from the target pivot. Use this for root motion. There is no ground contact correction or scale transfer.
- Mirroring reflects local X. Map opposite limbs explicitly when needed. Read `issues()` on a `PARTIAL` result for missing optional joints. Required failures, duplicate targets and empty plans yield `UNAVAILABLE`. Read-only targets cannot be driven. Unmapped bones retain their existing channels.
- A caller-owned `Cache` holds up to 32 plans keyed by both rig versions, both references and the semantic map. Reacquire samplers after reload and call `clear()` on shutdown. Replace the fixed phase with a driver or sync group phase for playback. Sampling emits no gameplay events.

## SC-15 · Visual constraints

```java
var clamps = BoneConstraints.of(
    new BoneConstraints.LookAt("Face", 1, 0, 2),
    new BoneConstraints.Copy("Right", "Face"),
    new BoneConstraints.Limit("Face", BoneSpring.Axes.all(-25), BoneSpring.Axes.all(25)));
target.constraints(clamps);
var privateLook = ViewerAppearance.pose(BoneConstraints.of(
    new BoneConstraints.LookAt("Face", -1, 0, 2)));
try (var handle = target.appearance(owner, viewer, 10, privateLook)) {
    // Retain this handle for a longer-lived view and close it on exit.
    var pose = target.bonePose(viewer, "Face");
}
target.constraints(BoneConstraints.NONE);
```

The controller evaluates clips, Molang and blends first, followed by manual edits, visual constraints and springs. Bone points, displayed parts and attachments share the final pose. Active constraints use Native PARTS. Menu previews report `no_native_constraints`.

- Aim local +Z along a parent-space direction. Zero direction keeps the current rotation. A copy reads the constrained source rotation. A joint accepts one writer and one optional ZYX Euler limit in degrees. Minimum greater than maximum crosses the ±180° seam. Dependency cycles and duplicate writers fail before replacing the previous plan.
- The highest-priority viewer recipe replaces the whole inherited recipe. Closing the handle restores the current base. Different plans can reserve separate packet mirrors, subject to existing budgets. Frequently changing per-viewer constraints can replace those mirrors. Disabling the bone points module retires constraints and viewer layers containing them.
- The planar `TwoBone` prototype expects a direct child and links aligned along +X at rest. Its endpoint is shoulder-relative in parent XY space. Link lengths must be positive. Unreachable endpoints project to the closest reachable radius. For example, use `new BoneConstraints.TwoBone("upper", "lower", 3, 4, 3, 4, false)`.
- `Suspension` provides bounded critically damped displacement in author pixels. Feed an owner-thread ground offset and elapsed seconds. Teleport or a gap over 0.25 seconds resets the simulation. Suspension only changes the rendered pose.

## SC-16 · Separate Paper plugin

[The example plugin](../../examples/trail-rover-plugin/) depends only on the public API JAR and Paper 26.3. Driving, seating, collision checks and lamp particles stay in the example. The default project includes the [trail rover](../../blueprints/wayfarers/trail_rover.bbmodel) and its [export settings](../../blueprints/wayfarers/trail_rover.ui.json). Menus use `trail_rover` and driving uses `trail_rover.native`. Run these commands from the repository root with JDK 25, choosing a new or empty output directory.

```powershell
.\gradlew.bat :modelcore-api:jar :modelcore-plugin:jar :modelcore-cli:jar
.\gradlew.bat -p examples/trail-rover-plugin test jar
java -jar cli/build/libs/ModelCore-CLI.jar build --project . --output build/my-trail-pack
```

Install `examples/trail-rover-plugin/build/libs/TrailRover.jar` ([source](../../examples/trail-rover-plugin/src/main/java/example/rover/RoverPlugin.java)) and the matching `ModelCore.jar` on a separate Paper test server. [Deploy the complete build](configuration.md) and confirm pack loading. Check unmanaged pack versions manually. A tick task runs only while a vehicle exists. Permission `trailrover.drive` defaults to operators.

1. On a clear, level, loaded test track, use `/rover spawn` to spawn four blocks ahead. Within six blocks of the empty driver seat run `/rover ride`. W/S drive or reverse, A/D steer, Space brakes, Shift or `/rover exit` dismounts. `/rover stop` applies the brake until you release W/S.
2. `/rover door` toggles the left door. `/rover wheels` toggles 1× and 1.08× wheel radius. `/rover lights` toggles headlamp particles. The lamp texture shares body bones and remains emissive. No world light changes. `/rover preview door|wheel|cabin|all` opens a private selection outline and requires `modules.preview`, preview permission and the matching Ray pack.
3. Observe motion from another client and drive across a loaded chunk boundary. Verify dismount, disconnect, changing worlds and `/rover remove`. One vehicle per owner, one driver seat. Confirm removal of the old seat and display when the rig retires. This demo uses Paper `getCurrentInput()` and passenger-preserving same-world teleports. Folia is unsupported. Paper 26.3 warns about the deprecated explicit `RETAIN_PASSENGERS` flag.

**The entire rover preview is read-only.** While `/rover preview` is open, the example blocks item movement in both the preview chest and the player inventory below it. This includes hotbar swaps, double-click collection, Shift-click transfers and drags. Press Esc to close the preview before rearranging items.

Steering and door motion use `wheel_left`, `wheel_right` and `door_left` from the supplied asset. Rolling follows accepted displacement with an 8.8-pixel base radius. The seat sits two model pixels below `seat_driver`. Two ticks of body interpolation reduce seat-back clipping during fast turns. Each four-tick burst follows the world transform of `front_clip` at emission and travels half a block forward. Try FOV 70 with a 10° downward look to see the gauges. The vanilla arm and riding HUD can still obscure the lower edge. One attempted step samples up to 180 clearance cells plus four support checks and four suspension reads. Unloaded chunks stop movement. The discrete footprint is for a flat test track, without entity collisions, slope physics or swept vehicle geometry.

## Evidence

```powershell
.\gradlew.bat :modelcore-plugin:test --tests "*RuntimePipelineTest.retargetsTwoRigs*" --tests "*RuntimePipelineTest.nativeConstraints*"
$env:MODELCORE_TRAIL_PACK = "build/my-trail-pack"
.\gradlew.bat :modelcore-plugin:test --tests "*RuntimePipelineTest.realTrailRover*"
```

Nine phases per clip across three clips. Maximum same-skeleton hand, head and foot matrix error and the scaled foot displacement error relative to the two rest poses were each below 0.00001. The latter uses the measured limb ratio of 1.5 and is independent of actual terrain contact. Constraint tests used two simulated connections for private gaze, restoration, cycles, limits and module shutdown. Integration with the real rover verified 16 Native parts. Viewers isolated the door and front left tire independently. Each retained one nonzero part and 16 allocated packet parts, then restored the original appearance. Three stand-alone tests cover turning, braking, blocked motion, reverse and long runs. Real two-client driving, region transitions, seat position and headlamp appearance remain unverified.
