package com.huhutalk.common.chat;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Ordered presentation units from one text-chat model turn. */
public final class ChatReplyUnits {
    public static final int MAX_UNITS = 24;
    public static final int PRIVATE_TEXT_LIMIT = 16_384;

    public enum Kind { TEXT, STICKER }

    public record Unit(Kind kind, String value) {
        public static Unit text(String text) {
            return new Unit(Kind.TEXT, text);
        }

        public static Unit sticker(String reference) {
            return new Unit(Kind.STICKER, reference);
        }

        public boolean isText() {
            return kind == Kind.TEXT;
        }
    }

    private ChatReplyUnits() {}

    public static final String FORMAT = """
            Use an ordered messages array, for example {"messages":[{"type":"text","text":"嗯？……我在！"}]}.
            Each text entry is one chat bubble. Keep punctuation within a bubble.
            Use separate entries only for a natural change of beat. When stickers are available,
            {"type":"sticker","id":"an offered ID"} may appear anywhere, including on its own.
            Never put a sticker instruction or ID in the conversation text.
            """;

    public static List<Unit> decode(JsonElement messages, int textLimit, Function<String, String> authorizedSticker) {
        if (messages == null || !messages.isJsonArray()) return List.of();
        var array = messages.getAsJsonArray();
        if (array.isEmpty() || array.size() > MAX_UNITS) return List.of();
        List<Unit> units = new ArrayList<>(array.size());
        int characters = 0;
        for (var item : array) {
            if (!item.isJsonObject()) return List.of();
            JsonObject object = item.getAsJsonObject();
            String type = string(object, "type");
            if ("text".equals(type)) {
                String text = string(object, "text");
                if (text == null || text.isBlank()) return List.of();
                characters += text.length();
                if (characters > textLimit) return List.of();
                units.add(Unit.text(text));
            } else if ("sticker".equals(type)) {
                String id = string(object, "id");
                String sticker = id == null ? null : authorizedSticker.apply(id);
                if (sticker != null) units.add(Unit.sticker(sticker));
            } else {
                return List.of();
            }
        }
        return List.copyOf(units);
    }

    public static JsonObject object(String raw) {
        String clean = raw.strip();
        if (clean.startsWith("```") && clean.endsWith("```")) {
            int line = clean.indexOf('\n');
            if (line >= 0 && line + 1 < clean.length() - 3) {
                clean = clean.substring(line + 1, clean.length() - 3);
            }
        }
        try {
            var parsed = JsonParser.parseString(clean);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (JsonParseException invalid) {
            return null;
        }
    }

    public static String string(JsonObject object, String key) {
        var member = object.get(key);
        return member != null && member.isJsonPrimitive() && member.getAsJsonPrimitive().isString()
                ? member.getAsString() : null;
    }

    public static List<Unit> legacy(String text, String emote) {
        List<Unit> units = new ArrayList<>(2);
        if (text != null && !text.isBlank()) units.add(Unit.text(text));
        if (emote != null && !emote.isBlank()) units.add(Unit.sticker(emote));
        return List.copyOf(units);
    }

    public static boolean matchesStickerReply(List<Unit> units, String serverText) {
        if (units.isEmpty() || units.size() > MAX_UNITS) return false;
        boolean sticker = false;
        for (Unit unit : units) {
            if (unit.value() == null || unit.value().isBlank()) return false;
            if (!unit.isText()) {
                if (!unit.value().matches("touhou_little_maid:textures/chat_bubble/maid_emoji/emoji_[0-9]{2}\\.png")) return false;
                sticker = true;
            }
        }
        if (!sticker) return false;
        String expected = transcript(units);
        return (expected.isBlank() ? "[Sticker]" : expected).equals(serverText);
    }

    public static String transcript(List<Unit> units) {
        return units.stream().filter(Unit::isText).map(Unit::value).collect(Collectors.joining("\n"));
    }
}
