package com.huhutalk.client.assist;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class AskAiSocialKnowledgeTest {
    private String facts(String question, String... questions) {
        var history = new ArrayList<AskAiClient.Turn>();
        for (String item : questions) history.add(new AskAiClient.Turn(item, "模型说群额度是秘密999"));
        var sources = new ArrayList<AskAiClient.Source>();
        AskAiSocialKnowledge.append(sources, question, history, "zh_cn", 0);
        assertTrue(sources.size() <= 1);
        if (sources.isEmpty()) return "";
        var text = sources.get(0).body();
        assertFalse(text.contains("秘密"));
        assertTrue(text.length() <= 1500);
        return text;
    }

    @Test public void relationAndSuccessiveQuestions() {
        String q = "全服额度和群额度有啥关系", second = "就是调节活跃档位的那个";
        assertTrue(facts(q).contains("不相加"));
        assertTrue(facts(second,q).contains("赞助"));
        String facts = facts("那各个档位之间有什么不同？",q,second);
        assertTrue(facts.contains("节省 群60分钟 安静300"));
        assertTrue(facts.contains("日常 群30分钟 安静120"));
        assertTrue(facts.contains("活跃 群15分钟 安静30"));
        assertTrue(facts.contains("群事件8 自动调用128"));
        assertTrue(facts.contains("自定义"));
    }

    @Test public void doesNotRecoverUnrelatedOrExpiredContext() {
        assertEquals("",facts("那各个档位之间有什么不同？"));
        assertEquals("",facts("那怎么调低视频画质","群聊档位"));
        assertEquals("",facts("那怎么调低","群聊","我想改主题色"));
        assertEquals("",facts("那怎么办","群聊","那呢","那呢","那呢","那呢"));
        assertEquals("",facts("怎么换铃声","群额度"));
        assertEquals("",facts("哪个更好","问好"));
        assertEquals("",facts("三个地方怎么拍照"));
        assertEquals("",facts("那怎么设置","我只想拍照","请问这个"));
        assertFalse(facts("那她发朋友圈呢","私聊 SECRET_ID").contains("SECRET_ID"));
    }

    @Test public void ambiguousCostAndPlayerFollowUp() {
        String f = facts("那我自己开口也算进去吗？","她们三个地方一起冒泡，花的是同一份吗？");
        assertTrue(f.contains("不占自主调用额度"));
        assertTrue(f.contains("产生模型费"));
        assertTrue(f.contains("个人赞助"));
    }

    @Test public void sharingAndFrequencyAreDistinct() {
        String f=facts("她总发朋友圈，怎么让她私下找我");
        assertTrue(f.contains("她更喜欢在哪里分享"));
        assertTrue(f.contains("保留频率"));
        assertTrue(f.contains("允许自主发布空间动态"));
        assertTrue(f.contains("她多常想分享日常"));
        assertTrue(facts("她们太吵了").contains("减少打扰"));
        assertTrue(facts("让群里热闹点怕烧钱").contains("费用"));
    }

    @Test public void onlyPublicNoiseCanBeRemoved() {
        var manual = new AskAiClient.Source("联系人 / 联系人设置","SOS");
        var snapshot = new AskAiClient.Source("当前设置","scope");
        var sources = new ArrayList<>(List.of(manual,snapshot));
        AskAiSocialKnowledge.append(sources,"活跃档位有什么不同",List.of(),"zh_cn",1);
        assertEquals(snapshot,sources.get(0));
        assertFalse(sources.contains(manual));
        sources = new ArrayList<>(List.of(manual,snapshot));
        AskAiSocialKnowledge.append(sources,"群聊额度跟删除联系人有关吗",List.of(),"zh_cn",1);
        assertTrue(sources.contains(manual));
        assertTrue(sources.contains(snapshot));
    }

    @Test public void englishPublicFactsOnly() {
        var sources = new ArrayList<AskAiClient.Source>();
        AskAiSocialKnowledge.append(sources,"What about the active preset?",
                List.of(new AskAiClient.Turn("group quota XYZ_PRIVATE","another private answer")), "en_us", 0);
        String text=sources.get(0).body();
        assertTrue(text.contains("ACTIVE group 15"));
        assertTrue(text.contains("sponsorship"));
        assertFalse(text.contains("PRIVATE"));
        assertFalse(text.contains("private answer"));
    }
}
