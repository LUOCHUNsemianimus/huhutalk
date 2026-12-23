package com.huhutalk.common.chat;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class GroupChat {
    public static final int MAX_MEMBERS = 16;
    public static final int MAX_NAME = 80;
    public static final int MAX_TEXT = 2048;
    public static final int PAGE_SIZE = 32;
    public static final int MAX_ROUNDS = 4;
    public static final int MAX_MENTIONS = 32;

    private GroupChat() {}

    public enum Kind { PLAYER, MAID }

    public record Actor(Kind kind, UUID id) {
        public Actor {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(id);
        }

        public static Actor player(UUID id) { return new Actor(Kind.PLAYER, id); }
        public static Actor maid(UUID id) { return new Actor(Kind.MAID, id); }
    }

    /** A maid's owner is the player who authorized her participation. */
    public record Member(Actor actor, String name, UUID owner) {
        public Member {
            Objects.requireNonNull(actor);
            requireText(name, MAX_NAME);
            if (actor.kind() == Kind.MAID) Objects.requireNonNull(owner);
            else if (owner != null) throw new IllegalArgumentException("Player has a maid owner");
        }
    }

    public record Group(UUID id, String name, List<Member> members) {
        public Group {
            Objects.requireNonNull(id);
            requireText(name, MAX_NAME);
            members = List.copyOf(members);
            if (members.isEmpty() || members.getFirst().actor().kind() != Kind.PLAYER || members.size() > MAX_MEMBERS
                    || members.stream().map(Member::actor).distinct().count() != members.size()) {
                throw new IllegalArgumentException("Invalid group membership");
            }
            for (Member member : members) {
                if (member.owner() != null && members.stream().noneMatch(other ->
                        other.actor().equals(Actor.player(member.owner())))) {
                    throw new IllegalArgumentException("Maid owner must be a group member");
                }
            }
        }

        /** Counts the persisted roster, including offline members. Never infer a payer from presence. */
        public int playerCount() {
            return (int) members.stream().filter(m -> m.actor().kind() == Kind.PLAYER).count();
        }

        public java.util.Optional<UUID> solePlayer() {
            UUID first = members.getFirst().actor().id();
            return playerCount() == 1 && members.stream().allMatch(m ->
                    m.actor().kind() == Kind.PLAYER || first.equals(m.owner()))
                    ? java.util.Optional.of(first) : java.util.Optional.empty();
        }

        public Member member(Actor actor) {
            return members.stream().filter(member -> member.actor().equals(actor)).findFirst().orElse(null);
        }
    }

    /** A selected target, anchored to the UTF-16 offset of its displayed @name. */
    public record Mention(Actor target, int start) {
        public Mention {
            Objects.requireNonNull(target);
            if (start < 0 || start >= MAX_TEXT) throw new IllegalArgumentException("Invalid mention offset");
        }
    }

    public static String mentionText(Member member) {
        return "@" + member.name();
    }

    public static boolean mentionStartsAt(String text, int start) {
        if (start == 0) return true;
        int previous = text.codePointBefore(start);
        return !mentionWord(previous) && previous != '@' && previous != '＠';
    }

    public static boolean mentionEndsAt(String text, int end) {
        if (end == text.length()) return true;
        int next = text.codePointAt(end);
        return !mentionWord(next);
    }

    private static boolean mentionWord(int codePoint) {
        return Character.isLetterOrDigit(codePoint) || codePoint == '_'
                || Character.getType(codePoint) == Character.NON_SPACING_MARK;
    }

    public enum MessageType {
        TEXT, ITEM, STICKER, IMAGE, VOICE, SPACE_POST, CALL_RECORD;

        public boolean media() {
            return this == STICKER || this == IMAGE || this == VOICE;
        }
    }

    public static final UUID UNAVAILABLE_SPACE_POST_ID = new UUID(0L, 0L);
    public static final String SPACE_POST_PLACEHOLDER = "[动态引用]";
    public static final String SPACE_POST_UNAVAILABLE = "动态已删除或不可见";

    public record Message(long sequence, Actor sender, String text, long timestampMillis,
                          MessageType type, UUID attachment, ConversationArchive.Quote quote, UUID replyTurn) {
        public Message(long sequence, Actor sender, String text, long timestampMillis,
                       MessageType type, UUID attachment, ConversationArchive.Quote quote) {
            this(sequence, sender, text, timestampMillis, type, attachment, quote, null);
        }
        public Message(long sequence, Actor sender, String text, long timestampMillis, MessageType type, UUID attachment) {
            this(sequence, sender, text, timestampMillis, type, attachment, null);
        }

        public Message(long sequence, Actor sender, String text, long timestampMillis) {
            this(sequence, sender, text, timestampMillis, MessageType.TEXT, null);
        }

        public Message {
            if (sequence < 1 || timestampMillis < 0) throw new IllegalArgumentException("Invalid message position");
            Objects.requireNonNull(sender);
            type = type == null ? MessageType.TEXT : type;
            if (type == MessageType.TEXT) {
                requireText(text, MAX_TEXT);
                if (attachment != null) throw new IllegalArgumentException("Unexpected attachment");
            } else if (attachment == null || text == null || text.length() > MAX_TEXT) {
                throw new IllegalArgumentException("Invalid group attachment");
            }
            if (type == MessageType.CALL_RECORD && (sender.kind() != Kind.PLAYER || quote != null
                    || replyTurn != null || !text.matches("[0-9]{2,}:[0-5][0-9](?::[0-5][0-9])?"))) {
                throw new IllegalArgumentException("Invalid group call record");
            }
            if (quote != null && (type == MessageType.ITEM || quote.sequence() >= sequence)) {
                throw new IllegalArgumentException("Invalid group quote position");
            }
        }

        public Message visibleAfter(long cleared) {
            return quote != null && quote.sequence() <= cleared
                    ? new Message(sequence, sender, text, timestampMillis, type, attachment, null, replyTurn) : this;
        }
    }

    public enum AutonomySource { LEGACY_WORLD, LEGACY_GROUP, GROUP_OVERRIDE }

    public record AutonomyProfile(int openingIdleSeconds, boolean greeting, int existingMembers) {}

    public record AutonomySnapshot(AutonomyProfile profile, AutonomySource source, boolean disabled) {}

    public record TextProfile(int participants, int repliesPerParticipant) {
        public TextProfile {
            if (participants < 0 || participants > MAX_MEMBERS || repliesPerParticipant < 1) {
                throw new IllegalArgumentException("Invalid group text profile");
            }
        }
    }

    public enum TextProfileSource { GROUP_OVERRIDE, WORLD_DEFAULT, LEGACY_GROUP, LEGACY_WORLD }

    public record TextProfileSnapshot(TextProfile profile, TextProfileSource source, boolean disabled) {}

    public record Scheduling(boolean opening, int playerRounds, int autonomousRounds) {
        public Scheduling {
            if (playerRounds < 0 || playerRounds > MAX_ROUNDS || autonomousRounds < 0 || autonomousRounds > MAX_ROUNDS) {
                throw new IllegalArgumentException("Invalid group chat round limit");
            }
        }

        public int rounds(boolean autonomous) {
            return autonomous ? autonomousRounds : playerRounds;
        }
    }

    public static String archiveText(Message message) {
        return switch (message.type()) {
            case SPACE_POST -> SPACE_POST_PLACEHOLDER;
            case TEXT -> message.text();
            case CALL_RECORD -> "[Call] " + message.text();
            case ITEM -> ConversationArchive.Media.ITEMS.summary(message.text());
            case IMAGE -> ConversationArchive.Media.IMAGE.summary(message.text());
            case STICKER -> ConversationArchive.Media.STICKER.summary(message.text());
            case VOICE -> ConversationArchive.Media.VOICE.summary(message.text());
        };
    }

    public static void requireText(String text, int limit) {
        if (text == null || text.isBlank() || text.length() > limit) {
            throw new IllegalArgumentException("Invalid group chat text");
        }
    }
}
