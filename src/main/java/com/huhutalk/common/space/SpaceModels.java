package com.huhutalk.common.space;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

public final class SpaceModels {
    public enum ParticipationMode { SMART, OFF, ALL, SELECTED }

    public record Participation(ParticipationMode mode, java.util.List<String> selected) {
        public static final int MAX_CONTACTS = 1024;

        public Participation {
            java.util.Objects.requireNonNull(mode);
            selected = java.util.List.copyOf(selected);
            if ((mode != ParticipationMode.SELECTED && !selected.isEmpty())
                    || selected.size() > MAX_CONTACTS || new java.util.HashSet<>(selected).size() != selected.size()
                    || selected.stream().anyMatch(id -> id.isBlank() || id.length() > 128 || id.contains(","))) {
                throw new IllegalArgumentException("Invalid participation selection");
            }
        }
    }

    public record ParticipationContact(String id, String name) {}

    public static final int MAX_TEXT_LENGTH = 2048;
    public static final int MAX_PAGE_SIZE = 100;
    public static final int MAX_POST_IMAGES = 9;
    public static final int LIKER_PAGE_SIZE = 24;
    public static final int MAX_LIKER_PREVIEW = 8;
    public static final int MAX_COMMENT_PREVIEW = 2;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private SpaceModels() {}

    public enum PlayerVisibility { PUBLIC, PRIVATE }
    public enum MaidVisibility { OWNER_ONLY, PUBLIC }
    public enum MaidSource { LEGACY, PRIVATE_CHAT, LIFE_STATUS, AGENT, WORLD_NEWS, GROUP_CHAT, AUTONOMOUS_GROUP_NOTE }
    public enum MaidTopicVisibility { PUBLIC, FRIENDS, OWNER_ONLY }
    public enum MaidFeedPreference { NONE, OWN_AND_FRIENDS, OWN_ONLY, UNRESTRICTED }
    public enum PlayerFeedPreference { SELF_ONLY, FRIENDS, UNRESTRICTED }

    public record ContactPrivacy(boolean hideFromFeed, boolean denyAccess) {
        public static final ContactPrivacy DEFAULT = new ContactPrivacy(false, false);
    }

    public record PrivacySettings(MaidTopicVisibility maidTopics, MaidFeedPreference maidFeed,
                                  PlayerFeedPreference playerFeed) {
        public static final PrivacySettings DEFAULT = new PrivacySettings(MaidTopicVisibility.FRIENDS,
                MaidFeedPreference.UNRESTRICTED, PlayerFeedPreference.UNRESTRICTED);

        public PrivacySettings {
            Objects.requireNonNull(maidTopics, "maidTopics");
            Objects.requireNonNull(maidFeed, "maidFeed");
            Objects.requireNonNull(playerFeed, "playerFeed");
        }
    }

    public enum MediaKind { IMAGE, STICKER, VOICE }
    public static final int MAX_VOICE_BYTES = 640_044;
    public static final long MAX_VOICE_MILLIS = 20_000;

    public enum MaidVisibilityChange {
        OWNER_ONLY,
        PUBLIC_NEW_POSTS,
        PUBLIC_INCLUDE_HISTORY
    }

    public record Image(String sha256, int byteSize, boolean sticker) {
        public Image(String sha256, int byteSize) {
            this(sha256, byteSize, false);
        }

        public Image {
            if (sha256 == null || !SHA256.matcher(sha256).matches() || byteSize <= 0) {
                throw new IllegalArgumentException("Invalid space image reference");
            }
        }
    }

    public record Voice(String sha256, int byteSize, long durationMillis) {
        public Voice {
            if (sha256 == null || !SHA256.matcher(sha256).matches()
                    || byteSize <= 0 || byteSize > MAX_VOICE_BYTES
                    || durationMillis <= 0 || durationMillis > MAX_VOICE_MILLIS) {
                throw new IllegalArgumentException("Invalid space voice reference");
            }
        }
    }

