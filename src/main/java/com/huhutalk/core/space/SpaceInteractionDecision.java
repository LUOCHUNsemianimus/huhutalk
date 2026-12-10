package com.huhutalk.core.space;

import com.google.gson.JsonParser;
import com.huhutalk.common.space.SpaceModels;
import java.util.Set;
import java.util.UUID;

record SpaceInteractionDecision(String text, UUID replyTo, String nextMaid) {
    static SpaceInteractionDecision decode(String raw, UUID trigger, Set<UUID> visibleComments, Set<String> actors) {
        String body = raw.strip();
        if ("SKIP".equalsIgnoreCase(body)) return new SpaceInteractionDecision(null, null, null);
        // Older custom model sites may still return plain text for the selected actor.
        if (!body.startsWith("{")) {
            return body.isBlank() || body.startsWith("```") ? null : new SpaceInteractionDecision(body, trigger, null);
        }
        try {
            var data = JsonParser.parseString(body).getAsJsonObject();
            String action = data.get("action").getAsString();
            if ("end".equals(action)) return new SpaceInteractionDecision(null, null, null);
            String next = data.has("nextMaid") && !data.get("nextMaid").isJsonNull() ? data.get("nextMaid").getAsString() : null;
            if (next != null && !actors.contains(next)) next = null;
            if ("pass".equals(action)) return new SpaceInteractionDecision(null, null, next);
            if (!"comment".equals(action) && !"reply".equals(action)) return null;
            String text = data.get("text").getAsString().strip();
            if (text.isBlank() || text.length() > SpaceModels.MAX_TEXT_LENGTH) return null;
            UUID reply = null;
            if ("reply".equals(action)) {
                reply = UUID.fromString(data.get("replyTo").getAsString());
                if (!visibleComments.contains(reply)) return null;
            }
            return new SpaceInteractionDecision(text, reply, next);
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException | com.google.gson.JsonParseException invalid) {
            return null;
        }
    }
}
