package com.huhutalk.common.voice;

import java.util.ArrayList;
import java.util.List;

/** Bounded character offsets in the cleaned, actually spoken text (UTF-16). */
public final class VoiceCallCues {
    public static final int MAX_CUES = 64;
    private VoiceCallCues() {}
    public record Cue(VoiceExpression.Visual action, int start, int end) {
        public Cue {
            if (action == null || start < 0 || end < start || end > VoiceCallText.MAX_TOTAL_CHARS)
                throw new IllegalArgumentException("invalid cue");
        }
    }
    public record Parsed(String text, List<Cue> cues) {
        public Parsed { cues = List.copyOf(cues); }
    }
    private record Mark(VoiceExpression.Visual action, int offset) {}
    private static VoiceExpression.Visual action(String name) {
        return switch (name) {
            case "思考" -> VoiceExpression.Visual.THINKING;
            case "挥手" -> VoiceExpression.Visual.WAVE;
            case "点头" -> VoiceExpression.Visual.NOD;
            case "眯眼笑" -> VoiceExpression.Visual.SMILE2;
            default -> VoiceExpression.Visual.fromWire(name);
        };
    }
    private static boolean sentence(char c) { return "。！？!?；;…\n".indexOf(c) >= 0; }
    private static boolean clause(char c) { return sentence(c) || "，,、".indexOf(c) >= 0; }
    public static Parsed parse(String input) {
        if (input == null) input = "";
        StringBuilder text = new StringBuilder();
        List<Mark> marks = new ArrayList<>();
        for (int i = 0; i < input.length();) {
            char c = input.charAt(i);
            char close = c == '（' ? '）' : c == '(' ? ')' : 0;
            int end = close == 0 ? -1 : input.indexOf(close, i + 1);
            VoiceExpression.Visual found = end < 0 || end - i > 32 ? null : action(input.substring(i + 1, end));
            if (found != null) {
                if (marks.size() < MAX_CUES) marks.add(new Mark(found, text.length()));
                i = end + 1;
            } else { text.append(c); i++; }
        }
        String clean = text.toString();
        List<Cue> cues = new ArrayList<>();
        if (clean.length() > VoiceCallText.MAX_TOTAL_CHARS) return new Parsed(clean, cues);
        for (int i = 0; i < marks.size(); i++) {
            Mark mark = marks.get(i);
            int pos = mark.offset();
            if (mark.action().isGesture()) { cues.add(new Cue(mark.action(), pos, pos)); continue; }
            int sentenceStart = pos;
            while (sentenceStart > 0 && !sentence(clean.charAt(sentenceStart - 1))) sentenceStart--;
            boolean prefix = clean.substring(sentenceStart, pos).isBlank();
            int start, end;
            if (prefix) {
                start = pos; end = pos;
                while (end < clean.length() && !sentence(clean.charAt(end))) end++;
                if (end < clean.length()) end++;
                for (int j = i + 1; j < marks.size(); j++) {
                    Mark next = marks.get(j);
                    if (!next.action().isGesture() && next.offset() < end) {
                        int previous = next.offset();
                        while (previous > start && !clause(clean.charAt(previous - 1))) previous--;
                        end = Math.max(start, previous); break;
                    }
                }
            } else {
                end = pos; start = pos;
                while (start > sentenceStart && !clause(clean.charAt(start - 1))) start--;
            }
            cues.add(new Cue(mark.action(), start, end));
        }
        return new Parsed(clean, cues);
    }
    /** Keep the spoken words consistent with the archived video dialogue. */
    public static Parsed selectVideoReply(String chat, String tts) {
        Parsed canonical = parse(chat);
        Parsed spoken = parse(tts);
        String words = VoiceExpression.stripQwenTags(canonical.text()).strip();
        if (!words.isEmpty() && !words.equals(VoiceExpression.stripQwenTags(spoken.text()).strip())) {
            return canonical;
        }
        return select(chat, tts);
    }

