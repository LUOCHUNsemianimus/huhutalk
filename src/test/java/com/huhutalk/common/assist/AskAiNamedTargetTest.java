package com.huhutalk.common.assist;

import org.junit.Test;

import static org.junit.Assert.*;

public class AskAiNamedTargetTest {
    @Test
    public void quotedNamesMustMatchInFull() {
        var text = AskAiNamedTarget.normalize("group 「North Side」 settings");
        assertFalse(AskAiNamedTarget.mentions(text, "North Side").isEmpty());
        assertTrue(AskAiNamedTarget.mentions(text, "North").isEmpty());
        assertTrue(AskAiNamedTarget.mentions("group northbound", "North").isEmpty());
    }

    @Test
    public void usesChineseGroupSuffixAndDistinguishesGenericQuotes() {
        assertFalse(AskAiNamedTarget.mentions("北方群的设置", "北方群").isEmpty());
        assertFalse(AskAiNamedTarget.explicitlyNamed(AskAiNamedTarget.normalize("怎么开启「消息免打扰」？")));
        assertTrue(AskAiNamedTarget.explicitlyNamed(AskAiNamedTarget.normalize("请问「未加入的群」的设置")));
    }

    @Test
    public void quickSetupRequiresDirectIntentAndExactTarget() {
        assertTrue(AskAiNamedTarget.genericQuickSetup("Help me configure."));
        assertTrue(AskAiNamedTarget.genericQuickSetup("请帮我配置当前群！"));
        assertFalse(AskAiNamedTarget.quickSetupCommand("How can you help me configure this group?"));
        assertTrue(AskAiNamedTarget.matchesQuickSetupTarget("Help me configure group “North Side”", "North Side"));
        assertFalse(AskAiNamedTarget.matchesQuickSetupTarget("Help me configure group “North Side”", "North"));
        assertTrue(AskAiNamedTarget.matchesQuickSetupTarget("帮我配置「北方群」", "北方群"));
    }
}
