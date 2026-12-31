package example.rover;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DriveTest {
    private final Drive drive=new Drive(new Drive.Pose(0,0,0));
    private static final Drive.Input GO=new Drive.Input(true,false,false,false,false);
    private static final Drive.Input LEFT=new Drive.Input(true,false,true,false,false);
    private void step(Drive.Input input) { drive.step(input,Drive.RADIUS,p->true); }

    @Test void turnsOnlyWhileMovingAndBrakesImmediately() {
        for(int i=0;i<40;i++) step(GO);
        assertTrue(drive.pose().z()>6);
        assertEquals(0,drive.pose().x());
        for(int i=0;i<10;i++) step(LEFT);
        assertTrue(drive.pose().yaw()<0 && drive.pose().x()>0);
        var here=drive.pose();
        double roll=drive.roll();
        step(Drive.Input.PARK);
        assertEquals(here,drive.pose());
        assertEquals(roll,drive.roll());
        assertEquals(0,drive.velocity());
    }
    @Test void rejectedMotionCannotRotateWheelsOrCrossChunkEdge() {
        step(GO);
        var before=drive.pose();
        double roll=drive.roll();
        assertEquals(-before.z()/Drive.RADIUS,roll,1e-12);
        drive.step(LEFT,Drive.RADIUS,p->false);
        assertEquals(before,drive.pose());
        assertEquals(roll,drive.roll());
        step(new Drive.Input(false,true,false,false,false));
        assertTrue(drive.roll()>roll);
    }
    @Test void wheelVariantScalesRotationAndLongRunsRemainFinite() {
        drive.step(GO,Drive.RADIUS*1.08,p->true);
        assertEquals(-drive.pose().z()/(Drive.RADIUS*1.08),drive.roll(),1e-12);
        for(int i=0;i<100000;i++) step(LEFT);
        assertTrue(Math.abs(drive.pose().yaw())<=180 && Math.abs(drive.roll())<=Math.PI);
    }
}
