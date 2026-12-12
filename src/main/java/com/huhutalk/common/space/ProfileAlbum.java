package com.huhutalk.common.space;

import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.space.SpaceModels.Image;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class ProfileAlbum {
    public static final int MAX_NAME = 32;
    public static final int MAX_SIGNATURE = 160;
    public static final int MAX_PHOTOS = 48;
    public static final int MAX_FEATURED = 9;

    private ProfileAlbum() {}

    public record PostPhoto(UUID postId, String hash) {
        public PostPhoto {
            Objects.requireNonNull(postId);
            PlayerImageMessageProtocol.requireHash(hash);
        }
    }

    public record Photo(UUID id, Image image) {
        public Photo {
            Objects.requireNonNull(id);
            Objects.requireNonNull(image);
            PlayerImageMessageProtocol.requireSize(image.byteSize());
            if (image.sticker()) throw new IllegalArgumentException("An album photo must be a photograph");
        }
    }

    /** Empty text removes the override. Cover and featured IDs refer to this profile's album. */
    public record Details(String name, String signature, UUID cover, List<UUID> featured) {
        public static final Details EMPTY = new Details("", "", null, List.of());

        public Details {
            name = checked(name, MAX_NAME);
            signature = checked(signature, MAX_SIGNATURE);
            featured = List.copyOf(featured);
            if (featured.size() > MAX_FEATURED || featured.stream().distinct().count() != featured.size()) {
                throw new IllegalArgumentException("Invalid featured photos");
            }
        }

        private static String checked(String text, int limit) {
            if (text.length() > limit || text.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Invalid profile text");
            }
            return text.strip();
        }
    }

    /** Read supplies the authored override. The UI can fall back to its existing contact name. */
    public record View(SpaceSubject subject, Details details, List<Photo> photos,
                       boolean manageable, boolean maidPublishing) {
        public View {
            Objects.requireNonNull(subject);
            Objects.requireNonNull(details);
            photos = List.copyOf(photos);
            if (photos.size() > MAX_PHOTOS) throw new IllegalArgumentException("Invalid album size");
        }
    }
}
