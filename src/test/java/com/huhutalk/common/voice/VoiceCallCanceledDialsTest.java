package com.huhutalk.common.voice;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 纯 JUnit：拨号取消缓存只清理匹配的迟到 accepted，且容量/寿命有界。 */
public class VoiceCallCanceledDialsTest {

    private static final long EPOCH = 7L;
    private static final String NONCE = "nonce-old";
    private static final String MAID = "maid-old";

    @Test
    public void lateAcceptedAfterCancelIsConsumedOnlyOnce() {
        VoiceCallCanceledDials dials = new VoiceCallCanceledDials();
        assertTrue(dials.remember(EPOCH, NONCE, MAID, 0L));

        // 第一次迟到 STATE 命中并移除记录；重复 STATE 不能再发第二次 HANGUP。
        assertTrue(dials.consume(EPOCH, NONCE, MAID, 1L));
        assertFalse(dials.consume(EPOCH, NONCE, MAID, 2L));
        assertEquals(0, dials.size());
    }

    @Test
    public void newDialDoesNotRemoveOldCanceledEntry() {
        VoiceCallCanceledDials dials = new VoiceCallCanceledDials();
        assertTrue(dials.remember(EPOCH, "nonce-old", MAID, 0L));
        // 新 call 活跃时记录仍在；清理旧 call 不会碰新 call 的记录。
        assertTrue(dials.remember(EPOCH, "nonce-new", MAID, 1L));

        assertTrue(dials.consume(EPOCH, "nonce-old", MAID, 2L));
        assertFalse(dials.consume(EPOCH, "nonce-old", MAID, 3L));
        assertTrue(dials.consume(EPOCH, "nonce-new", MAID, 4L));
    }

    @Test
    public void expiredEntryCannotCleanLateCall() {
        VoiceCallCanceledDials dials = new VoiceCallCanceledDials();
        assertTrue(dials.remember(EPOCH, NONCE, MAID, 0L));
        assertFalse(dials.consume(EPOCH, NONCE, MAID, VoiceCallCanceledDials.TTL_NANOS));
        assertEquals(0, dials.size());
    }

    @Test
    public void wrongEpochNonceOrMaidCannotCleanOtherSession() {
        VoiceCallCanceledDials dials = new VoiceCallCanceledDials();
        assertTrue(dials.remember(EPOCH, NONCE, MAID, 0L));

        assertFalse(dials.consume(EPOCH + 1L, NONCE, MAID, 1L));
        assertFalse(dials.consume(EPOCH, "nonce-other", MAID, 1L));
        assertFalse(dials.consume(EPOCH, NONCE, "maid-other", 1L));
        // 不匹配的尝试不能消费原记录。
        assertTrue(dials.consume(EPOCH, NONCE, MAID, 1L));
    }

    @Test
    public void capacityIsBoundedAndOldestIsEvicted() {
        VoiceCallCanceledDials dials = new VoiceCallCanceledDials();
        int total = VoiceCallCanceledDials.MAX_ENTRIES + 4;
        for (int i = 0; i < total; i++) {
            assertTrue(dials.remember(EPOCH, "nonce-" + i, MAID, i));
        }
        assertEquals(VoiceCallCanceledDials.MAX_ENTRIES, dials.size());
        // 最旧的 4 条已被淘汰，最新的仍在。
        for (int i = 0; i < 4; i++) {
            assertFalse(dials.consume(EPOCH, "nonce-" + i, MAID, total));
        }
        assertTrue(dials.consume(EPOCH, "nonce-" + (total - 1), MAID, total + 1));
    }

    @Test
    public void clearDropsConnectionEntries() {
        VoiceCallCanceledDials dials = new VoiceCallCanceledDials();
        assertTrue(dials.remember(EPOCH, NONCE, MAID, 0L));
        dials.clear();
        assertEquals(0, dials.size());
        assertFalse(dials.consume(EPOCH, NONCE, MAID, 1L));
    }
}
