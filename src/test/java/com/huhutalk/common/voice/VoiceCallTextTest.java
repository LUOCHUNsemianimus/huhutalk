package com.huhutalk.common.voice;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 纯 JUnit：通话朗读分块的长度、标点优先、标签与 surrogate 安全。 */
public class VoiceCallTextTest {

    @Test
    public void shortTextStaysOnePiece() {
        List<String> pieces = VoiceCallText.split("主人，晚上好。");
        assertEquals(List.of("主人，晚上好。"), pieces);
    }

    @Test
    public void everyPieceIsBoundedAndPrefersSentenceEnd() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            text.append("这是第").append(i).append("句适合口语朗读的话。");
        }
        List<String> pieces = VoiceCallText.split(text.toString());
        assertTrue(pieces.size() > 1);
        for (String piece : pieces) {
            assertFalse(piece.isBlank());
            assertTrue(piece.length() <= VoiceCallText.MAX_PIECE_CHARS);
            assertTrue(piece.endsWith("。"));
        }
        assertEquals(text.toString(), String.join("", pieces));
    }

    @Test
    public void doesNotCutInsideExpressionTag() {
        String tag = "[whispers]";
        String text = "a".repeat(VoiceCallText.MAX_PIECE_CHARS - 10)
                + tag + "b".repeat(100);
        List<String> pieces = VoiceCallText.split(text);
        for (String piece : pieces) {
            long open = piece.chars().filter(c -> c == '[').count();
            long close = piece.chars().filter(c -> c == ']').count();
            assertEquals("tag must stay within one piece: " + piece, open, close);
        }
        assertEquals(text, String.join("", pieces));
        assertTrue(pieces.stream().anyMatch(piece -> piece.contains(tag)));
    }

    @Test
    public void doesNotSplitSurrogatePair() {
        String emoji = "\uD83D\uDE00";
        String text = "a".repeat(VoiceCallText.MAX_PIECE_CHARS - 1) + emoji + "tail";
        List<String> pieces = VoiceCallText.split(text);
        for (String piece : pieces) {
            for (int i = 0; i < piece.length(); i++) {
                char c = piece.charAt(i);
                if (Character.isHighSurrogate(c)) {
                    assertTrue(i + 1 < piece.length());
                    assertTrue(Character.isLowSurrogate(piece.charAt(i + 1)));
                }
                if (Character.isLowSurrogate(c)) {
                    assertTrue(i > 0 && Character.isHighSurrogate(piece.charAt(i - 1)));
                }
            }
        }
        assertEquals(text, String.join("", pieces));
    }

    @Test
    public void rejectsBlankAndOversizedTextInsteadOfTruncating() {
        assertThrows(IllegalArgumentException.class, () -> VoiceCallText.split(null));
        assertThrows(IllegalArgumentException.class, () -> VoiceCallText.split("   "));
        assertThrows(IllegalArgumentException.class, () -> VoiceCallText.split(
                "x".repeat(VoiceCallText.MAX_TOTAL_CHARS + 1)));
    }
}
