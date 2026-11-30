package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Message;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** A target and reason attached to an authenticated, persisted group message. */
record GroupReminderSource(UUID recipient, long sequence, long createdAt, Reason reason) {
    private static final long DELAY = Duration.ofMinutes(2).toMillis();
    private static final long LIFETIME = Duration.ofDays(1).toMillis();
    private static final String NAME_END = "(?![\\p{L}\\p{N}_])";
    private static final Pattern QUESTION = Pattern.compile("[?？]|(?:吗|么|呢)\\s*[。！!]?$");
    private static final Pattern REQUEST = Pattern.compile(
            "(?iu)^(?:please\\b|could you\\b|can you\\b|would you\\b|need you to\\b|请|麻烦|拜托|帮忙|帮我|需要你)");
    private static final Pattern RESOLUTION = Pattern.compile("(?iu)^(?:resolved|已解决|已处理)\\s+#([1-9][0-9]{0,18})$");

    enum Reason { MENTION, QUESTION, REQUEST }

    static List<GroupReminderSource> detect(Group group, Message message, Set<Actor> targets) {
        if (RESOLUTION.matcher(message.text().strip()).matches()) return List.of();
        return group.members().stream()
                .filter(member -> member.actor().kind() == Kind.PLAYER && !member.actor().equals(message.sender()))
                .map(member -> {
                    Reason reason = targets.contains(member.actor()) ? Reason.MENTION
                            : classify(member.name(), message.text(), message.sender().kind() == Kind.MAID);
                    return reason == null ? null
                            : new GroupReminderSource(member.actor().id(), message.sequence(), message.timestampMillis(), reason);
                })
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    private static Reason classify(String name, String body, boolean maidAuthored) {
        String namePattern = Pattern.quote(name);
        if (maidAuthored && Pattern.compile("(?iu)(?<![\\p{L}\\p{N}_])[@＠]" + namePattern + NAME_END).matcher(body).find()) {
            return Reason.MENTION;
        }
        var address = Pattern.compile("(?iu)^" + namePattern + "(?:\\s+|\\s*[,，:：、]\\s*)").matcher(body.strip());
        if (!address.find()) return null;
        String addressed = body.strip().substring(address.end());
        if (REQUEST.matcher(addressed).find()) return Reason.REQUEST;
        return QUESTION.matcher(addressed).find() ? Reason.QUESTION : null;
    }

    boolean resolvedBy(Message update, Message original) {
        var match = RESOLUTION.matcher(update.text().strip());
        return (update.sender().equals(original.sender())
                || update.sender().kind() == Kind.PLAYER && update.sender().id().equals(recipient))
                && match.matches() && match.group(1).equals(Long.toString(sequence));
    }

    boolean due(long now) {
        return now - createdAt >= DELAY && !expired(now);
    }

    boolean expired(long now) {
        return now - createdAt >= LIFETIME;
    }
}