    public static Parsed select(String chat, String tts) {
        Parsed c = parse(chat), t = parse(tts);
        if (!t.cues().isEmpty() || c.cues().isEmpty()
                || t.text().length() > VoiceCallText.MAX_TOTAL_CHARS) return t;
        String cPlain = VoiceExpression.stripQwenTags(c.text());
        if (!cPlain.equals(VoiceExpression.stripQwenTags(t.text()))) return t;
        List<Cue> mapped = new ArrayList<>();
        for (Cue cue : c.cues()) {
            int start = VoiceExpression.stripQwenTags(c.text().substring(0, cue.start())).length();
            int end = VoiceExpression.stripQwenTags(c.text().substring(0, cue.end())).length();
            mapped.add(new Cue(cue.action(), ttsOffset(t.text(), start), ttsOffset(t.text(), end)));
        }
        return new Parsed(t.text(), mapped);
    }
    private static int ttsOffset(String text, int plainOffset) {
        int i = 0, plain = 0;
        while (i < text.length()) {
            if (text.charAt(i) == '[') {
                int end = text.indexOf(']', i + 1);
                if (end >= 0 && VoiceExpression.stripQwenTags(text.substring(i, end + 1)).isEmpty()) {
                    i = end + 1;
                    continue;
                }
            }
            if (plain == plainOffset) break;
            i++; plain++;
        }
        return i;
    }
    /** Merge the whole-turn tool expression into the same timeline as inline cues. */
    public static Parsed mergeExpression(Parsed parsed, VoiceExpression.Visual expression) {
        if (expression == null || parsed.cues().isEmpty()
                || parsed.cues().stream().anyMatch(c -> c.action() == expression)
                || parsed.cues().size() >= MAX_CUES || parsed.text().length() > VoiceCallText.MAX_TOTAL_CHARS) return parsed;
        List<Cue> cues = new ArrayList<>(parsed.cues());
        cues.add(new Cue(expression, 0, expression.isGesture() ? 0 : parsed.text().length()));
        return new Parsed(parsed.text(), cues);
    }
    /** Detect only explicit affirmative first-person ongoing wave claims in declarative clauses. */
    public static boolean unsupportedWaveClaim(String text, boolean video, Parsed parsed, VoiceExpression.Visual expression) {
        if (!video || expression == VoiceExpression.Visual.WAVE
                || parsed.cues().stream().anyMatch(c -> c.action() == VoiceExpression.Visual.WAVE)) return false;
        String plain = VoiceExpression.stripQwenTags(parse(text).text());
        for (String clause : plain.split("[。！!；;，,\\n]")) {
            if (clause.indexOf('?') >= 0 || clause.indexOf('？') >= 0
                    || clause.contains("吗") || clause.contains("是否")
                    || clause.contains("\"") || clause.contains("“") || clause.contains("”")
                    || clause.matches("(?is).*\\b(?:are|is|was|were|do|does|did|could|would|can)\\s+.*")) continue;
            if (clause.matches("(?is).*\\b(?:i am|i'm|i’m)\\s+(?:currently\\s+|now\\s+)?waving\\b.*")
                    || clause.matches(".*我(?:现在|正|正在|这会儿)(?:正|在)?(?:向你|对你|朝你)?挥(?:着)?手.*")) return true;
        }
        return false;
    }
    /** Coordinates for the optional cue packet; synthesis and splitting retain the original text. */
    public record Weighted(int length, List<Cue> cues) {}
    public static Weighted weight(String text, List<Cue> cues) {
        int[] offsets = new int[text.length() + 1];
        int weight = 0;
        for (int i = 0; i < text.length();) {
            String tag = null;
            if (text.charAt(i) == '[') {
                int end = text.indexOf(']', i + 1);
                if (end >= 0) {
                    String candidate = text.substring(i, end + 1);
                    if (VoiceExpression.CONTROL_TAGS.contains(candidate)
                            || VoiceExpression.NONVERBAL_TAGS.contains(candidate)
                            || VoiceExpression.stripDisabledTags(candidate).isEmpty()) tag = candidate;
                }
            }
            if (tag == null) {
                offsets[++i] = ++weight;
            } else {
                int start = i, tagWeight = VoiceExpression.NONVERBAL_TAGS.contains(tag) ? 2 : 0;
                for (int j = 1; j <= tag.length(); j++)
                    offsets[start + j] = weight + tagWeight * j / tag.length();
                i += tag.length(); weight += tagWeight;
            }
        }
        List<Cue> mapped = new ArrayList<>();
        for (Cue cue : cues) mapped.add(new Cue(cue.action(), offsets[cue.start()], offsets[cue.end()]));
        return new Weighted(weight, List.copyOf(mapped));
    }
    public static List<List<Cue>> project(Parsed parsed, List<String> pieces) {
        List<List<Cue>> result = new ArrayList<>();
        int cursor = 0;
        for (int part = 0; part < pieces.size(); part++) {
            String piece = pieces.get(part);
            int start = parsed.text().indexOf(piece, cursor);
            if (start < 0) throw new IllegalArgumentException("piece is not from text");
            int end = start + piece.length();
            List<Cue> projected = new ArrayList<>();
            for (Cue cue : parsed.cues()) {
                if (cue.start() == cue.end()) {
                    if (cue.start() >= cursor && (cue.start() < end || (part == pieces.size() - 1 && cue.start() <= parsed.text().length()))) {
                        int offset = Math.max(0, Math.min(piece.length(), cue.start() - start));
                        projected.add(new Cue(cue.action(), offset, offset));
                    }
                } else if (cue.start() < end && cue.end() > start) {
                    projected.add(new Cue(cue.action(), Math.max(cue.start(), start) - start, Math.min(cue.end(), end) - start));
                }
            }
            result.add(List.copyOf(projected)); cursor = end;
        }
        return List.copyOf(result);
    }
}
