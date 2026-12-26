package com.huhutalk.phone.pages;

import org.junit.Test;
import static org.junit.Assert.*;

public class AutonomyGuideTest {
    @Test public void bilingualIntentsChooseOnlyNavigationScope() {
        for (String q : new String[]{"重置今日全服额度", "restore server limit",  "private chat interval", "动态互动间隔", "follow the activity level"})
            assertEquals(q, AutonomyGuide.Scope.WORLD, AutonomyGuide.match(q, false).scope());
        for (String q : new String[]{"不再限制我的额度", "恢复我的额度限制", "为什么群聊停止", "my group quota is reserved", "remove my quota limit"})
            assertEquals(q, AutonomyGuide.Scope.GROUP, AutonomyGuide.match(q, false).scope());
        assertEquals(AutonomyGuide.Scope.GROUP, AutonomyGuide.match("重置今日额度", true).scope());
        assertEquals(AutonomyGuide.Scope.WORLD, AutonomyGuide.match("重置今日额度", false).scope());
    }
    @Test public void unrelatedRequestsRemainInExistingFlow() {
        assertNull(AutonomyGuide.match("群聊不回复怎么办", true));
        assertNull(AutonomyGuide.match("set group budget to 20", true));
        assertNull(AutonomyGuide.match("关闭免打扰", false));
        assertNull(AutonomyGuide.match("群聊不再回复", true));
        assertNull(AutonomyGuide.match("群聊停止播放视频", true));
        assertNull(AutonomyGuide.match("group chat stopped playing video", true));
        assertNull(AutonomyGuide.match("群聊多久回复一次消息", true));
        assertNull(AutonomyGuide.match("女仆会主动私聊我吗", false));
    }
    @Test public void naturalQuestionsRouteToCorrectScope() {
        for (String q : new String[]{ "空间动态多久发一次", "女仆多久主动私聊一次",
                "女仆主动私聊间隔", "多久发一次空间动态",
                  "女仆主动私聊多久一次",
                "今日自主运行额度已耗尽", "为什么还有额度却不主动开聊", "不再限制全服额度",
                "how often do posts appear", "autonomous quota is exhausted", "remove server quota limit"})
            assertEquals(q, AutonomyGuide.Scope.WORLD, AutonomyGuide.match(q, false).scope());
        for (String q : new String[]{"重置群赞助额度", "不再限制我的额度", "reset my sponsor quota", "remove my allowance limit"})
            assertEquals(q, AutonomyGuide.Scope.GROUP, AutonomyGuide.match(q, false).scope());
    }
    @Test public void groupTimingOpensGroupControlsWithoutChangingPaymentScope() {
        for (String q : new String[]{"群聊互动间隔", "怎么改群聊间隔", "群聊多久主动发言一次",
                "群聊主动发言多久一次", "多久在群聊主动发言一次", "本群改到15分钟", "my group interval"})
            assertEquals(q, AutonomyGuide.Scope.GROUP_RHYTHM, AutonomyGuide.match(q, false).scope());
        for (String q : new String[]{"全服群聊间隔", "重置今日群事件与调用", "不再限制全服额度", "reset group events"})
            assertEquals(q, AutonomyGuide.Scope.WORLD, AutonomyGuide.match(q, true).scope());
        assertNull(AutonomyGuide.match("群聊不回复多久了", true));
        assertNull(AutonomyGuide.match("改群聊额度档位", true));
    }
    @Test public void noAuthorityOrValuesAreRepresented() {
        var result = AutonomyGuide.match("重置今日全服额度并授权", false);
        assertEquals(AutonomyGuide.Scope.WORLD, result.scope());
        assertEquals(1, result.getClass().getRecordComponents().length);
    }
}
