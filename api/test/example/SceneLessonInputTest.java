package example;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lab.modelcore.api.SceneProgram;
import lab.modelcore.composer.SceneDocument;
import org.junit.jupiter.api.Test;

import static example.SceneLesson.Input.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class SceneLessonInputTest {
    @Test void worldNoteUsesTheWholeAffineTransformAndRejectsInvalidOffsets() {
        assertNull(SceneLesson.WorldNote.parse(new String[]{"world"},1));
        var note=SceneLesson.WorldNote.parse("kitchen world pressure --offset 7 1 -1.25 Steam pressure".split(" "),2);
        assertEquals("pressure",note.name());
        assertEquals("Steam pressure",note.text());
        var m=new double[]{0,-.25,0,10, .25,0,0,20, 0,0,.25,-2};
        assertEquals(9.75,note.offset().coordinate(m,0));
        assertEquals(21.75,note.offset().coordinate(m,1));
        assertEquals(-2.3125,note.offset().coordinate(m,2));
        assertEquals(PartLabel.Offset.ZERO,SceneLesson.WorldNote.parse(new String[]{"press","压头"},0).offset());
        for(var bad:List.of("part","part --offset 1 2 3","part --offset NaN 1 2 hidden",
                "part --offset 0 129 1 label","part --offset 0 -1 -Infinity label","part "+"x".repeat(97),"part x\ny"))
            assertThrows(IllegalArgumentException.class,()->SceneLesson.WorldNote.parse(bad.split(" "),0));
    }

    @Test void annotationAndWaitTextSurvivePauseButNotReplay() throws Exception {
        try(var in=getClass().getResourceAsStream("/scenes/paired.json")) {
            var program=new SceneProgram(SceneDocument.read("paired.json",in));
            var session=program.timeline().play(0,false);
            assertTrue(SceneLesson.callout(program,session.state(),Locale.CHINA).lines().isEmpty());
            assertEquals("Output",SceneLesson.callout(program,session.advance(16),Locale.US).title());
            var wait=session.advance(60);
            assertTrue(wait.waiting());
            var label=SceneLesson.callout(program,wait,Locale.CHINA);
            assertEquals("输出轮 · 观察转向",label.title());
            assertEquals(List.of("输出轮","观察转向"),label.lines());
            session.seek(60,0);
            assertEquals("",SceneLesson.callout(program,session.state(),Locale.CHINA).title());
        }
    }

    @Test void hideChildNotesWithParentAndKeepFullLocalizedText() throws Exception {
        String description="注".repeat(17)+"🛠"+" detail".repeat(7);
        String source="""
            {"version":1,"id":"test:labels","duration":30,
             "models":{"root":"box","part":{"model":"gear","parent":"root"}},
             "timeline":[
               {"tick":0,"action":"annotate","target":"part","key":"test.part","text":"%s"},
               {"tick":10,"action":"hide","target":"root"},
               {"tick":20,"action":"show","target":"root"}
             ]}
            """.formatted(description);
        try(var in=new java.io.ByteArrayInputStream(source.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            var program=new SceneProgram(SceneDocument.read("labels.json",in));
            var session=program.timeline().play(0,false);
            var note=SceneLesson.callout(program,session.state(),Locale.ENGLISH);
            assertTrue(note.title().endsWith("…"));
            assertEquals(description,String.join("",note.lines()));
            assertFalse(note.lines().stream().anyMatch(line->Character.isHighSurrogate(line.charAt(line.length()-1))));
            assertTrue(SceneLesson.callout(program,session.advance(10),Locale.ENGLISH).lines().isEmpty());
            assertEquals(note,SceneLesson.callout(program,session.advance(20),Locale.ENGLISH));
        }
    }
    @Test void chapterClockStopsAtWaitAndUsesWorldTimeForReversal() {
        var session=SceneLesson.SCORE.play(0,false);
        var page=SceneLesson.moving(session.advance(60),157.5,1.05,1,23999);
        assertEquals(.3,page.clock().phase());
        assertEquals(.5,page.clock().at(24039),1e-9);
        var waiting=SceneLesson.moving(session.advance(175),157.5,1.05,1,24114);
        assertNull(waiting.clock());
        assertEquals(.8,waiting.phase());
        session.resume(176);
        var reverse=SceneLesson.moving(session.state(),157.5,1.05,-.5,24115);
        assertEquals(.75,reverse.clock().at(24135),1e-9);
    }
    @Test void allOrderedPairsKeepOrdinaryControlsAndGiveClosePriority() {
        for(int first=45;first<=53;first++) for(int second=45;second<=53;second++) {
            var input=new SceneLesson.Input();
            assertEquals(first==53?CLOSE:QUEUED,input.offer(first));
            assertEquals(first==53?CLOSING:second==53?CLOSE:QUEUED,input.offer(second));
            boolean close=first==53 || second==53;
            assertEquals(close,input.closing());
            assertEquals(!close,input.pending());
            var sent=new ArrayList<Integer>();
            input.drain(sent::add);
            assertEquals(close?List.of():List.of(first,second),sent);
            assertFalse(input.pending());
            input.drain(slot->fail("Replayed "+slot));
        }
    }

    @Test void closeBypassesCapacityAndDoesNotSpillIntoAnotherSession() {
        var old=new SceneLesson.Input();
        var current=new SceneLesson.Input();
        assertEquals(NOT_BUTTON,current.offer(44));
        assertEquals(NOT_BUTTON,current.offer(54));
        assertEquals(QUEUED,current.offer(49));
        for(int i=0;i<32;i++) assertEquals(QUEUED,old.offer(45+i%8));
        assertEquals(FULL,old.offer(50));
        assertEquals(CLOSE,old.offer(53));
        assertFalse(old.pending());
        assertEquals(CLOSING,old.offer(47));
        assertFalse(current.closing());
        assertEquals(QUEUED,current.offer(50));
        var sent=new ArrayList<Integer>();
        current.drain(sent::add);
        assertEquals(List.of(49,50),sent);
        assertEquals(CLOSE,current.offer(53));
    }

    @Test void overflowKeepsFirstControlsAndCapacityResetsOnDrain() {
        var input=new SceneLesson.Input();
        var expected=new ArrayList<Integer>();
        for(int i=0;i<32;i++) {
            int slot=45+i%8;
            expected.add(slot);
            assertEquals(QUEUED,input.offer(slot));
        }
        assertEquals(FULL,input.offer(45));
        var sent=new ArrayList<Integer>();
        input.drain(sent::add);
        assertEquals(expected,sent);
        assertEquals(QUEUED,input.offer(47));
    }
}
