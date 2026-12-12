package com.huhutalk.common.voice;

import java.util.List;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;

/** Shared pagination for the view and server-side video subscriptions. */
public final class GroupVideoLayout {
    public static final int PAGE_SIZE = 9;

    private GroupVideoLayout() {}

    public static int pageCount(int count) {
        return Math.max(1, (count + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    public static int clampPage(int count, int page) {
        return Math.max(0, Math.min(page, pageCount(count) - 1));
    }

    public static <T> List<T> page(List<T> members, int page) {
        int start = clampPage(members.size(), page) * PAGE_SIZE;
        return members.subList(start, Math.min(start + PAGE_SIZE, members.size()));
    }

    public static boolean permitsMedia(List<Member> roster, Actor receiver, Actor source,
                                       PlayerCallMediaFrame.Kind kind, int page) {
        if (source.equals(receiver) || roster.stream().noneMatch(member -> receiver.equals(member.actor()))) return false;
        if (kind == PlayerCallMediaFrame.Kind.VIDEO && page < 0) return false;
        var visible = kind == PlayerCallMediaFrame.Kind.VIDEO ? page(roster, page) : roster;
        return visible.stream().anyMatch(member -> source.equals(member.actor()));
    }

    public static int columns(int count) {
        if (count <= 2) return 1;
        return count <= 4 ? 2 : 3;
    }

    public static int rows(int count) {
        if (count <= 2) return Math.max(1, count);
        return columns(count);
    }

    public record Tile(int x, int y, int width, int height) {}

    public static Tile tile(int index, int count, int width, int height, int gap) {
        int columns = columns(count);
        int rows = rows(count);
        int tileWidth = Math.max(1, (width - gap * (columns - 1)) / columns);
        int tileHeight = Math.max(1, (height - gap * (rows - 1)) / rows);
        int insetX = Math.max(0, width - columns * tileWidth - (columns - 1) * gap) / 2;
        int insetY = Math.max(0, height - rows * tileHeight - (rows - 1) * gap) / 2;
        return new Tile(insetX + index % columns * (tileWidth + gap),
                insetY + index / columns * (tileHeight + gap), tileWidth, tileHeight);
    }
}
