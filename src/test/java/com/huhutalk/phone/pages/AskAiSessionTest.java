package com.huhutalk.phone.pages;

import com.huhutalk.client.assist.AskAiClient.Turn;
import com.huhutalk.client.assist.AskAiGroupSettingsRead;
import com.huhutalk.client.assist.AskAiMaidSettingsRead;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class AskAiSessionTest {
    @Test public void scopedHistoryAndForget() {
        var session = new AskAiSession();
        var maid = session.topic("maid:one");
        var group = session.topic("group:one");
        for (int i=0;i<8;i++) maid.add(new Turn("q"+i,"a"));
        assertEquals("q4",maid.context().getFirst().question());
        assertTrue(group.context().isEmpty());
        maid.maid = List.of(AskAiMaidSettingsRead.Fact.SOCIAL);
        maid.voice = true;
        group.group = List.of(AskAiGroupSettingsRead.Fact.REPLIES);
        session.select("maid:one");
        assertTrue(session.topic(session.recent()).voice);
        assertTrue(session.topic("maid:two").maid.isEmpty());
        session.start("group:one");
        assertTrue(group.group.isEmpty());
        assertTrue(group.fresh);
        assertEquals(4,maid.context().size());
        session.clear();
        assertNull(session.recent());
        assertTrue(maid.context().isEmpty());
        assertFalse(maid.voice);
        assertTrue(maid.maid.isEmpty());
    }

    @Test public void freshTranscriptSurvivesForgetButNotNewChat() {
        var session = new AskAiSession();
        session.start("general");
        var topic = session.topic("general");
        topic.display = List.of(new Turn("q","a"));
        topic.add(topic.display.getFirst());
        topic.setting = SettingsGuide.FPS;
        session.clear();
        assertNull(topic.setting);
        assertTrue(topic.context().isEmpty());
        assertEquals(1,topic.display.size());
        session.start("general");
        assertTrue(topic.display.isEmpty());
    }

    @Test public void onlyExplicitSettingDrafts() {
        assertEquals(SettingsGuide.DND,SettingsGuide.parse("免打扰怎么设置").item());
        assertEquals(Integer.valueOf(0),SettingsGuide.DND.follow("那帮我关闭它").value());
        assertEquals(Integer.valueOf(1),SettingsGuide.DND.follow("帮我开启").value());
        assertNull(SettingsGuide.DND.follow("确认"));
        assertNull(SettingsGuide.DND.follow("不要关闭"));
        assertNull(SettingsGuide.DND.follow("帮我关闭另一个群的通知"));
        assertNull(SettingsGuide.BUDGET.follow("调到50"));
        assertNull(SettingsGuide.FPS.follow("设为999999"));
        assertNull(SettingsGuide.DND.follow("在哪里").value());
    }
}
