package lab.modelcore;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import lab.modelcore.api.BoneBox;
import lab.modelcore.api.AnimationInfo;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.compiler.ModelPose;
import lab.modelcore.compiler.Scene;
import org.bukkit.Location;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.compiler.Data.map;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeBonesTest {
    @Test void poseClockMatchesFullPlaybackAcrossSpeedsModesAndEndpoints() {
        for(var mode:DisplayAnimation.Playback.values()) for(var override:DisplayAnimation.Playback.values())
            for(var speed:DisplayAnimation.Speed.values()) for(double seconds:new double[]{0,.5,1.23456,1200}) {
                var clip=new AnimationInfo(0,"test",seconds,mode);
                var animation=speed==DisplayAnimation.Speed.PAUSED ? DisplayAnimation.paused(0,.6)
                    : new DisplayAnimation(0,speed,override,0);
                for(long tick:new long[]{0,10,11,19,20,21,22,100,24010,70000}) {
                    assertEquals(PlaybackMath.at(clip,animation,10,tick).progress(),
                        PlaybackMath.progress(clip,animation,10,tick),0);
                }
            }
    }

    private static RuntimeBones bones() {
        var scene=new Scene();
        scene.bones.add(new Scene.Bone("id","point",-1,new double[]{16,0,8},new double[3]));
        var options=map("world",map("origin",List.of(16,0,0),"scale",2));
        var names=List.of("point");
        return new RuntimeBones("fish","key",names,ModelPose.prepare(scene,options,names));
    }

    @Test void customVisibilityDoesNotPoisonTheSharedFrameCache() {
        var frame=bones().frame();
        frame.sample(0,0,new lab.modelcore.api.BoneSampler.Mix(List.of(),
            List.of(lab.modelcore.api.BoneSampler.Adjustment.visibility(0,false)),null));
        assertFalse(frame.visible(0));
        frame.sample(0,0);
        assertTrue(frame.visible(0));
    }

    @Test void sourceAndWorldPointsUseOneScaleAndOneRotation() {
        var sampler=bones();
        var frame=sampler.frame();
        assertThrows(IllegalStateException.class,()->frame.visible(0));
        var buffer=RuntimeBones.match(frame,"fish","key");
        assertThrows(IllegalArgumentException.class,()->RuntimeBones.match(frame,"fish.native","key"));
        assertThrows(IllegalArgumentException.class,()->RuntimeBones.match(frame,"fish","other"));
        var xyz=new double[3];
        frame.sample(0,.5);
        assertFalse(frame.worldSpace());
        assertEquals(.5,frame.phase());
        assertEquals(0,frame.clip());
        frame.point(0,0,0,0,xyz,0);
        assertArrayEquals(new double[]{16,0,8},xyz);
        var box=new BoneBox(-1,-1,-1,1,1,1);
        assertEquals(7,frame.intersect(0,box,16,0,0,0,0,3,8));
        var at=new Location(null,2,3,4,90,0);
        buffer.world(0,0,at,new Vector3f(),new Quaternionf(),1,1,1,null);
        assertTrue(frame.worldSpace());
        frame.point(0,0,0,0,xyz,0);
        assertArrayEquals(new double[]{1,3,4},xyz,1e-12);
        assertEquals(.875,frame.intersect(0,box,0,3,4,1,0,0,5),1e-12);
        at.setYaw(0); at.setPitch(90);
        buffer.world(0,0,at,new Vector3f(0,1,0),new Quaternionf(),2,2,2,null);
        frame.point(0,0,0,0,xyz,0);
        assertArrayEquals(new double[]{2,1,5},xyz,1e-12);
        at.setPitch(0);
        buffer.world(0,0,at,new Vector3f(1,0,0),new Quaternionf(0,1,0,0),2,-3,4,new Quaternionf(1,0,0,0));
        frame.point(0,8,8,0,xyz,0);
        assertArrayEquals(new double[]{1,6,8},xyz,1e-12);
        var matrix=new double[13];
        frame.matrix(0,matrix,1);
        assertEquals(3,matrix[4]);
        assertEquals(8,matrix[12]);
        assertThrows(IllegalArgumentException.class,()->frame.sample(0,2));
        assertThrows(IllegalStateException.class,frame::phase);
    }

    @Test void preparationQueueRejectsOverflowAndCancelsQueuedAndRunningWork(@TempDir Path dir) throws Exception {
        var converter=new ConverterService(dir,Runnable::run);
        var started=new CountDownLatch(1);
        var interrupted=new CountDownLatch(1);
        var calls=new ArrayList<CompletableFuture<?>>();
        var callbacks=new java.util.concurrent.atomic.AtomicInteger();
        try {
            calls.add(converter.prepare(()->{
                started.countDown();
                try { Thread.sleep(30000); }
                finally { interrupted.countDown(); }
                return 1;
            }).toCompletableFuture());
            assertTrue(started.await(5,TimeUnit.SECONDS));
            for(int i=0;i<7;i++) calls.add(converter.prepare(()->1).toCompletableFuture());
            for(var call:calls) call.whenComplete((v,e)->{
                if(e!=null && !Thread.holdsLock(converter)) callbacks.incrementAndGet();
            });
            var excess=converter.prepare(()->2).toCompletableFuture();
            assertInstanceOf(RejectedExecutionException.class,assertThrows(CompletionException.class,excess::join).getCause());
        } finally { converter.close(); }
        assertTrue(interrupted.await(5,TimeUnit.SECONDS));
        assertEquals(8,callbacks.get());
        for(var call:calls) assertTrue(call.isCompletedExceptionally());
        assertTrue(converter.prepare(()->2).toCompletableFuture().isCompletedExceptionally());
    }
}
