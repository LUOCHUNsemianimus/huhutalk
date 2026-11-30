package com.huhutalk.core.social;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;

import java.io.IOException;
import java.io.StringReader;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class GroupChatSelection {
    static final String END = "<END>";
    static final String PICNIC = "picnic";
    private static final Pattern TOKENS = Pattern.compile("\\p{IsHan}{2,}|[\\p{L}\\p{N}]{3,}", Pattern.UNICODE_CHARACTER_CLASS);

    private GroupChatSelection() {}

    record Reply(String text, boolean picnic) {}

    static Set<Actor> addressedMaids(Set<Actor> targets) {
        return targets.stream().filter(target -> target.kind() == Kind.MAID).collect(Collectors.toUnmodifiableSet());
    }

    static Reply structuredReply(String raw) {
        if (raw == null || raw.length() > 6 * GroupChat.MAX_TEXT + 128) return null;
        String choice = null;
        String message = null;
        try (var json = new JsonReader(new StringReader(raw))) {
            json.beginObject();
            while (json.hasNext()) {
                String field = json.nextName();
                if (json.peek() != JsonToken.STRING) return null;
                if ("choice".equals(field) && choice == null) choice = json.nextString();
                else if ("message".equals(field) && message == null) message = json.nextString();
                else return null;
            }
            json.endObject();
            if (json.peek() != JsonToken.END_DOCUMENT || choice == null || message == null) return null;
        } catch (IOException | IllegalStateException invalid) {
            return null;
        }
        if ("silent".equals(choice)) return message.isEmpty() ? new Reply(END, false) : null;
        if (message.isBlank() || message.length() > GroupChat.MAX_TEXT || END.equals(message.strip())) return null;
        return switch (choice) {
            case "chat" -> new Reply(message, false);
            case "propose_picnic" -> new Reply(message, true);
            default -> null;
        };
    }

    static Reply reply(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 6 * GroupChat.MAX_TEXT + 128) return null;
        if (!raw.stripLeading().startsWith("{")) {
            return raw.length() <= GroupChat.MAX_TEXT ? new Reply(raw, false) : null;
        }
        try {
            var value = JsonParser.parseString(raw);
            if (!value.isJsonObject()) return null;
            var object = value.getAsJsonObject();
            if (object.size() != 2 || !PICNIC.equals(string(object.get("proposal")))) return null;
            String text = string(object.get("message"));
            if (text == null || text.isBlank() || text.length() > GroupChat.MAX_TEXT
                    || END.equals(text.strip()) || text.stripLeading().startsWith("{")) return null;
            return new Reply(text, true);
        } catch (JsonParseException invalid) {
            return null;
        }
    }

    private static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }

    static boolean mentioned(String text, String name) {
        String suffix = name.codePoints().allMatch(codePoint -> codePoint < 128) ? "(?![\\p{L}\\p{N}_])" : "";
        return Pattern.compile("(?<![a-zA-Z0-9_.])[@＠]" + Pattern.quote(name) + suffix,
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text).find();
    }

    static int topicOverlap(String text, String role) {
        Set<String> shared = tokens(text);
        shared.retainAll(tokens(role));
        return Math.min(8, shared.size());
    }

    private static Set<String> tokens(String text) {
        var tokens = new HashSet<String>();
        var matches = TOKENS.matcher(text.toLowerCase(Locale.ROOT));
        while (matches.find()) {
            String word = matches.group();
            if (word.codePoints().allMatch(codePoint -> Character.UnicodeScript.of(codePoint)
                    == Character.UnicodeScript.HAN)) {
                int[] han = word.codePoints().toArray();
                for (int i = 0; i + 1 < han.length; i++) tokens.add(new String(han, i, 2));
            } else {
                tokens.add(word);
            }
        }
        return tokens;
    }
}
