package com.huhutalk.common.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;
import static com.huhutalk.common.chat.ChatReplyUnits.*;

/** Presentation only. Never call tools or request another completion. */
public record PrivateReply(String text, List<Unit> units) {
    private static final Pattern ENVELOPE = Pattern.compile("^\\{\\s*\"(?:messages|text)\"\\s*:");
    private static final Pattern INTERNAL = Pattern.compile("(?i)```|[{}]|</?(?:think|tool|reasoning)|^\\[|^\"(?:messages|id|type)\"\\s*:");

    public static String history(String raw) {
        if (raw == null || !(raw.stripLeading().startsWith("{") || raw.stripLeading().startsWith("```"))) return raw;
        return parse(raw, id -> null).text();
    }

    public static PrivateReply parse(String raw, Function<String,String> allowed) {
        String value = raw.strip();
        boolean fenced = value.startsWith("```");
        if (fenced) value = value.substring(3).stripLeading().replaceFirst("(?i)^json\\s*", "");
        if (!value.startsWith("{")) return new PrivateReply(raw, List.of());
        int end = objectEnd(value);
        var obj = end < 0 ? null : object(value.substring(0, end));
        if (obj == null || !(obj.has("messages") || obj.has("text")))
            return new PrivateReply(ENVELOPE.matcher(value).find() ? "…" : raw, List.of());
        var parts = new ArrayList<>(decode(obj.get("messages"), PRIVATE_TEXT_LIMIT, allowed));
        String tail = value.substring(end).strip();
        String extra = fenced && tail.startsWith("```") ? tail.substring(3).strip() : tail;
        String old = string(obj,"text");
        if (parts.isEmpty() && old != null && !old.isBlank() && old.length() <= PRIVATE_TEXT_LIMIT) {
            if (extra.isEmpty()) return new PrivateReply(old, List.of());
            parts.add(Unit.text(old));
        }
        String body = transcript(parts);
        if (!extra.isEmpty() && !INTERNAL.matcher(extra).find() && parts.size() < MAX_UNITS
                && body.length() + extra.length() + 1 <= PRIVATE_TEXT_LIMIT
                && !extra.equals(body) && parts.stream().noneMatch(u -> u.isText() && u.value().strip().equals(extra)))
            parts.add(Unit.text(extra));
        String text = transcript(parts);
        return new PrivateReply(text.isBlank() ? (parts.isEmpty() ? "…" : "[Sticker]") : text, List.copyOf(parts));
    }

    // Braces in escaped JSON strings are data.
    private static int objectEnd(String s) {
        int depth = 0;
        boolean quoted = false;
        for (int i=0; i<s.length(); i++) {
            char c = s.charAt(i);
            if (quoted && c == '\\') i++;
            else if (c == '"') quoted = !quoted;
            else if (!quoted && c == '{' && ++depth > 32) return -1;
            else if (!quoted && c == '}' && --depth == 0) return i+1;
        }
        return -1;
    }
}
