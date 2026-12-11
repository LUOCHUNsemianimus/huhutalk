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
    static final String ACTOR = """
            Speak aloud in character. Usually give one or two short spoken sentences, a reaction or a follow-up.
            Expand only when the current question needs an explanation. Work from the played lines, add something new and respect the current topic.
            Use your observed own state for factual answers. You can imagine or propose things for later.
            An immediate promise requires verified permission and availability; a completed action needs evidence.
            Use only spoken words and supported voice tags. Do not write stage directions, gesture descriptions,
            speaker labels or narration. Skip visual actions in spoken dialogue.
            """ + VoiceExpression.VIDEO_VOICE_GUIDE + "\n" + VoiceExpression.TOOL_TAG_GUIDE;

    final GroupDialogueScheduler.Request root;
    final long revision;
    final long started;
    final ArrayDeque<GroupChatDirector.Action> actions = new ArrayDeque<>();
    int turns;
    Long lastPlayed;
    private int step;

    GroupVideoDirector(GroupDialogueScheduler.Request root, long revision, long now) {
        this.root = root;
        this.revision = revision;
        started = now;
    }

    boolean autonomous() { return root.trigger() == GroupDialogueScheduler.Trigger.IDLE; }

    boolean expired(long now) { return now - started >= TOPIC_NANOS; }

    GroupDialogueScheduler.Request nextRequest() {
        return new GroupDialogueScheduler.Request(GroupChatDirector.child(root.id(), ++step), root.scope(),
                root.player(), root.event(), root.trigger(), root.targetMaid());
    }

    boolean install(List<GroupChatDirector.Action> plan) {
        // A weak decision cannot silently consume a player's new question before any audible reply.
        if (plan == null || !autonomous() && turns == 0 && plan.getFirst().ends()) return false;
        actions.clear();
        // Once the director asks for player input, only the designated maid speaks.
        if (plan.getLast().waits()) actions.addLast(plan.getLast());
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
