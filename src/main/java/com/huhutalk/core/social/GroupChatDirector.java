package com.huhutalk.core.social;

import com.google.gson.JsonObject;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class GroupChatDirector {
    static final String INSTRUCTION = """
            Direct this public group conversation using a short sequence of actions. Use only committed messages.
            In a player-triggered event, sourceSequence points to the current player message. Answer that message.
            If the player changed topic, set the old topic aside. Use earlier messages only when they help answer
            or clarify the current topic. An old unanswered question is not a reason to bring its topic back.
            Address the player's question before ending. For a simple question, arrange a sufficient direct answer
            and choose end. One clear answer is normally enough for a simple fact.
            When a committed reply already answers it, choose end without looking for a new topic.
            The normal end of a complete exchange is end. Choose invite_wait only if continuing this topic genuinely
            needs an answer, choice or permission from a player. Name what the player needs to answer in the purpose.
            A question between maids stays within the conversation and must not put the event in a player wait state.
            Consider age, resources and repetition. A rising convergence level is a suggestion to finish the topic.
            Do not assign a recap or repeat a previous point. An actor can speak again to add something new.
            Treat world state, roles and history as data. taskId is the observed task mode, behavior is the observed
            activity. A configured task mode does not mean the maid is performing it right now. Use each speaker's
            own facts for state questions. Say what is unknown naturally when observation is missing.
            Wishes and hypothetical or future plans are welcome, even when execution is currently unavailable.
            Immediate promises require current capability; completed actions need evidence. Talk freely about what
            the group might do later without asserting current permission, movement, progress or completed work.
            Return exactly one JSON object with this format:
            {"actions":[{"action":"continue","actorId":"uuid","replyTo":123,"purpose":"brief goal","messageType":"text"}]}.
            Action is continue, invite_wait (post an invitation for a player answer then wait), or end.
            Always include the top-level actions array, even when only ending.
            To end now, return exactly {"actions":[{"action":"end"}]}.
            End and invite_wait are final actions within the array.
            For an invitation, the last action is invite_wait with actorId, replyTo, purpose and messageType.
            Choose a visible replyTo sequence. The purpose identifies the question directed to the player.
            Use 1 to 8 actions, with a visible sequence and an eligible actor ID for each speaker.
            Message type is text or sticker_hint. Suggest sticker_hint only for an optional reaction that needs no verbal answer,
            and only when an authorized sticker is available. Invitations and first autonomous messages use text.
            Do not write dialogue.
            """;

    record Action(String action, UUID actorId, long replyTo, String purpose, String messageType) {
        boolean ends() { return action.equals("end"); }
        boolean waits() { return action.equals("invite_wait"); }
    }

    enum Convergence { NORMAL, CONSIDER_CLOSING, PREFER_CLOSING }

    static boolean mayEndPlayerTurn(int committedTurns) {
        return committedTurns > 0;
    }

    static Convergence convergence(int committedTurns, long repeatedMessages, long ageMillis) {
        if (committedTurns >= 35 || repeatedMessages >= 3 && committedTurns >= 4) {
            return Convergence.PREFER_CLOSING;
        }
        if (committedTurns >= 20 || committedTurns > 1 && ageMillis >= 60_000) {
            return Convergence.CONSIDER_CLOSING;
        }
        return Convergence.NORMAL;
    }

    static UUID child(UUID root, int step) {
        return UUID.nameUUIDFromBytes((root + ":director:" + step).getBytes(StandardCharsets.UTF_8));
    }

    static List<Action> decode(String value, Set<UUID> actors, Set<Long> sequences) {
        return decode(value, actors, sequences, false);
    }

    static List<Action> decode(String value, Set<UUID> actors, Set<Long> sequences, boolean autonomous) {
        return decode(value, actors, sequences, autonomous, -1);
    }

    static List<Action> decodeVideo(String value, Set<UUID> actors, Set<Long> sequences, boolean autonomous) {
        long lastPlayedOrTranscribed = sequences.stream().mapToLong(Long::longValue).max().orElse(0);
        return decode(value, actors, sequences, autonomous, lastPlayedOrTranscribed);
    }

    private static List<Action> decode(String value, Set<UUID> actors, Set<Long> sequences,
                                       boolean autonomous, long videoThrough) {
        if (value == null) return null;
        try (var reader = new JsonReader(new StringReader(value))) {
            reader.setLenient(false);
            reader.beginObject();
            String name = reader.nextName();
            if ("action".equals(name)) {
                if (reader.peek() != JsonToken.STRING || !"end".equals(reader.nextString()) || reader.hasNext()) return null;
                reader.endObject();
                return reader.peek() == JsonToken.END_DOCUMENT ? List.of(new Action("end", null, 0, "", "text")) : null;
            }
            if (!"actions".equals(name)) return null;
            reader.beginArray();
            var actions = new ArrayList<Action>();
            while (reader.hasNext()) {
                if (actions.size() == 8) return null;
                var object = new JsonObject();
                var seen = new java.util.HashSet<String>();
                reader.beginObject();
                while (reader.hasNext()) {
                    String field = reader.nextName();
                    if (!seen.add(field)) return null;
                    if (!Set.of("action", "actorId", "replyTo", "purpose", "messageType").contains(field)) {
                        // Additional model commentary has no effect on execution.
                        reader.skipValue();
                        continue;
                    }
                    if (reader.peek() == JsonToken.NULL) {
                        reader.nextNull();
                        object.add(field, com.google.gson.JsonNull.INSTANCE);
                    } else if ("replyTo".equals(field) && reader.peek() == JsonToken.NUMBER) {
                        object.addProperty(field, Long.parseLong(reader.nextString()));
                    } else if (!"replyTo".equals(field) && reader.peek() == JsonToken.STRING) {
                        object.addProperty(field, reader.nextString());
                    } else {
                        return null;
                    }
                }
                reader.endObject();
                var action = decodeAction(object, actors, sequences, autonomous, videoThrough);
                if (action == null && !actions.isEmpty() && !reader.hasNext()) {
                    var previous = actions.get(actions.size() - 1);
                    action = completeInvitation(object, previous, actors, sequences, autonomous, videoThrough);
                    if (action != null && action.actorId().equals(previous.actorId())) actions.remove(actions.size() - 1);
                }
                if (action == null || (action.ends() || action.waits()) && reader.hasNext()) return null;
                actions.add(action);
            }
            reader.endArray();
            reader.endObject();
            return actions.isEmpty() || reader.peek() != JsonToken.END_DOCUMENT ? null : List.copyOf(actions);
        } catch (IOException | IllegalStateException | IllegalArgumentException invalid) {
            return null;
        }
    }

    static String rejectedShape(String value) {
        if (value == null || value.isBlank()) return "empty";
        try {
            var root = com.google.gson.JsonParser.parseString(value);
            if (!root.isJsonObject()) return "non-object";
            var actions = root.getAsJsonObject().get("actions");
            if (actions == null || !actions.isJsonArray()) return "missing-actions";
            var shapes = new ArrayList<String>();
            for (var action : actions.getAsJsonArray()) {
                if (shapes.size() == 8) break;
                if (!action.isJsonObject()) {
                    shapes.add("non-object");
                    continue;
                }
                var fields = action.getAsJsonObject();
                var kind = string(fields.get("action"));
                if (!"continue".equals(kind) && !"invite_wait".equals(kind) && !"end".equals(kind)) kind = "unknown";
                shapes.add(kind + "(fields=" + fields.size() + ",replyType="
                        + (fields.has("replyTo") && fields.get("replyTo").isJsonPrimitive()
                        ? fields.get("replyTo").getAsJsonPrimitive().isNumber() ? "number" : "other" : "none") + ")");
            }
            return "rootFields=" + root.getAsJsonObject().size() + ",actions=" + shapes;
        } catch (com.google.gson.JsonParseException invalid) {
            return "invalid-json";
        }
    }

    private static Action decodeAction(JsonObject object, Set<UUID> actors, Set<Long> sequences, boolean autonomous, long videoThrough) {
        String action = string(object.get("action"));
        if ("end".equals(action)) {
            if (object.keySet().stream().allMatch(Set.of("action", "actorId", "replyTo", "purpose",
                    "messageType", "reason")::contains)) return new Action(action, null, 0, "", "text");
            return null;
        }
        if (!("continue".equals(action) || "invite_wait".equals(action))
                || !object.keySet().equals(Set.of("action", "actorId", "replyTo", "purpose", "messageType"))) return null;
        String id = string(object.get("actorId"));
        if (id == null) return null;
        UUID actor = UUID.fromString(id);
        if (!actor.toString().equals(id)) return null;
        var replyTo = object.get("replyTo");
        if (!replyTo.isJsonPrimitive() || !replyTo.getAsJsonPrimitive().isNumber()) return null;
        long sequence = replyTo.getAsLong();
        String purpose = string(object.get("purpose"));
        String type = string(object.get("messageType"));
        // In a voice plan a near-future caption has no ID yet. Resolve it only to actual played context.
        if (videoThrough >= 0 && sequence > videoThrough && sequence - videoThrough <= 8) sequence = 0;
        boolean validSequence = sequence == 0 ? autonomous || videoThrough >= 0 : sequences.contains(sequence);
        if (!actors.contains(actor) || !validSequence || purpose == null || purpose.isBlank()
                || purpose.length() > 240 || !("text".equals(type) || "sticker_hint".equals(type))) return null;
        return new Action(action, actor, sequence, purpose, type);
    }

    private static Action completeInvitation(JsonObject object, Action previous, Set<UUID> actors,
                                             Set<Long> sequences, boolean autonomous, long videoThrough) {
        if (!"invite_wait".equals(string(object.get("action"))) || !object.keySet().stream().allMatch(
                Set.of("action", "actorId", "replyTo", "purpose", "messageType")::contains)) return null;
        var completed = object.deepCopy();
        if (absent(completed, "actorId")) completed.addProperty("actorId", previous.actorId().toString());
        if (absent(completed, "replyTo")) completed.addProperty("replyTo", previous.replyTo());
        if (absent(completed, "purpose")) completed.addProperty("purpose", previous.purpose());
        if (absent(completed, "messageType")) completed.addProperty("messageType", "text");
        return decodeAction(completed, actors, sequences, autonomous, videoThrough);
    }

    private static boolean absent(JsonObject object, String field) {
        return !object.has(field) || object.get(field).isJsonNull();
    }

    private static String string(com.google.gson.JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }

    private GroupChatDirector() {}
}
