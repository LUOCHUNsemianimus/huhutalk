package com.huhutalk.core.chat;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ReplyLanguageTest {
    @Test
    public void currentPlayerLanguageWinsOverTheMaidPreference() {
        assertEquals(new ReplyLanguage("zh_cn", false),
                ReplyLanguage.effective("@酒狐 今天东边小麦哪半边浇过水？", "en_us"));
        assertEquals(new ReplyLanguage("en_us", false),
                ReplyLanguage.effective("Which half of the field did you water today?", "zh_cn"));
        assertEquals(new ReplyLanguage("ja_jp", false),
                ReplyLanguage.effective("今日は畑のどちら側に水をやった？", "zh_cn"));
    }

    @Test
    public void explicitSwitchWinsOverTheLanguageOfTheQuestion() {
        assertEquals("en_us", ReplyLanguage.effective("你们对旧风车有什么想法？请用英语回复。", "zh_cn").code());
        assertEquals("ja_jp", ReplyLanguage.effective("How is the field? Please answer in Japanese.", "en_us").code());
        assertEquals("zh_cn", ReplyLanguage.effective("どちらに水をやった？中国語で答えてください。", "ja_jp").code());
    }

    @Test
    public void ambiguousTextAndCaptionsWithoutWordsKeepTheConfiguredPreference() {
        assertEquals("ja_jp", ReplyLanguage.effective("予定？", "ja_jp").code());
        assertEquals("en_gb", ReplyLanguage.effective("@酒狐 👍", "en_gb").code());
        assertEquals("zh_tw", ReplyLanguage.effective("…", "zh_tw").code());
        assertFalse(ReplyLanguage.effective("", "en_us").allowLanguageInference());
    }

    @Test
    public void quotedInstructionsDoNotCountAndOtherLanguagesCanBeInferredFromTheTurn() {
        assertEquals("zh_cn", ReplyLanguage.effective("木牌上写着“请用英语回复”，这是什么意思？", "en_us").code());
        assertTrue(ReplyLanguage.effective("Quelle moitié du champ a été arrosée ?", "en_us").allowLanguageInference());
        var instruction = ReplyLanguage.effective("今天浇水了吗？", "en_us").instruction();
        assertTrue(instruction.startsWith("Effective reply language: Chinese (China) (zh-CN)."));
        assertTrue(instruction.contains("including a request for a language outside the configured preferences"));
    }
}