    /** Maid posts inherit their space policy and have a null playerVisibility. */
    public record Post(UUID id, long sequence, SpaceSubject author, long createdAtMillis,
                       PlayerVisibility playerVisibility, String text, Image image, Voice voice, List<Image> images) {
        public Post(UUID id, long sequence, SpaceSubject author, long createdAtMillis,
                    PlayerVisibility playerVisibility, String text, Image image, Voice voice) {
            this(id, sequence, author, createdAtMillis, playerVisibility, text, image, voice, null);
        }

        public static Post withImages(UUID id, long sequence, SpaceSubject author, long createdAtMillis,
                                      PlayerVisibility visibility, String text, List<Image> images, Voice voice) {
            return new Post(id, sequence, author, createdAtMillis, visibility, text, null, voice, images);
        }
        public Post(UUID id, long sequence, SpaceSubject author, long createdAtMillis,
                    PlayerVisibility playerVisibility, String text, Image image) {
            this(id, sequence, author, createdAtMillis, playerVisibility, text, image, null);
        }

        public Post {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(author, "author");
            // Gson supplies a null list when reading the original single-image format.
            images = images == null ? (image == null ? List.of() : List.of(image)) : List.copyOf(images);
            if (images.size() > MAX_POST_IMAGES || (images.size() > 1 && images.stream().anyMatch(Image::sticker))
                    || (image != null && (images.isEmpty() || !image.equals(images.get(0))))) {
                throw new IllegalArgumentException("Invalid space gallery");
            }
            image = images.isEmpty() ? null : images.get(0);
            if ((author.kind() == SpaceSubject.Kind.PLAYER) != (playerVisibility != null)
                    || sequence <= 0 || createdAtMillis <= 0 || text == null
                    || text.length() > MAX_TEXT_LENGTH || (text.isBlank() && image == null && voice == null)
                    || (voice != null && (image != null || playerVisibility == null))) {
                throw new IllegalArgumentException("Invalid space post");
            }
        }
    }

    public record Liker(SpaceSubject subject, String name) {
        public Liker {
            Objects.requireNonNull(subject, "subject");
            if (name == null || name.length() > 64) throw new IllegalArgumentException("Invalid liker name");
        }
    }

    public record PostView(Post post, int likeCount, boolean likedByViewer, int commentCount,
                           List<Liker> likers, List<Comment> recentComments) {
        public PostView(Post post, int likeCount, boolean likedByViewer, int commentCount) {
            this(post, likeCount, likedByViewer, commentCount, List.of(), List.of());
        }

        public PostView {
            likers = List.copyOf(likers);
            recentComments = List.copyOf(recentComments);
            if (likeCount < likers.size() || likers.size() > MAX_LIKER_PREVIEW
                    || commentCount < recentComments.size() || recentComments.size() > MAX_COMMENT_PREVIEW) {
                throw new IllegalArgumentException("Invalid space interaction preview");
            }
        }
    }

    public record ReplyTarget(UUID id, SpaceSubject author) {
        public ReplyTarget {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(author, "author");
        }
    }

    public record Comment(UUID id, long sequence, SpaceSubject author, long createdAtMillis, String text,
                          ReplyTarget replyTo) {
        public Comment(UUID id, long sequence, SpaceSubject author, long createdAtMillis, String text) {
            this(id, sequence, author, createdAtMillis, text, null);
        }

        public Comment {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(author, "author");
            if (sequence <= 0 || createdAtMillis <= 0 || text == null
                    || text.isBlank() || text.length() > MAX_TEXT_LENGTH) {
                throw new IllegalArgumentException("Invalid space comment");
            }
        }
    }

    /** Cursor is zero at the start of a query and when there is no next page. */
    public record Page<T>(List<T> entries, long nextCursor) {
        public Page {
            entries = List.copyOf(entries);
        }
    }

    public enum AutonomousGroupNote {
        GROUP_ACTIVITY_UPDATE;

        public String body() {
            return switch (this) {
                case GROUP_ACTIVITY_UPDATE -> "记录了一次群活动。";
            };
        }
    }

    public enum ReminderOutcome { SELECTABLE, PENDING, REPLIED, NOT_ELIGIBLE, NO_CONTENT, BUDGET, SKIPPED, FAILED, BUSY }
}
