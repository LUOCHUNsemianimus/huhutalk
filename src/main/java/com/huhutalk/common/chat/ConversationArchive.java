package com.huhutalk.common.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Shared phone archive paging rules. Stores supply rows from an already authorized conversation. */
public final class ConversationArchive {
    public static final int PAGE_SIZE = 16;
    public static final int QUERY_LIMIT = 120;
    public static final int ID_LIMIT = 160;
    public static final int AUTHOR_LIMIT = 128;
    public static final int PREVIEW_LIMIT = 240;
    public static final int TEXT_LIMIT = 4096;
    public static final String VIDEO_CALL_SUMMARY_PREFIX = "video-call:";

    public static final String VIDEO_CALL_TEXT_PREFIX = "video-text:";

    private ConversationArchive() {}

    public enum Kind { GROUP, PLAYER, MAID }

    public record Scope(Kind kind, String id) {
        public Scope {
            Objects.requireNonNull(kind);
            requireId(id);
        }
    }

    public record Row(String id, long sequence, String author, String text) {
        public Row {
            requireId(id);
            // The maid archive starts at zero. Group and player stores start at one.
            if (sequence < 0) throw new IllegalArgumentException("Invalid archive sequence");
            author = excerpt(author, AUTHOR_LIMIT);
            Objects.requireNonNull(text);
        }

        public Row wireRow() {
            return new Row(id, sequence, author, excerpt(text, TEXT_LIMIT));
        }
    }

    public record Quote(String id, long sequence, String author, String preview) {
        public Quote {
            requireId(id);
            if (sequence < 0) throw new IllegalArgumentException("Invalid quote sequence");
            author = excerpt(author, AUTHOR_LIMIT);
            preview = excerpt(preview, PREVIEW_LIMIT);
        }

        public static Quote from(Row row) {
            return new Quote(row.id(), row.sequence(), row.author(), row.text());
        }
    }

    public enum Direction { AROUND, OLDER, NEWER, LATEST }

    public record Window<T>(List<T> rows, boolean older, boolean newer) {
        public Window {
            rows = List.copyOf(rows);
        }
    }

    public static <T, R> Window<R> window(List<T> chronological, Direction direction, long sequence,
            java.util.function.ToLongFunction<T> position, java.util.function.Predicate<T> visible,
            java.util.function.Predicate<T> target, java.util.function.Function<T, R> render) {
        int lo = 0, hi = chronological.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (position.applyAsLong(chronological.get(mid)) < sequence) lo = mid + 1;
            else hi = mid;
        }
        int left = direction == Direction.LATEST ? chronological.size() - 1 : lo - 1;
        int right = lo;
        if (direction == Direction.AROUND && (lo == chronological.size()
                || position.applyAsLong(chronological.get(lo)) != sequence
                || !visible.test(chronological.get(lo)) || !target.test(chronological.get(lo)))) {
            throw new IllegalArgumentException("Timeline target unavailable");
        }
        if (direction == Direction.NEWER && lo < chronological.size()
                && position.applyAsLong(chronological.get(lo)) == sequence) right++;
        if (direction == Direction.LATEST || direction == Direction.OLDER) right = chronological.size();
        var before = new ArrayList<R>(PAGE_SIZE);
        var after = new ArrayList<R>(PAGE_SIZE);
        int beforeLimit = switch (direction) {
            case AROUND -> PAGE_SIZE / 2;
            case OLDER, LATEST -> PAGE_SIZE;
            case NEWER -> 0;
        };
        while (left >= 0 && before.size() < beforeLimit) {
            T value = chronological.get(left--);
            if (visible.test(value)) before.add(render.apply(value));
        }
        java.util.Collections.reverse(before);
        if (direction == Direction.AROUND || direction == Direction.NEWER) {
            while (right < chronological.size() && before.size() + after.size() < PAGE_SIZE) {
                T value = chronological.get(right++);
                if (visible.test(value)) after.add(render.apply(value));
            }
        }
        if (direction == Direction.AROUND && before.size() + after.size() < PAGE_SIZE) {
            var extra = new ArrayList<R>();
            while (left >= 0 && extra.size() + before.size() + after.size() < PAGE_SIZE) {
                T value = chronological.get(left--);
                if (visible.test(value)) extra.add(render.apply(value));
            }
            java.util.Collections.reverse(extra);
            before.addAll(0, extra);
        }
        before.addAll(after);
        boolean older = false, newer = false;
        if (direction != Direction.NEWER) {
            while (left >= 0 && !older) older = visible.test(chronological.get(left--));
        }
        if (direction != Direction.OLDER) {
            while (right < chronological.size() && !newer) newer = visible.test(chronological.get(right++));
        }
        return new Window<>(before, older, newer);
    }

    public enum Media {
        IMAGE, STICKER, VOICE, ITEMS, POST;

        public String summary(String caption) {
            String type = "[" + name().toLowerCase(Locale.ROOT) + "]";
            return caption.isBlank() ? type : type + " " + caption;
        }
    }

    public record Page(List<Row> rows, long nextCursor) {
        public Page {
            rows = List.copyOf(rows);
        }
    }

    public static Page search(List<Row> chronological, String query, long before) {
        if (query.length() > QUERY_LIMIT || before < 0) throw new IllegalArgumentException("Invalid archive query");
        String needle = query.strip().toLowerCase(Locale.ROOT);
        var results = new ArrayList<Row>(PAGE_SIZE);
        for (int index = chronological.size() - 1; index >= 0; index--) {
            Row row = chronological.get(index);
            if (before > 0 && row.sequence() >= before) continue;
            if (!row.author().toLowerCase(Locale.ROOT).contains(needle)
                    && !row.text().toLowerCase(Locale.ROOT).contains(needle)) continue;
            if (results.size() == PAGE_SIZE) return new Page(results, results.get(results.size() - 1).sequence());
            results.add(row.wireRow());
        }
        return new Page(results, 0);
    }

    /** Return the stored target with neighbors in chronological order, even near either end. */
    public static Page around(List<Row> chronological, String target) {
        requireId(target);
        for (int index = 0; index < chronological.size(); index++) {
            if (!chronological.get(index).id().equals(target)) continue;
            int start = Math.max(0, Math.min(index - PAGE_SIZE / 2, chronological.size() - PAGE_SIZE));
            int end = Math.min(chronological.size(), start + PAGE_SIZE);
            return new Page(chronological.subList(start, end).stream().map(Row::wireRow).toList(), 0);
        }
        throw new IllegalArgumentException("Archive message unavailable");
    }

    public static String excerpt(String value, int length) {
        if (value.length() <= length) return value;
        int end = Character.isHighSurrogate(value.charAt(length - 1)) ? length - 1 : length;
        return value.substring(0, end);
    }

    public static void requireId(String id) {
        if (id == null || id.isBlank() || id.length() > ID_LIMIT) {
            throw new IllegalArgumentException("Invalid archive ID");
        }
    }
}
