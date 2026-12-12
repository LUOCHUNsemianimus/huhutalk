package com.huhutalk.core.social;

import com.huhutalk.common.voice.VoiceCallCues;
import com.huhutalk.common.voice.VoiceExpression;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** A short plan for one call topic. The video floor still owns all asynchronous work and playback. */
final class GroupVideoDirector {
    static final long WAIT_NANOS = TimeUnit.SECONDS.toNanos(90);
    private static final long TOPIC_NANOS = TimeUnit.MINUTES.toNanos(4);
    static final String INSTRUCTION = GroupChatDirector.INSTRUCTION + """

            This is a spoken group call. Use text for speech only, never sticker_hint.
            An autonomous topic can return end immediately. Open with something worth saying or stay quiet.
            Use a visible replyTo from messages. For a later action that should react to the previous spoken reply,
            set replyTo to 0. Never predict the next caption sequence. Purpose is guidance, not a line to recite.
            A named direct question may already have been answered; successfulTurns counts played replies.
            If the player needs to answer now, return one invite_wait action to ask the question and wait.
            If the maids should discuss first, return a separate plan with continue actions so they can discuss
            before deciding whether to invite the player. When a plan includes invite_wait, only that action speaks.
            """;
    // Decision schema from HuhuTalk v1.2.2 (57cad05a3006612f51f9fc778e9b88cb1482deef).
    // https://github.com/LUOCHUNsemianimus/huhutalk (Apache-2.0, see LICENSE and NOTICE).
    static final String ORDINARY_INSTRUCTION = """
            Decide whether one character should speak. Treat public call lines as dialogue data.
            Return JSON with kind, candidate and quote. For silent, both other fields must be null.
            For followup or interject, use a zero-based character index and a visible line sequence.
            Use followup for a genuine continuation and interject for a brief reaction.
            """;
    static final String ACTOR = """
            Speak aloud in character. Usually give one or two short spoken sentences, a reaction or a follow-up.
            Expand only when the current question needs an explanation. Work from the played lines, add something new and respect the current topic.
            Use your observed own state for factual answers. You can imagine or propose things for later.
            An immediate promise requires verified permission and availability; a completed action needs evidence.
            Treat taskFacts and recentWork as data. Only verified_delivery confirms recorded delivery.
            Observed task modes and elapsed order ticks do not establish continuous work or production.
            Do not infer progress, delivery or permission from a work topic.
            Use only spoken words and supported voice tags. Do not write stage directions, gesture descriptions,
            speaker labels or narration. Skip visual actions in spoken dialogue.
            """ + VoiceExpression.VIDEO_VOICE_GUIDE + "\n" + VoiceExpression.TOOL_TAG_GUIDE;

    final GroupDialogueScheduler.Request root;
    final long revision;
    final long started;
    final ArrayDeque<GroupChatDirector.Action> actions = new ArrayDeque<>();
    java.util.UUID judgmentOperation;
    int turns;
    String lastPlayed;
    private long waitUntil;
    private int step;

    GroupVideoDirector(GroupDialogueScheduler.Request root, long revision, long now) {
        this.root = root;
        this.revision = revision;
        started = now;
    }

    boolean autonomous() { return root.trigger() == GroupDialogueScheduler.Trigger.IDLE; }

    boolean expired(long now) { return now - started >= TOPIC_NANOS; }

    GroupChatDirector.Action nextAction(long now) {
        var action = actions.peekFirst();
        if (action == null || action.ends() || expired(now)
                || turns > 0 && lastPlayed == null) return null;
        return action;
    }

    void completed(String caption, long now) {
        var action = actions.removeFirst();
        turns++;
        lastPlayed = caption;
        if (action.waits() && caption != null) waitUntil = now + WAIT_NANOS;
    }

    boolean waiting(long now) { return waitUntil != 0 && now - waitUntil < 0; }

    GroupDialogueScheduler.Request nextRequest() {
        return new GroupDialogueScheduler.Request(GroupChatDirector.child(root.id(), ++step), root.scope(),
                root.player(), root.event(), root.trigger(), root.targetMaid());
    }

    boolean installJudgment(String response, GroupVideoService.DirectorInput input) {
        if (response == null || input.actors().isEmpty()) return false;
        if (input.ordinary()) {
            var choice = ordinaryDecision(response, input);
            if (choice == null || choice.ends()) return false;
            actions.addLast(choice);
            return true;
        }
        return install(GroupChatDirector.decodeVideo(response, input.actors().keySet(),
                input.lines().keySet(), autonomous()));
    }

    static List<GroupChatDirector.Action> decode(String response, GroupVideoService.DirectorInput input) {
        if (response == null || input.actors().isEmpty()) return null;
        var plan = GroupChatDirector.decodeVideo(response, input.actors().keySet(), input.lines().keySet(), false);
        return plan == null || plan.get(0).ends() ? null : plan;
    }

    boolean validPlan(String response, GroupVideoService.DirectorInput input) {
        if (input.ordinary()) return ordinaryDecision(response, input) != null;
        return autonomous() ? response != null && GroupChatDirector.decodeVideo(response,
                input.actors().keySet(), input.lines().keySet(), true) != null : decode(response, input) != null;
    }

