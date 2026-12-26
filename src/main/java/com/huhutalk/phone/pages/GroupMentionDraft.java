package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Mention;

import java.util.ArrayList;
import java.util.List;

/** Tracks mentions by their edit ranges and actors, including when visible labels are identical. */
final class GroupMentionDraft {
    private record Span(Actor actor, int start, String label) {
        int end() { return start + label.length(); }
        Span shift(int delta) { return new Span(actor, start + delta, label); }
    }

    record Range(int start, int end) {}

    record Fragment(String text, List<Span> spans) {
        static Fragment plain(String text) { return new Fragment(text, List.of()); }
        boolean structured() { return !spans.isEmpty(); }
    }

    private String text = "";
    private List<Span> spans = List.of();
    private List<Span> beforeEdit = List.of();
    private int cursor;
    private int beforeCursor;

    String text() { return text; }
    int cursor() { return cursor; }
    void cursor(int cursor) { this.cursor = cursor; }

    void beginEdit() {
        beforeEdit = spans;
        beforeCursor = cursor;
    }

    void endEdit(String value, boolean commit) {
        if (!commit) {
            text = value;
            spans = beforeEdit;
            cursor = beforeCursor;
        }
        beforeEdit = List.of();
    }

    int snap(int position, int from) {
        for (Span span : spans) {
            if (position > span.start() && position < span.end()) {
                if (from < position) return span.end();
                if (from > position) return span.start();
                return position - span.start() < span.end() - position ? span.start() : span.end();
            }
        }
        return position;
    }

    Range range(int first, int second) {
        int start = Math.min(first, second);
        int end = Math.max(first, second);
        if (start == end) return new Range(start, end);
        for (Span span : spans) {
            if (span.start() >= end) break;
            if (span.end() <= start) continue;
            start = Math.min(start, span.start());
            end = Math.max(end, span.end());
        }
        return new Range(start, end);
    }

    Fragment copy(Range range) {
        return new Fragment(text.substring(range.start(), range.end()), spans.stream()
                .filter(span -> span.start() >= range.start() && span.end() <= range.end())
                .map(span -> span.shift(-range.start())).toList());
    }

    String insert(Member member, int start, int end) {
        Range range = range(start, end);
        String label = GroupChat.mentionText(member);
        String insertion = range.end() == text.length() ? label + " " : label;
        replace(range, new Fragment(insertion, List.of(new Span(member.actor(), 0, label))));
        return text;
    }

    boolean replace(Range range, Fragment fragment) {
        int start = range.start();
        int end = range.end();
        String insertion = fragment.text();
        int offset = 0;
        if (fragment.structured()) {
            Span first = fragment.spans().get(0);
            Span last = fragment.spans().get(fragment.spans().size() - 1);
            if (first.start() == 0 && start > 0 && !Character.isWhitespace(text.codePointBefore(start))) {
                insertion = " " + insertion;
                offset = 1;
            }
            if (last.end() == fragment.text().length()
                    && !GroupChat.mentionEndsAt(text, end)) {
                insertion += " ";
            }
        }
        if (text.length() - (end - start) + insertion.length() > GroupChat.MAX_TEXT) return false;
        String value = text.substring(0, start) + insertion + text.substring(end);
        var moved = new ArrayList<Span>();
        for (Span span : spans) {
            if (span.end() <= start) moved.add(span);
        }
        for (Span span : fragment.spans()) moved.add(span.shift(start + offset));
        for (Span span : spans) {
            if (span.start() >= end) moved.add(span.shift(insertion.length() - (end - start)));
        }
        if (moved.size() > GroupChat.MAX_MENTIONS) return false;
        for (Span span : moved) {
            if (!GroupChat.mentionStartsAt(value, span.start()) || !GroupChat.mentionEndsAt(value, span.end())) {
                return false;
            }
        }
        spans = List.copyOf(moved);
        text = value;
        cursor = start + insertion.length();
        return true;
    }

    List<Mention> mentions(Group group) {
        var result = new ArrayList<Mention>();
        for (Span span : spans) {
            var member = group.member(span.actor());
            if (member != null && span.label().equals(GroupChat.mentionText(member))) {
                result.add(new Mention(span.actor(), span.start()));
            }
        }
        return List.copyOf(result);
    }

    void clear() {
        text = "";
        spans = List.of();
        cursor = 0;
    }
}
