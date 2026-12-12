package com.huhutalk.core.space;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.huhutalk.common.space.SpaceModels;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

record SpaceInteractionDecision(String text, UUID replyTo, String nextMaid) {
    static Optional<SpaceInteractionDecision> decode(String raw, Set<UUID> visibleComments, Set<String> candidates) {
        if (raw == null) return Optional.empty();
        if ("SKIP".equalsIgnoreCase(raw.strip())) {
            return Optional.of(new SpaceInteractionDecision(null, null, null));
        }
        try {
            var parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) return Optional.empty();
            var data = parsed.getAsJsonObject();
            String action = string(data.get("action"));
            if (action == null) return Optional.empty();
            String next = string(data.get("nextMaid"));
            if (next != null && !candidates.contains(next)) next = null;
            return switch (action) {
                case "end" -> Optional.of(new SpaceInteractionDecision(null, null, null));
                case "pass" -> Optional.of(new SpaceInteractionDecision(null, null, next));
                case "comment", "reply" -> {
                    String text = string(data.get("text"));
                    if (text == null) yield Optional.empty();
                    text = text.strip();
                    if (text.isEmpty() || text.length() > SpaceModels.MAX_TEXT_LENGTH) yield Optional.empty();
                    UUID replyTo = null;
                    if ("reply".equals(action)) {
                        String reference = string(data.get("replyTo"));
                        if (reference == null) yield Optional.empty();
                        replyTo = UUID.fromString(reference);
                        if (!replyTo.toString().equalsIgnoreCase(reference) || !visibleComments.contains(replyTo)) {
                            yield Optional.empty();
                        }
                    }
                    yield Optional.of(new SpaceInteractionDecision(text, replyTo, next));
                }
                default -> Optional.empty();
            };
        } catch (JsonParseException | IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    static Optional<SpaceInteractionDecision> decode(String raw, UUID trigger, Set<UUID> visibleComments,
                                                     Set<String> candidates) {
        if (raw == null) return Optional.empty();
        String body = raw.strip();
        if ("SKIP".equalsIgnoreCase(body) || body.startsWith("{")) {
            return decode(body, visibleComments, candidates);
        }
        if (body.isEmpty() || body.startsWith("```") || body.length() > SpaceModels.MAX_TEXT_LENGTH
                || trigger != null && !visibleComments.contains(trigger)) return Optional.empty();
        return Optional.of(new SpaceInteractionDecision(body, trigger, null));
    }

    private static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }
}