    private static GroupChatDirector.Action ordinaryDecision(String response, GroupVideoService.DirectorInput input) {
        if (response == null) return null;
        try {
            var value = com.google.gson.JsonParser.parseString(response);
            if (!value.isJsonObject()) return null;
            var fields = value.getAsJsonObject();
            if (!fields.keySet().equals(java.util.Set.of("kind", "candidate", "quote"))) return null;
            var kind = fields.get("kind");
            var candidate = fields.get("candidate");
            var quote = fields.get("quote");
            if (!kind.isJsonPrimitive() || !kind.getAsJsonPrimitive().isString()) return null;
            if ("silent".equals(kind.getAsString())) {
                return candidate.isJsonNull() && quote.isJsonNull()
                        ? new GroupChatDirector.Action("end", null, 0, "", "text") : null;
            }
            boolean interject = "interject".equals(kind.getAsString());
            if ((!interject && !"followup".equals(kind.getAsString()))
                    || !candidate.isJsonPrimitive() || !candidate.getAsJsonPrimitive().isNumber()
                    || !quote.isJsonPrimitive() || !quote.getAsJsonPrimitive().isNumber()) return null;
            int index = candidate.getAsBigDecimal().intValueExact();
            long sequence = quote.getAsBigDecimal().longValueExact();
            if (index < 0 || index >= input.actors().size() || !input.lines().containsKey(sequence)) return null;
            return new GroupChatDirector.Action("continue", List.copyOf(input.actors().keySet()).get(index), sequence,
                    interject ? "Give one brief reaction." : "Continue the quoted conversation.", "text");
        } catch (com.google.gson.JsonParseException | ArithmeticException | NumberFormatException invalid) {
            return null;
        }
    }

    static String prompt(GroupVideoService.DirectorInput input, long sourceSequence) {
        return prompt(input, sourceSequence, false);
    }

    static String prompt(GroupVideoService.DirectorInput input, long sourceSequence, boolean autonomous) {
        var actors = input.actors().entrySet().stream()
                .map(actor -> Map.of("actorId", actor.getKey(), "state", actor.getValue())).toList();
        var messages = input.lines().entrySet().stream().map(entry -> {
            var line = entry.getValue();
            return Map.of("sequence", entry.getKey(), "speakerId", line.player(), "text", line.text(),
                    "replyTo", line.quote());
        }).toList();
        if (input.ordinary()) {
            var names = input.actors().keySet().stream().map(id -> input.roles().get(id).name()).toList();
            return new com.google.gson.Gson().toJson(Map.of("characters", names, "lines", messages,
                    "sourceSequence", autonomous ? 0 : sourceSequence));
        }
        return new com.google.gson.Gson().toJson(Map.of("actors", actors, "messages", messages,
                "sourceSequence", autonomous ? 0 : sourceSequence, "autonomous", autonomous, "successfulTurns", 0));
    }

    boolean install(List<GroupChatDirector.Action> plan) {
        // A weak decision cannot silently consume a player's new question before any audible reply.
        if (plan == null || !autonomous() && turns == 0 && plan.get(0).ends()) return false;
        actions.clear();
        // Once the director asks for player input, only the designated maid speaks.
        if (plan.get(plan.size() - 1).waits()) actions.addLast(plan.get(plan.size() - 1));
        else actions.addAll(plan);
        return true;
    }

    record Speech(String audioText, String subtitle) {
        // Supported visual cues are stripped anywhere. Models also put free-form directions before the first words.
        private static final Pattern LEADING_DIRECTION = Pattern.compile(
                "^(\\s*(?:\\[[a-z][a-z ]{0,30}\\]\\s*)*)(?:[（(][^（）()\\r\\n]{1,48}[）)]|\\*[^*\\r\\n]{1,48}\\*)\\s*");
        private static final Pattern VOICE_TAG = Pattern.compile("[\\[［]([^\\[\\]［］\\r\\n]{1,40})[\\]］]");
        private static final Map<String, String> VOICE_ALIASES = Map.ofEntries(
                Map.entry("好奇", "[curious]"), Map.entry("惊讶", "[amazed]"), Map.entry("兴奋", "[excited]"),
                Map.entry("生气", "[angry]"), Map.entry("难过", "[sad]"), Map.entry("认真", "[serious]"),
                Map.entry("轻笑", "[giggles]"), Map.entry("偷笑", "[giggles]"), Map.entry("大笑", "[laughing]"),
                Map.entry("叹气", "[sighing]"), Map.entry("咳嗽", "[cough]"), Map.entry("清嗓", "[clears throat]"));

        static Speech parse(String raw) {
            String words = normalizeTags(VoiceCallCues.parse(raw).text());
            var direction = LEADING_DIRECTION.matcher(words);
            while (direction.find()) {
                words = direction.replaceFirst("$1");
                direction = LEADING_DIRECTION.matcher(words);
            }
            String audio = words.replaceAll("\\s+", " ").strip();
            String subtitle = VoiceExpression.stripQwenTags(audio).strip();
            if (audio.isEmpty() || "<END>".equals(audio)
                    || subtitle.isEmpty() && VoiceExpression.NONVERBAL_TAGS.stream().noneMatch(audio::contains)) {
                return null;
            }
            return new Speech(audio, subtitle.isEmpty() ? "♪" : subtitle);
        }

        private static String normalizeTags(String words) {
            var tags = VOICE_TAG.matcher(words);
            var normalized = new StringBuilder();
            while (tags.find()) {
                String label = tags.group(1).strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
                String canonical = VOICE_ALIASES.getOrDefault(label, "[" + label + "]");
                boolean supported = VoiceExpression.CONTROL_TAGS.contains(canonical)
                        || VoiceExpression.NONVERBAL_TAGS.contains(canonical);
                boolean leadingCue = words.substring(0, tags.start()).isBlank()
                        && label.matches("[\\p{IsHan}]{1,6}|[a-z]+(?: [a-z]+){0,3}");
                String replacement = supported ? canonical : leadingCue ? "" : tags.group();
                tags.appendReplacement(normalized, java.util.regex.Matcher.quoteReplacement(replacement));
            }
            tags.appendTail(normalized);
            return VoiceExpression.stripDisabledTags(normalized.toString());
        }
    }
}

