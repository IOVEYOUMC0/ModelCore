package lab.modelcore;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static lab.modelcore.api.AnimationController.Blend.*;
import static lab.modelcore.compiler.RuntimeAnimation.*;
import static org.junit.jupiter.api.Assertions.*;

/** Hand-calculated local poses. No Minecraft world, clock, server or matrix library in the reference. */
final class AnimationMixerTest {
    private static final double EPS=1e-10;
    private static final byte ALL=POSITION|ROTATION|SCALE;

    private static double[] pose(double x,double degrees,double scale) {
        double h=Math.toRadians(degrees)/2;
        return new double[]{x,0,0,0,0,Math.sin(h),Math.cos(h),scale};
    }
    private static void assertRotation(double[] actual,double x,double y,double z,double w) {
        double norm=0;
        for(int i=3;i<=6;i++) norm+=actual[i]*actual[i];
        assertEquals(1,norm,EPS,"unit quaternion");
        double dot=actual[3]*x+actual[4]*y+actual[5]*z+actual[6]*w;
        double sign=dot<0?-1:1;
        assertArrayEquals(new double[]{sign*x,sign*y,sign*z,sign*w},Arrays.copyOfRange(actual,3,7),EPS);
    }
    private static void assertPose(double[] actual,double x,double degrees,double scale) {
        var expected=pose(x,degrees,scale);
        assertArrayEquals(Arrays.copyOf(expected,3),Arrays.copyOf(actual,3),EPS);
        assertRotation(actual,0,0,expected[5],expected[6]);
        assertEquals(scale,actual[7],EPS);
    }

    @Test void halfwayTurnThenAddFifteenDegreesWithoutReplacingLowerChannels() {
        var mixer=new AnimationMixer(pose(0,0,1));
        mixer.begin();
        mixer.add(pose(4,0,2),new byte[]{ALL},null,OVERRIDE,1);
        mixer.add(pose(999,90,9),new byte[]{ROTATION},null,OVERRIDE,.5);
        assertPose(mixer.pose,4,45,2);
        mixer.add(pose(-3,15,5),new byte[]{ROTATION},null,ADDITIVE,1);
        mixer.flush();
        assertPose(mixer.pose,4,60,2);
    }

    @Test void shortestArcCrossesTheSeamAndAntipodalRepresentationsStayStill() {
        var mixer=new AnimationMixer(pose(0,170,1));
        mixer.begin();
        mixer.add(pose(0,-170,1),new byte[]{ROTATION},null,OVERRIDE,.5);
        assertPose(mixer.pose,0,180,1);
        var other=pose(0,-180,1);
        mixer.add(other,new byte[]{ROTATION},null,OVERRIDE,.5);
        assertPose(mixer.pose,0,180,1);
        mixer.add(pose(0,180.00000001,1),new byte[]{ROTATION},null,OVERRIDE,.5);
        assertPose(mixer.pose,0,180.000000005,1);
    }

    @Test void additiveRightMultipliesTheLocalDeltaEvenWithRotatedBindPose() {
        double h=Math.sqrt(.5);
        // Bind Y(90), source Y(90) X(90). The independent local delta is X(90).
        var mixer=new AnimationMixer(new double[]{0,0,0,0,h,0,h,1});
        mixer.begin();
        mixer.add(pose(0,90,1),new byte[]{ROTATION},null,OVERRIDE,1);
        mixer.add(new double[]{0,0,0,.5,.5,-.5,.5,1},new byte[]{ROTATION},null,ADDITIVE,1);
        // Z(90) X(90) has positive Y. Left multiplication would give negative Y.
        assertRotation(mixer.pose,.5,.5,.5,.5);
    }

    @Test void weightedTracksNormalizeEachWrittenChannelAndKeepTheLowerPose() {
        var mixer=new AnimationMixer(pose(10,0,2));
        mixer.begin();
        mixer.add(pose(2,90,6),new byte[]{ALL},null,WEIGHTED,.5);
        mixer.add(pose(8,-30,20),new byte[]{POSITION},null,WEIGHTED,1);
        mixer.flush();
        // X has total 1.5. Rotation and scale have only .5 each.
        assertPose(mixer.pose,6,45,4);
        mixer.add(pose(0,90,2),new byte[]{ROTATION},null,WEIGHTED,.25);
        mixer.add(pose(0,0,2),new byte[]{ROTATION},null,WEIGHTED,.25);
        mixer.flush();
        assertPose(mixer.pose,6,45,4);
    }

    @Test void pairedWeightedFadeDoesNotDipAndAdditiveScaleUsesTheBindRatio() {
        var mixer=new AnimationMixer(pose(2,0,2));
        mixer.begin();
        mixer.add(pose(10,30,4),new byte[]{ALL},null,WEIGHTED,.5);
        mixer.add(pose(10,90,4),new byte[]{ALL},null,WEIGHTED,.5);
        mixer.flush();
        assertPose(mixer.pose,10,60,4);
        // Displacement increases by half of 6-2. Scale is multiplied by sqrt(8/2).
        mixer.add(pose(6,0,8),new byte[]{POSITION|SCALE},null,ADDITIVE,.5);
        assertPose(mixer.pose,12,60,8);
    }

    @Test void unwrittenBonesAndZeroWeightNeverLeakIntoTheNextSampleOrInstance() {
        var bind=new double[16];
        System.arraycopy(pose(0,0,1),0,bind,0,8);
        System.arraycopy(pose(7,-30,3),0,bind,8,8);
        var first=new AnimationMixer(bind);
        var other=new AnimationMixer(bind);
        var target=new double[16];
        System.arraycopy(pose(8,90,2),0,target,0,8);
        System.arraycopy(pose(99,80,5),0,target,8,8);
        first.begin();
        first.add(target,new byte[]{ALL,0},null,WEIGHTED,1);
        first.add(target,new byte[]{ALL,ALL},null,WEIGHTED,0);
        first.flush();
        assertPose(first.pose,8,90,2);
        assertPose(Arrays.copyOfRange(first.pose,8,16),7,-30,3);
        assertArrayEquals(bind,other.pose);
        first.begin();
        first.add(target,new byte[]{0,POSITION},null,WEIGHTED,.5);
        first.flush();
        assertPose(first.pose,0,0,1);
        assertPose(Arrays.copyOfRange(first.pose,8,16),53,-30,3);
        assertArrayEquals(bind,other.pose);
    }
}
