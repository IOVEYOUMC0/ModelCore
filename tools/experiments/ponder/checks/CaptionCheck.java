package liveqa;

import com.google.gson.Gson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** Uses the same catalog and byte encoder as the real player path. No server or placeholder plugin required. */
public final class CaptionCheck {
    private static int checks;
    private static void check(boolean condition,String reason){
        if(!condition)throw new AssertionError(reason);
        checks++;
    }
    private static void fails(Runnable action,String reason){
        try{
            action.run();
        }catch(IllegalArgumentException expected){
            check(expected.getMessage().contains(reason),expected.toString());
            return;
        }
        throw new AssertionError("Expected "+reason);
    }
    private static Glyphs.Style modify(Glyphs.Style s,String field,int value){
        var gson=new Gson();
        var obj=gson.toJsonTree(s).getAsJsonObject();
        obj.addProperty(field,value);
        return gson.fromJson(obj,Glyphs.Style.class);
    }
    private static void testGeometry(Glyphs.Font font,Glyphs.Style style,Glyphs.Message msg){
        check(msg.width()<=style.maxWidth() && msg.width()>=style.minWidth(),"card width");
        check(style.top()+msg.height()+style.margin()<=style.area()[3],"button exclusion");
        check(msg.marks().size()<=font.capacity() && msg.rows().size()<=style.rows()+1,"glyph/row budget");
        check(msg.marks().stream().allMatch(m->m.x()>=style.padding() && m.x()+m.advance()<=msg.width()-style.padding()),"ink bounds "+msg);
        var words=msg.words(font,style);
        check(words.size()<=font.capacity()+1 && words.getFirst().asRGB()==msg.width()+(msg.height()<<8),"runtime box");
        int seen=0;
        for(var word:words.subList(1,words.size())){
            int value=word.asRGB(), id=value%font.radix(), xy=value/font.radix();
            var first=msg.marks().get(seen++);
            if(first.x()!=xy%80 || first.row()!=xy/80)throw new AssertionError("coordinate");
            if(id>=font.advances().length){
                int pair=id-font.advances().length;
                var second=msg.marks().get(seen++);
                if(first.id()!=font.index('0'+pair/10) || second.id()!=font.index('0'+pair%10)
                        || second.x()!=first.x()+first.advance()+style.tracking() || second.row()!=first.row())
                    throw new AssertionError("decimal pair");
            }else if(first.id()!=id)throw new AssertionError("glyph ID");
        }
        check(seen==msg.marks().size(),"lossless digit compression");
    }
    private static void layout(LessonPlugin.Catalog c){
        var style=c.styles().get("standard");
        var f=c.fonts().get(style.font());
        var letters=Glyphs.encode(f,style,"输出轮","Meshed gears turn in opposite directions.");
        check(letters.rows().equals(List.of("输出轮","Meshed gears turn","in opposite","directions.")),letters.rows().toString());
        var chinese=Glyphs.encode(f,style,"输出轮","先看输入轮再看输出轮。");
        check(chinese.rows().stream().noneMatch(s->s.startsWith("。")),"isolated full stop");
        var unknown=Glyphs.encode(f,style,"⚙","🧊\r\n𠮷");
        check(unknown.missing()==3 && unknown.rows().equals(List.of("?","?","?")),"code point fallback");
        var digits=c.styles().get("readout");
        var numFont=c.fonts().get(digits.font());
        int end=-1;
        for(String number:List.of("7","98","125")){
            var msg=Glyphs.encode(numFont,digits,"Gear 2","RPM "+number+" RPM");
            var last=msg.marks().getLast();
            if(end!=-1)check(last.x()==end,"number shifts suffix");
            end=last.x();
            testGeometry(numFont,digits,msg);
        }
        // Use a left-aligned copy so right alignment cannot hide a broken reserved-width calculation.
        var reserve=modify(style,"reserveDigits",3);
        var seven=Glyphs.encode(f,reserve,"","7 RPM").marks().getLast();
        var hundred=Glyphs.encode(f,reserve,"","125 RPM").marks().getLast();
        check(seven.x()==hundred.x(),"left aligned reserved digits");
        var compact=c.styles().get("compact");
        var small=Glyphs.encode(f,compact,"轮","1");
        var big=Glyphs.encode(f,compact,"输出轮","输出轮转动方向和输入轮相反。");
        check(small.width()<big.width() && small.height()<big.height(),"auto sizing");
        var longWord=Glyphs.encode(f,style,"a".repeat(100),"R".repeat(150));
        check(longWord.clipped() && longWord.rows().getFirst().endsWith("…") && longWord.rows().getLast().endsWith("…"),"long word");
        var width=Glyphs.encode(f,modify(style,"maxLines",1),"Title","Output switches direction");
        check(width.clipped() && !width.rows().getLast().matches(".*swit[a-z]{0,3}…"),width.rows().toString());
        var mini=new Glyphs.Font(f.glyphs(),f.advances(),8);
        var limited=Glyphs.encode(mini,style,"RPM","turn gears");
        check(limited.clipped() && limited.rows().getLast().equals("turn…"),limited.rows().toString());
        testGeometry(mini,style,limited);
        fails(()->Glyphs.validate(f,modify(modify(modify(style,"reserveDigits",8),"tracking",4),"width",64)),"Reserved digits");
        fails(()->modify(style,"offsetX",30).validate(),"Caption exceeds");
        fails(()->modify(style,"height",13).validate(),"Caption exceeds");
        var tiny=modify(modify(modify(style,"minWidth",12),"width",16),"titleSize",8);
        var tooWide=Glyphs.encode(f,tiny,"","输");
        check(tooWide.missing()==1 && tooWide.rows().getLast().equals("?"),"wide runtime glyph");
        for(String lang:c.locales()){
            var values=Map.of("part","Gear","rpm","1234");
            var request=new TextBindings.Request("live.long",Map.of());
            var translated=new TextBindings(c.placeholders(),values,null).resolve(c.dictionary().get(lang),request,"R");
            var msg=Glyphs.encode(f,style,translated.title(),translated.body());
            check(msg.clipped() && !msg.rows().getLast().endsWith("，…") && !msg.rows().getLast().contains("oppos…")
                    && msg.rows().getLast().endsWith("…"),msg.rows().toString());
            System.out.println(lang+" overflow "+msg.rows());
        }
        var random=new Random(948);
        var alphabet="0123456789转速变化，。！？（齿轮）ABCDEF gear motor\n 🧊".codePoints().toArray();
        for(var entry:c.styles().entrySet()){
            var s=entry.getValue();
            var font=c.fonts().get(s.font());
            for(int sample=0;sample<80;sample++){
                var text=new StringBuilder();
                for(int n=random.nextInt(240);n>0;n--)text.appendCodePoint(alphabet[random.nextInt(alphabet.length)]);
                var msg=Glyphs.encode(font,s,sample%2==0?"Gear 2":"输出轮",text.toString());
                testGeometry(font,s,msg);
            }
        }
    }
    private static void substitutions(){
        var locales=List.of("zh_cn","en","en_us");
        check(TextBindings.locale(locales,"en-US").equals("en_us"),"regional");
        check(TextBindings.locale(locales,"en_GB").equals("en"),"base");
        check(TextBindings.locale(locales,"de-DE").equals("zh_cn"),"fallback");
        var options=new TextBindings.Options(true,"?",10);
        var calls=new AtomicInteger();
        Function<String,String> provider=key->{
            calls.incrementAndGet();
            return switch(key){
                case "%mcqa_rpm%"->"317";
                case "%mcqa_nested%"->"{player}%mcqa_rpm%";
                case "%mcqa_long%"->"1".repeat(1025);
                case "%mcqa_null%"->null;
                default->key;
            };
        };
        var args=Map.of("player","AuditA","tick","34","rpm","%mcqa_rpm%");
        var texts=new TextBindings(options,args,provider);
        var a=new TextBindings.Request("a",Map.of());
        var first=texts.resolve(Map.of("a.name","%mcqa_rpm%","a.body","{player} %mcqa_rpm% <arg:tick> {rpm}"),a,"");
        check(first.title().equals("317") && first.body().equals("AuditA 317 34 %mcqa_rpm%") && calls.get()==1,"one pass");
        check(first.refresh(false) && first.refresh(true) && first.unresolved()==0,"poll while paused");
        var second=texts.resolve(Map.of("a.body","{missing}%mcqa_unknown%%mcqa_null%%mcqa_long%%mcqa_nested%"),a,"Part");
        check(second.unresolved()==4 && second.body().equals("????{player}%mcqa_rpm%"),"unknown, long or nested provider value");
        var third=texts.resolve(Map.of("a.body","{tick}"),a,"Part");
        check(third.unresolved()==0 && third.refresh(true) && !third.refresh(false),"paused tick");
        var absent=texts.resolve(Map.of(),a,"Stage");
        check(absent.title().equals("Stage") && absent.body().equals("?") && !absent.refresh(true),"lost translation");
        int before=calls.get();
        var disabled=new TextBindings(new TextBindings.Options(false,"-",10),args,provider);
        var fourth=disabled.resolve(Map.of("a.body","%mcqa_rpm%"),a,"");
        check(calls.get()==before && fourth.body().equals("-") && !fourth.refresh(true),"disabled hook");
        var parsed=TextBindings.Request.command(new String[]{"guide","key","a","name=one=two"});
        check(parsed.arguments().get("name").equals("one=two"),"literal equals");
        fails(()->TextBindings.Request.command(new String[]{"guide","key","a","a=1","a=2"}),"Duplicate");
        fails(()->new TextBindings.Request("NO",Map.of()),"Invalid caption");
    }
    private static void timeline(LessonPlugin.Catalog c){
        var gears=c.lessons().get("gears");
        check(gears.at(13).until()==14 && gears.at(14).until()==14 && gears.at(16).id().equals("hub"),"exclusive end");
        check(gears.key(80,-1)==72 && gears.key(72,-1)==40 && gears.key(40,1)==72,"key navigation");
        check(gears.progress(0)==0 && gears.progress(4)==40 && gears.progress(8)==80,"progress navigation");
        var base=gears.timeline();
        try(var one=base.play(0,false);var two=base.play(0,false)){
            check(one.advance(44).waiting() && one.state().tick()==40,"wait at 40");
            check(two.advance(6).tick()==6,"private clock");
            one.resume(50);
            check(one.advance(90).tick()==80,"resume");
            one.pause(91);
            one.seek(91,40);
            check(one.state().paused() && !one.state().waiting() && one.state().phase()==.5,"pause and seek");
            one.seek(92,0);
            one.resume(92);
            check(one.advance(132).waiting() && one.state().phase()==.5,"replay");
            one.seek(133,80);
            one.rate(133,-1);
            check(one.advance(176).waiting() && one.state().tick()==40,"reverse");
        }
    }
    public static void main(String[] argv)throws Exception{
        var c=new Gson().fromJson(Files.readString(Path.of(argv[0])),LessonPlugin.Catalog.class);
        layout(c);
        substitutions();
        timeline(c);
        System.out.println(checks+" checks passed");
    }
}
