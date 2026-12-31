package lab.modelcore;

import java.nio.file.Path;
import java.util.List;
import lab.modelcore.api.AnimationInfo;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.ModelInfo;
import lab.modelcore.api.ModelCoreService;
import lab.modelcore.compiler.NativeMotion;

/** Exercises the public API's immutable catalog and carrier-tag conversion without a running server. */
public final class ExtensionApiTest {
    private static int checks;

    public static void main(String[] args) {
        Catalog catalog = Catalog.load(Path.of("missing-extension-api-catalog.tsv"), ignored -> { });
        ModelCoreService service = new ModelCoreServiceImpl(catalog, null, null);
        check(service.apiVersion() == ModelCoreService.API_VERSION, "API version");
        check(java.util.Arrays.stream(ModelCoreService.class.getMethods())
            .anyMatch(method -> method.getName().equals("renderItem")), "render item API");
        check(service.models().size() == catalog.size(), "catalog snapshot");
        check(service.model("BRASS_SKIFF").orElseThrow().itemModel().equals("modelcore:brass_skiff"), "case-insensitive lookup");
        check(service.image("BRASS_SKIFF").orElseThrow().placeholder().equals("<image:modelcore:item/brass_skiff>"),
            "model image lookup");
        check(service.image("missing").isEmpty(), "missing model image");
        check(service.model("missing").isEmpty(), "missing model");
        var box = new lab.modelcore.api.ModelDetails.Bounds(-1,0,-1,1,2,1);
        var info = new lab.modelcore.api.ModelDetails("ray",java.util.Set.of("gui","world"),box,
            "test","1.0",5,List.of(box));
        var nativeInfo = new lab.modelcore.api.ModelDetails("native",java.util.Set.of("native_motion","world"),box,
            "test","1.0",5,List.of(box));
        var previews=catalog.previews(java.util.Map.of("brass_skiff",nativeInfo,"post_fox",info,"tide_coffer",info));
        check(previews.ids().equals(List.of("post_fox","tide_coffer")) && previews.find("post_fox")==0 &&
            previews.get(-1).id().equals("tide_coffer"), "GUI indices use a filtered catalog");
        check(catalog.previews(java.util.Map.of("brass_skiff",nativeInfo)).size()==0, "world-only catalog");
        check(catalog.previews(java.util.Map.of())==catalog, "manual catalog keeps legacy preview");
        check(service.modelsWith("native_motion").isEmpty() && service.nativeMotion("brass_skiff").isEmpty(),
            "legacy catalog has no Native rig");
        check(service.nativeSampler("post_fox").isEmpty(),"legacy catalog has no Native samples");
        var near=NativeDisplays.Band.NEAR;
        var far=NativeDisplays.Band.FAR;
        var asleep=NativeDisplays.Band.ASLEEP;
        check(NativeDisplays.band(25,48,2,near)==near && NativeDisplays.band(27,48,2,near)==far,"near hysteresis");
        check(NativeDisplays.band(23,48,2,far)==far && NativeDisplays.band(21,48,2,far)==near,"far hysteresis");
        check(NativeDisplays.band(49,48,2,far)==far && NativeDisplays.band(49,48,2,asleep)==asleep,"sleep hysteresis");
        check(NativeDisplays.interval(2,8,.001,30,.001)==8 &&
            NativeDisplays.interval(2,8,.001,1,.001)==2 && NativeDisplays.interval(2,8,0,30,.001)==2,"adaptive bound");
        check(NativeDisplays.deadlineAfterMove(42,10)==42 &&
            NativeDisplays.deadlineAfterMove(8,10)==10 &&
            NativeDisplays.deadlineAfterMove(Long.MAX_VALUE,10)==Long.MAX_VALUE,
            "moving a display preserves its animation deadline");
        check(NativeDisplays.initialDeadline(NativeMotion.Policy.defaults(),100,0)==102 &&
            NativeDisplays.initialDeadline(NativeMotion.Policy.defaults(),100,5)==105,
            "native sampling starts on the configured cadence");
        var identity=new float[]{0,0,0,0,0,0,1,1,1,1};
        var opposite=identity.clone();
        opposite[6]=-1;
        check(NativeDisplays.same(identity,opposite,0),"antipodal quaternion dedup");
        opposite[7]=Math.nextUp(1f);
        check(!NativeDisplays.same(identity,opposite,0),"never ignore scale changes");
        var rig = new ModelCoreService.NativeMotionInfo(3, 2, 2, 4, 48);
        check(rig.interval(0)==2 && rig.interval(24)==2 && rig.interval(Math.nextUp(24.0))==4, "near LOD");
        check(rig.interval(48)==4 && rig.interval(Math.nextUp(48.0))==0, "far LOD");
        check(rig.updatesPerSecond(0)==20 && rig.updatesPerSecond(48)==10 &&
            rig.updatesPerSecond(49)==0, "only moving entities contribute");
        reject(() -> rig.interval(-1));
        reject(() -> rig.interval(Double.NaN));
        reject(() -> rig.interval(Double.POSITIVE_INFINITY));
        reject(() -> new ModelCoreService.NativeMotionInfo(3,4,2,4,48));
        reject(() -> new ModelCoreService.NativeMotionInfo(3,2,0,4,48));
        reject(() -> new ModelCoreService.NativeMotionInfo(3,2,4,2,48));
        reject(() -> new ModelCoreService.NativeMotionInfo(3,2,2,4,Double.NaN));
        try {
            service.models().add(new ModelInfo("x", "x", "modelcore:x", List.of(), 1));
            check(false, "catalog snapshot is mutable");
        } catch (UnsupportedOperationException expected) {
            ++checks;
        }

        ModelInfo named = new ModelInfo("fox", "Fox", "modelcore:fox", List.of("idle", "walk"), 2.5);
        check(named.animationIndex("WALK") == 1, "animation name lookup");
        check(named.animationIndex("0") == 0, "animation numeric lookup");
        check(named.animationIndex("2") == -1, "animation numeric range");
        ModelInfo unnamed = new ModelInfo("plain", "Plain", "modelcore:plain", List.of(), 1);
        check(unnamed.animationIndex("15") == 15 && unnamed.animationIndex("16") == -1, "long wire table range");
        ModelInfo timed = new ModelInfo("timed", "Timed", "modelcore:timed", List.of("idle"), 1,
            List.of(new AnimationInfo(0, "idle", 2, DisplayAnimation.Playback.LOOP)));
        check(timed.animationInfo(0).orElseThrow().timed() && timed.animationInfo(1).isEmpty(), "timing lookup");
        var source = new Catalog.Model("pet","Pet",catalog.get(0).sprite(),List.of("idle","walk"),1);
        var original = ApiBridge.info(source);
        check(ExternalDisplays.playbackInfo(source,original,source)==original,
            "same-model animation changes reuse the immutable timing table");
        var updated = new Catalog.Model("pet","Pet",source.sprite(),List.of("walk","idle"),1,
            List.of(new Catalog.Motion(2,"loop"),new Catalog.Motion(3,"once")));
        var replacement = ExternalDisplays.playbackInfo(source,original,updated);
        check(replacement.animationIndex("idle")==1 && replacement.animationInfo(1).orElseThrow().seconds()==3 &&
            replacement.animationInfo(1).orElseThrow().defaultPlayback()==DisplayAnimation.Playback.ONCE,
            "same ID on reload must pick up new slots, durations and playback defaults");
        check(ExternalDisplays.playbackInfo(source,original,catalog.get(1)).id().equals(catalog.get(1).id()),
            "switching models must discard the previous timing table");
        try {
            new ModelInfo("bad", "Bad", "modelcore:bad", List.of(), Double.NaN);
            check(false, "accepted NaN height");
        } catch (IllegalArgumentException expected) {
            ++checks;
        }

        WorldTag normal = ApiBridge.tag(DisplayAnimation.standard(4), 1234);
        check(normal.equals(new WorldTag(1234, 4, 0, WorldTag.OWN)), "default carrier tag");
        WorldTag loop = ApiBridge.tag(new DisplayAnimation(3, DisplayAnimation.Speed.QUARTER,
            DisplayAnimation.Playback.LOOP, 0), 24001);
        check(loop.clip() == 3 && loop.speed() == 1 && loop.mode() == WorldTag.LOOP
            && loop.start() == 1 && loop.factor() == .25, "quarter-speed loop tag");
        check(ApiBridge.tag(DisplayAnimation.once(2), 10).mode() == WorldTag.ONCE, "once tag");
        check(ApiBridge.tag(DisplayAnimation.holding(2), 10).mode() == WorldTag.HOLD, "hold tag");
        WorldTag paused = ApiBridge.tag(DisplayAnimation.paused(6, .25), 10);
        check(paused.clip() == 6 && paused.speed() == WorldTag.PAUSED
            && paused.start() == Math.round(.25 * WorldTag.PHASES), "paused phase tag");
        for (DisplayAnimation.Speed speed : DisplayAnimation.Speed.values()) {
            if (speed == DisplayAnimation.Speed.PAUSED) continue;
            WorldTag tag = ApiBridge.tag(new DisplayAnimation(0, speed, DisplayAnimation.Playback.DEFAULT, 0), 0);
            check(tag.factor() == speed.factor(), "speed factor " + speed);
        }

        reject(() -> new DisplayAnimation(16, DisplayAnimation.Speed.NORMAL, DisplayAnimation.Playback.DEFAULT, 0));
        reject(() -> DisplayAnimation.paused(0, -.1));
        reject(() -> new DisplayAnimation(0, DisplayAnimation.Speed.PAUSED, DisplayAnimation.Playback.LOOP, 0));
        reject(() -> new DisplayAnimation(0, DisplayAnimation.Speed.NORMAL, DisplayAnimation.Playback.DEFAULT, .5));
        reject(() -> ApiBridge.animation(catalog.get(0), 16));
        check(WorldPreview.scale(.1f) == .1f && WorldPreview.scale(16) == 16, "scale bounds");
        reject(() -> WorldPreview.scale(0));
        reject(() -> WorldPreview.scale(Float.POSITIVE_INFINITY));

        AnimationInfo two = new AnimationInfo(0, "move", 2, DisplayAnimation.Playback.LOOP);
        PlaybackMath.State half = PlaybackMath.at(two, DisplayAnimation.looping(0), 1_000, 1_020);
        check(half.elapsedSeconds() == 1 && half.progress() == .5 && !half.finished(), "half loop progress");
        PlaybackMath.State wrapped = PlaybackMath.at(two, DisplayAnimation.looping(0), 23_990, 24_010);
        check(wrapped.elapsedSeconds() == 1 && wrapped.progress() == .5, "world clock wrap progress");
        PlaybackMath.State once = PlaybackMath.at(two, DisplayAnimation.once(0), 0, 40);
        check(once.progress() == 0 && once.finished(), "completed ONCE follows shader reset");
        PlaybackMath.State held = PlaybackMath.at(two, DisplayAnimation.holding(0), 0, 60);
        check(held.progress() == 1 && held.finished(), "completed HOLD clamps at last pose");
        PlaybackMath.State doubled = PlaybackMath.at(two, new DisplayAnimation(0,
            DisplayAnimation.Speed.DOUBLE, DisplayAnimation.Playback.LOOP, 0), 0, 10);
        check(doubled.progress() == .5, "speed-scaled progress");
        AnimationInfo shortLoop = new AnimationInfo(0, "short", .2, DisplayAnimation.Playback.LOOP);
        check(PlaybackMath.at(shortLoop, DisplayAnimation.looping(0), 100, 102).progress() == .5 &&
            PlaybackMath.at(shortLoop, DisplayAnimation.looping(0), 100, 104).progress() == 0,
            "short Native loop reaches its endpoint and peak on cadence");
        PlaybackMath.State stationary = PlaybackMath.at(two, DisplayAnimation.paused(0, .25), 0, 10_000);
        check(stationary.progress() == .25 && stationary.elapsedSeconds() == .5 && !stationary.finished(),
            "paused progress");
        AnimationInfo knownOnce = new AnimationInfo(0, "once", 2, DisplayAnimation.Playback.ONCE);
        check(PlaybackMath.at(knownOnce, DisplayAnimation.standard(0), 0, 40).finished(), "compiled default mode");
        check(PlaybackMath.at(new AnimationInfo(0, "old", 0, DisplayAnimation.Playback.DEFAULT),
            DisplayAnimation.standard(0), 0, 20).progress() == 0, "old catalog lacks timing");

        for (long ticks : new long[]{24001, 48001, 24_000L * 90000 + 2}) {
            check(PlaybackMath.at(two, DisplayAnimation.once(0), 0, ticks).finished(), "ONCE stays finished");
            check(PlaybackMath.at(two, DisplayAnimation.holding(0), 0, ticks).progress() == 1, "HOLD stays held");
        }
        for (var speed : DisplayAnimation.Speed.values()) {
            if (speed == DisplayAnimation.Speed.PAUSED) continue;
            var choice = new DisplayAnimation(0, speed, DisplayAnimation.Playback.LOOP, 0);
            var clip = new AnimationInfo(0, "odd", 307200.0 / 73129, DisplayAnimation.Playback.LOOP);
            for (long now : new long[]{23960, 24000, 48002, 24000L * 90001 + 17}) {
                var wire = PlaybackMath.carrier(clip, choice, 0, now);
                double x = Math.floorMod(now - wire.tag().start(), 24000) * speed.factor() / 20 / clip.seconds();
                double diff = x - PlaybackMath.at(clip, choice, 0, now).progress();
                check(Math.abs(diff - Math.rint(diff)) <= .501 * speed.factor() / 20 / clip.seconds(), "phase correction");
                check(wire.next() > now, "correction deadline");
            }
        }
        check(PlaybackMath.carrier(two, DisplayAnimation.holding(0), 0, 40).tag().start() == WorldTag.PHASES, "held endpoint");
        check(PlaybackMath.carrier(two, DisplayAnimation.once(0), 0, 40).tag().speed() == WorldTag.PAUSED, "once pinned");
        var dayLoop = new AnimationInfo(0, "day", 1200, DisplayAnimation.Playback.LOOP);
        var aligned = PlaybackMath.carrier(dayLoop, DisplayAnimation.looping(0), 100, 48100);
        check(aligned.next() == Long.MAX_VALUE && aligned.tag().speed() != WorldTag.PAUSED, "aligned day stays moving");
        var verySlow = new AnimationInfo(0, "long", 2400, DisplayAnimation.Playback.HOLD);
        var sparse = PlaybackMath.carrier(verySlow, DisplayAnimation.standard(0), 0, 24000);
        check(sparse.next() == 24020 && sparse.tag().speed() == WorldTag.PAUSED, "long hold correction");
        check(PlaybackMath.carrier(verySlow, DisplayAnimation.standard(0), 0, 48001).tag().start() == WorldTag.PHASES,
            "long hold pinned after two wraps");
        long before = 48113, elapsed = before - 7;
        double phase = PlaybackMath.at(two, DisplayAnimation.looping(0), 7, before).progress();
        var frozen = DisplayAnimation.paused(0, phase);
        check(PlaybackMath.at(two, frozen, before, before + 99999).progress() == phase, "pause across wraps");
        long destination = 11;
        var rebased = PlaybackMath.at(two, DisplayAnimation.looping(0), destination - elapsed, destination);
        check(rebased.progress() == phase && rebased.elapsedSeconds() == elapsed / 20.0, "resume in younger world");
        ((ModelCoreServiceImpl) service).close();
        try { service.models(); check(false, "retired API"); } catch (IllegalStateException expected) { ++checks; }
        System.out.println("Extension API: " + checks + " checks");
    }

    private static void reject(Runnable work) {
        try {
            work.run();
            check(false, "accepted invalid API value");
        } catch (IllegalArgumentException expected) {
            ++checks;
        }
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        ++checks;
    }
}
