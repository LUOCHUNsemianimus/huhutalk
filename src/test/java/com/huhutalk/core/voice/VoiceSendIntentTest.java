package com.huhutalk.core.voice;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 单回调语音意图状态机：重复/冲突/只消费一次/失败取消/长度边界。
 */
public class VoiceSendIntentTest {

    @Test
    public void sameTextIsIdempotentAndDifferentTextConflicts() {
        VoiceSendIntent intent = new VoiceSendIntent();
        assertEquals(VoiceSendIntent.AttachResult.ATTACHED, intent.attach("主人，晚安。"));
        assertEquals(VoiceSendIntent.AttachResult.DUPLICATE, intent.attach("主人，晚安。"));
        assertEquals(VoiceSendIntent.AttachResult.CONFLICT, intent.attach("另一句话"));

        VoiceSendIntent.Pending pending = intent.consume();
        assertNotNull(pending);
        assertEquals("主人，晚安。", pending.text());
        assertNotNull(pending.messageId());
        assertFalse(pending.messageId().isBlank());
    }

    @Test
    public void consumeSucceedsExactlyOnce() {
        VoiceSendIntent intent = new VoiceSendIntent();
        intent.attach("只说一次");
        assertNotNull(intent.consume());
        assertNull(intent.consume());
        assertFalse(intent.hasIntent());
    }

    @Test
    public void cancelBeforeConsumePreventsSending() {
        VoiceSendIntent intent = new VoiceSendIntent();
        intent.attach("失败轮次");
        intent.cancel();
        assertNull(intent.consume());
        assertEquals(VoiceSendIntent.AttachResult.REJECTED, intent.attach("取消后不能再挂"));
        assertFalse(intent.hasIntent());
    }

    @Test
    public void blankAndOverlongTextAreRejected() {
        VoiceSendIntent intent = new VoiceSendIntent();
        assertEquals(VoiceSendIntent.AttachResult.REJECTED, intent.attach(null));
        assertEquals(VoiceSendIntent.AttachResult.REJECTED, intent.attach("   "));
        assertEquals(VoiceSendIntent.AttachResult.REJECTED,
                intent.attach("x".repeat(VoiceSendIntent.MAX_TEXT_CHARS + 1)));
        assertTrue(intent.hasIntent() == false);

        String boundary = "x".repeat(VoiceSendIntent.MAX_TEXT_CHARS);
        assertEquals(VoiceSendIntent.AttachResult.ATTACHED, intent.attach(boundary));
        assertEquals(boundary, intent.consume().text());
    }

    @Test
    public void trimmedTextKeepsBoundaryCheckConsistent() {
        VoiceSendIntent intent = new VoiceSendIntent();
        assertEquals(VoiceSendIntent.AttachResult.ATTACHED, intent.attach("  晚安  "));
        assertEquals("晚安", intent.consume().text());
    }

    @Test
    public void instructionIsPartOfIdempotencyPair() {
        VoiceSendIntent intent = new VoiceSendIntent();
        assertEquals(VoiceSendIntent.AttachResult.ATTACHED,
                intent.attach("主人，晚安。", "轻声"));
        assertEquals(VoiceSendIntent.AttachResult.DUPLICATE,
                intent.attach("主人，晚安。", "轻声"));
        assertEquals(VoiceSendIntent.AttachResult.DUPLICATE,
                intent.attach(" 主人，晚安。 ", " 轻声 "));
        assertEquals(VoiceSendIntent.AttachResult.CONFLICT,
                intent.attach("主人，晚安。", "兴奋"));
        assertEquals(VoiceSendIntent.AttachResult.CONFLICT,
                intent.attach("另一句", "轻声"));

        VoiceSendIntent.Pending pending = intent.consume();
        assertNotNull(pending);
        assertEquals("主人，晚安。", pending.text());
        assertEquals("轻声", pending.instruction());
        assertNull(intent.consume());
    }

    @Test
    public void invalidInstructionDoesNotOccupyIntent() {
        VoiceSendIntent intent = new VoiceSendIntent();
        assertEquals(VoiceSendIntent.AttachResult.REJECTED,
                intent.attach("主人", "a\u0000b"));
        assertFalse(intent.hasIntent());

        assertEquals(VoiceSendIntent.AttachResult.REJECTED,
                intent.attach("主人", "x".repeat(501)));
        assertFalse(intent.hasIntent());

        assertEquals(VoiceSendIntent.AttachResult.ATTACHED, intent.attach("主人"));
        assertEquals("", intent.consume().instruction());
    }

    @Test
    public void legacyPendingConstructorDefaultsToEmptyInstruction() {
        VoiceSendIntent.Pending pending = new VoiceSendIntent.Pending("msg-1", "旧文本");
        assertEquals("msg-1", pending.messageId());
        assertEquals("旧文本", pending.text());
        assertEquals("", pending.instruction());
        assertEquals(VoiceSendIntent.AttachResult.REJECTED,
                new VoiceSendIntent().attach("  "));
    }
}
