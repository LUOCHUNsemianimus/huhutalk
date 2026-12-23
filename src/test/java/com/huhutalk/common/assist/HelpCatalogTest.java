package com.huhutalk.common.assist;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HelpCatalogTest {
    @Test
    public void findsVoiceSetupAndIndividualVoicesInBothLanguages() {
        assertTopic("怎么配置语音站点？", "voice_platform", HelpCatalog.Destination.VOICE_PLATFORM);
        assertTopic("How do I set up the voice platform?", "voice_platform", HelpCatalog.Destination.VOICE_PLATFORM);
        assertTopic("怎么给不同女仆设置音色？", "maid_voice", HelpCatalog.Destination.CONTACTS);
        assertTopic("How do I assign different voices to my maids?", "maid_voice", HelpCatalog.Destination.CONTACTS);
    }

    @Test
    public void distinguishesMicrophoneModelAndSynthesis() {
        assertTopic("麦克风识别不了", "speech_input", HelpCatalog.Destination.NONE);
        assertTopic("Why does TTS say NO_CREDENTIALS?", "voice_error", HelpCatalog.Destination.VOICE_PLATFORM);
        assertTopic("女仆聊天模型在哪里设置", "model", HelpCatalog.Destination.NONE);
        assertTopic("DeepSeek error 401", "provider_error", HelpCatalog.Destination.NONE);
    }

    @Test
    public void exposesManualSourcesAndAvoidsUnrelatedNumberMatches() {
        assertEquals(HelpCatalog.Destination.SETTINGS, HelpCatalog.search("桌面图标").getFirst().destination());
        assertTrue(HelpCatalog.search("quest 1401").isEmpty());
        assertTrue(HelpCatalog.search("天气预报").isEmpty());
        assertFalse(HelpCatalog.search("dedicated server setup").isEmpty());
    }

    @Test
    public void understandsPlainQuestionsAboutAutonomousSettings() {
        assertTopic("为什么女仆不主动找我？", "social_owner", HelpCatalog.Destination.SOCIAL_OWNER);
        assertTopic("群聊没人回怎么办", "social_group", HelpCatalog.Destination.SOCIAL_GROUP);
        assertTopic("What's my auto like chance?", "space_automatic", HelpCatalog.Destination.SPACE);
        assertTopic("如何暂停任务", "agent_tasks", HelpCatalog.Destination.NONE);
        assertTrue(HelpCatalog.canReadSocialStatus(HelpCatalog.search("自由世界").getFirst()));
        assertFalse(HelpCatalog.canReadSocialStatus(HelpCatalog.search("DeepSeek error 401").getFirst()));
    }

    @Test
    public void findsSpecificOutingQuotaAndInteractionQuestions() {
        assertTopic("当前游戏未开启女仆外出", "social_world", HelpCatalog.Destination.SOCIAL_WORLD);
        assertTopic("允许女仆自己组织活动", "social_world", HelpCatalog.Destination.SOCIAL_WORLD);
        assertTopic("停下手头工作", "social_world", HelpCatalog.Destination.SOCIAL_WORLD);
        assertTopic("互动频率", "social_world", HelpCatalog.Destination.SOCIAL_WORLD);
        assertTopic("单女仆外出开关灰色", "social_maid", HelpCatalog.Destination.SOCIAL_MAID);
        assertTopic("群聊额度", "social_group", HelpCatalog.Destination.SOCIAL_GROUP);
        assertTopic("互动节奏", "space_automatic", HelpCatalog.Destination.SPACE);
        assertTopic("Why are maid outings are disabled?", "social_world", HelpCatalog.Destination.SOCIAL_WORLD);
        assertTopic("My maid outing switch is grayed out", "social_maid", HelpCatalog.Destination.SOCIAL_MAID);
        assertTopic("How do I change the group chat quota?", "social_group", HelpCatalog.Destination.SOCIAL_GROUP);
        assertTopic("space privacy", "space_automatic", HelpCatalog.Destination.SPACE);
    }

    @Test
    public void providesReferenceMaterialEvenForQuestionsWithNoKeywordMatch() {
        assertTrue(HelpCatalog.search("我刚进游戏，先从哪儿学起？").isEmpty());
        var references = HelpCatalog.referenceTopics();
        assertTrue(references.contains(HelpCatalog.search("语音合成").getFirst()));
        assertTrue(references.contains(HelpCatalog.search("群聊设置").getFirst()));
        assertTrue(references.contains(HelpCatalog.search("女仆通话").getFirst()));
    }

    private static void assertTopic(String question, String id, HelpCatalog.Destination destination) {
        var topic = HelpCatalog.search(question).getFirst();
        assertEquals("gui.huhutalk.ask_ai.topic." + id + ".title", topic.titleKey());
        assertEquals(destination, topic.destination());
    }
}
