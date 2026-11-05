package com.huhutalk.common.voice;

import java.util.ArrayList;
import java.util.List;

/**
 * 语音通话文本的纯 Java 分块工具。
 *
 * <p>每个合成块最多 {@value #MAX_PIECE_CHARS} 字符，整通回复最多
 * {@value #MAX_TOTAL_CHARS} 字符 / {@value #MAX_PIECES} 块。优先在句末标点处切分，
 * 其次逗号/空白，最后才在不切断官方 {@code [tag]} 与 surrogate pair 的安全边界切分。
 * 放不下时抛出固定 {@link IllegalArgumentException}，绝不静默截尾或切坏标签。</p>
 */
public final class VoiceCallText {

    public static final int MAX_PIECE_CHARS = 450;
    public static final int MAX_TOTAL_CHARS = 5000;
    public static final int MAX_PIECES = 12;

    private static final String SENTENCE_END = "。！？!?；;…\n";
    private static final String SOFT_BREAK = "，,、. ";

    private VoiceCallText() {
    }

    /**
     * 把一段待朗读文本切成有界块。返回不可变列表，至少一块；每块已 trim 且非空。
     *
     * @throws IllegalArgumentException 文本为空、超过总上限、块数超过上限或标签本身
     *                                  过长导致无法在不破坏标签的前提下切分
     */
    public static List<String> split(String text) {
        if (text == null || text.isBlank()) {
            throw invalid("voice call text must not be blank");
        }
        if (text.length() > MAX_TOTAL_CHARS) {
            throw invalid("voice call text exceeds " + MAX_TOTAL_CHARS + " characters");
        }
        List<String> pieces = new ArrayList<>();
        int start = 0;
        int length = text.length();
        while (start < length) {
            while (start < length && Character.isWhitespace(text.charAt(start))) {
                start++;
            }
            if (start >= length) {
                break;
            }
            if (pieces.size() >= MAX_PIECES) {
                throw invalid("voice call text needs more than " + MAX_PIECES + " pieces");
            }
            int remaining = length - start;
            if (remaining <= MAX_PIECE_CHARS) {
                pieces.add(text.substring(start).trim());
                break;
            }
            int cut = chooseCut(text, start, start + MAX_PIECE_CHARS);
            if (cut <= start) {
                throw invalid("voice call text cannot be split without breaking a tag");
            }
            String piece = text.substring(start, cut).trim();
            if (!piece.isEmpty()) {
                pieces.add(piece);
            }
            start = cut;
        }
        if (pieces.isEmpty()) {
            throw invalid("voice call text has no speakable content");
        }
        if (pieces.size() > MAX_PIECES) {
            throw invalid("voice call text needs more than " + MAX_PIECES + " pieces");
        }
        return List.copyOf(pieces);
    }

    /** 选择不跨越 {@code [tag]} 或 surrogate pair 的切分点；优先标点，其次空白。 */
    private static int chooseCut(String text, int start, int hardEnd) {
        int bestSentence = -1;
        int bestSoft = -1;
        int bestSafe = -1;
        boolean inTag = false;
        for (int index = start; index < hardEnd; index++) {
            char current = text.charAt(index);
            if (current == '[') {
                inTag = true;
            } else if (current == ']' && inTag) {
                inTag = false;
            }
            int boundary = index + 1;
            if (inTag || isSurrogateBoundary(text, boundary)) {
                continue;
            }
            bestSafe = boundary;
            char character = text.charAt(index);
            if (SENTENCE_END.indexOf(character) >= 0) {
                bestSentence = boundary;
            } else if (SOFT_BREAK.indexOf(character) >= 0) {
                bestSoft = boundary;
            }
        }
        if (bestSentence >= 0) {
            return bestSentence;
        }
        if (bestSoft >= 0) {
            return bestSoft;
        }
        return bestSafe;
    }

    private static boolean isSurrogateBoundary(String text, int boundary) {
        if (boundary <= 0 || boundary >= text.length()) {
            return false;
        }
        return Character.isHighSurrogate(text.charAt(boundary - 1))
                && Character.isLowSurrogate(text.charAt(boundary));
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
}
