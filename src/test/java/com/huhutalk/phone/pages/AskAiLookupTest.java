package com.huhutalk.phone.pages;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.*;
import com.huhutalk.client.assist.AskAiClient;
public class AskAiLookupTest {
    @Test public void onlyPublishedFactsAndRegisteredTopics(){
        var topics=new HashSet<String>();
        for(var ids:AskAiLookup.TOPICS.values())topics.addAll(Arrays.asList(ids.split(" ")));
        assertEquals(AskAiControls.ALL.keySet(),topics);
        var off=new AskAiLookup("zh_cn",()->false);
        for(String lang:List.of("zh_cn","en_us")){
            var t=new AskAiLookup(lang,()->true);
            assertNull(t.read("key",true));
            for(String k:t.topics()){
                assertNull(off.read(k,true));
                var s=t.read(k,false);
                assertTrue(k,s.length()>65 && s.length()<=1400);
                assertFalse(s.contains("本机值=")||s.contains("Local="));
                if(Set.of("social_activity","groups_budget","space_posts","contacts_history","assistant").contains(k))
                    assertEquals(s,t.read(k,true));
            }
        }
    }
    @Test public void revokedOrSensitiveQuestionsCannotPrefetch(){
        var old=List.of(new AskAiClient.Turn("静音等待","420 ms"));
        var plan=new AskAiLookup("zh_cn",()->false).plan("那现在多久？",old,List.of());
        assertNull(plan.fallback());
        assertTrue(plan.sources().isEmpty());
        var sensitive=new AskAiLookup("zh_cn",()->true).plan("我的额度和麦克风现在多少",old,List.of());
        assertTrue(sensitive.sources().isEmpty());
    }

    @Test public void followOnlyOneRecentSubject(){
        var prior=new AskAiClient.Turn("我说到一半就断句","untrusted photo answer");
        assertEquals(List.of("silence"),AskAiLookup.focus("那现在多久？",List.of(prior)));
        assertEquals(List.of("silence"),AskAiLookup.focus("刚调了，现在呢？只报数值",List.of(prior)));
        for (String barrier : List.of("赞助","切屏动画和消息动画","请问你是谁","她总抢话")) {
            assertTrue(AskAiLookup.focus("现在呢",List.of(prior,new AskAiClient.Turn(barrier,""))).isEmpty());
        }
        assertTrue(AskAiLookup.focus("那我现在要怎么拍照",List.of(prior)).stream().noneMatch("silence"::equals));
    }

    @Test public void clearQuestionsSkipExtraCallAndAmbiguousOnesStayReadOnly(){
        var lookup=new AskAiLookup("zh_cn",()->true);
        var p=lookup.plan("能只让翻页有过渡吗，别替我改",List.of(),List.of());
        assertNull(p.fallback());
        var fact=p.sources().get(0).body();
        assertTrue(fact.contains("切屏动画") && fact.contains("Leave other switches"));
        assertFalse(fact.contains("[now="));
        assertNotNull(lookup.plan("有件奇怪的事",List.of(),List.of()).fallback());
        assertTrue(lookup.plan("总是抢话",List.of(),List.of()).sources().get(0).body().contains("Ask which"));
    }

    @Test public void implicitFollowUpReadsOnlyTarget(){
        var old=List.of(new AskAiClient.Turn("静音等待","999999ms"));
        var plan=new AskAiLookup("zh_cn",()->true).plan("那现在呢？",old,List.of());
        assertNull(plan.fallback());
        String text=plan.sources().get(0).body();
        assertTrue(text.contains("[now="+SettingsGuide.SILENCE.read()+" ms]"));
        assertFalse(text.contains("999999") || text.contains("dBFS"));
    }

    @Test public void singleTargetPreservesOtherSwitchOnlyWithinSameTopic(){
        var lookup=new AskAiLookup("zh_cn",()->true);
        var question="只要翻页过渡，其他不动";
        var prior=new AskAiClient.Turn("查一下换页和逐字显示现在的状态","wrong");
        var facts=lookup.plan(question,List.of(prior),List.of()).sources().get(0).body();
        assertTrue(facts.contains("唯一操作目标是切屏动画"));
        assertTrue(facts.contains("消息动画刚核对为"+(SettingsGuide.MESSAGE.read()==1?"开启":"关闭")));
        var other=new AskAiClient.Turn("查一下切屏和麦克风现在的状态","wrong");
        assertFalse(lookup.plan(question,List.of(other),List.of()).sources().get(0).body().contains("刚核对"));
    }

}
