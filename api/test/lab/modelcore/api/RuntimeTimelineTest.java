package lab.modelcore.api;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeTimelineTest {
    @Test void crossingsAreIndependentOfSamplingAndDeterministicAtSeams() {
        var actual=new ArrayList<String>();
        AnimationTimeline.Crossing hit=(cycle,index,at)->actual.add(cycle+":"+index);
        AnimationTimeline.scan(List.of(.4),Double::doubleValue,1,true,.3,2.5,false,hit);
        assertEquals(List.of("0:0","1:0","2:0"),actual);
        actual.clear();
        for(int tick=0;tick<10;tick++)
            AnimationTimeline.scan(List.of(.4),Double::doubleValue,1,false,tick*.05,(tick+1)*.05,tick==0,hit);
        assertEquals(List.of("0:0"),actual);
        actual.clear();
        var events=List.of(0.,.5,.5,1.);
        AnimationTimeline.scan(events,Double::doubleValue,1,true,0,1,true,hit);
        AnimationTimeline.scan(events,Double::doubleValue,1,true,1,1.1,false,hit);
        assertEquals(List.of("0:0","0:1","0:2","0:3","1:0"),actual);
        assertThrows(IllegalArgumentException.class,()->AnimationTimeline.scan(events,Double::doubleValue,1,true,0,257,true,hit));
    }
}
