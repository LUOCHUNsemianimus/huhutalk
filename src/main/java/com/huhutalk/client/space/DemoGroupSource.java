package com.huhutalk.client.space;

import com.huhutalk.api.phone.demo.DemoPhoneHost.ActorKind;
import com.huhutalk.api.phone.demo.DemoPhoneHost.Group;
import com.huhutalk.api.phone.demo.DemoPhoneHost.GroupMessage;
import com.huhutalk.common.chat.GroupChat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Group data owned by one demo session on the client thread. */
public final class DemoGroupSource {
    private final DemoSpaceSource actors;
    private final Map<UUID, View> groups = new HashMap<>();
    private final Map<UUID, GroupMessage> events = new HashMap<>();
    private boolean closed;

    public DemoGroupSource(DemoSpaceSource actors) {
        this.actors = actors;
    }

    public void define(Group group) {
        checkOpen();
        UUID id = Objects.requireNonNull(group.id(), "group.id");
        View previous = groups.get(id);
        if (previous != null) {
            if (previous.definition.equals(group)) return;
            throw new IllegalArgumentException("Conflicting group " + id);
        }
        if (group.title() == null || group.title().isBlank() || group.title().length() > GroupChat.MAX_NAME
                || group.memberIds().isEmpty() || group.memberIds().size() > GroupChat.MAX_MEMBERS
                || new HashSet<>(group.memberIds()).size() != group.memberIds().size()) {
            throw new IllegalArgumentException("Invalid definition for group " + id);
        }
        UUID self = null;
        for (UUID member : group.memberIds()) {
            if (actors.actor(member).kind() == ActorKind.PLAYER && self == null) self = member;
        }
        groups.put(id, new View(group, self));
    }

    public View view(UUID id) {
        checkOpen();
        View view = groups.get(id);
        if (view == null) throw new IllegalArgumentException("Unknown group " + id);
        return view;
    }

    public boolean add(GroupMessage event) {
        checkOpen();
        UUID id = Objects.requireNonNull(event.id(), "message.id");
        var previous = events.get(id);
        if (previous != null) {
            if (previous.equals(event)) return false;
            throw new IllegalArgumentException("Conflicting group message " + id);
        }
        View group = view(event.groupId());
        if (!group.definition.memberIds().contains(event.authorId())) {
            throw new IllegalArgumentException("Invalid author " + event.authorId() + " for group message " + id);
        }
        var media = event.media();
        if (event.createdAtMillis() <= 0 || event.text() == null || media == null && event.text().isBlank()
                || event.text().length() > GroupChat.MAX_TEXT) {
            throw new IllegalArgumentException("Invalid timestamp or body for group message " + id);
        }
        var author = actors.actor(event.authorId());
        var sender = author.kind() == ActorKind.PLAYER ? GroupChat.Actor.player(author.id())
                : GroupChat.Actor.maid(author.id());
        long sequence = group.rows.size() + 1L;
        if (media == null) {
            group.rows.add(new GroupChat.Message(sequence, sender, event.text(), event.createdAtMillis()));
        } else {
            byte[] png = DemoSpaceSource.validatedPng(media);
            var type = media.sticker() ? GroupChat.MessageType.STICKER : GroupChat.MessageType.IMAGE;
            var message = new GroupChat.Message(sequence, sender, event.text(), event.createdAtMillis(), type, id);
            group.images.put(id, png);
            group.rows.add(message);
        }
        events.put(id, event);
        return true;
    }

    public void close() {
        closed = true;
        groups.values().forEach(group -> {
            group.rows.clear();
            group.images.clear();
        });
        groups.clear();
        events.clear();
    }

    private void checkOpen() {
        if (closed) throw new IllegalStateException("Demo groups are closed");
    }

    public static final class View {
        private final Group definition;
        private final UUID self;
        private final List<GroupChat.Message> rows = new ArrayList<>();
        private final List<GroupChat.Message> messages = Collections.unmodifiableList(rows);
        private final Map<UUID, byte[]> images = new HashMap<>();

        private View(Group definition, UUID self) {
            this.definition = definition;
            this.self = self;
        }

        public Group definition() { return definition; }
        public UUID self() { return self; }
        public List<GroupChat.Message> messages() { return messages; }
        public byte[] image(UUID id) {
            byte[] png = images.get(id);
            return png == null ? null : png.clone();
        }
    }
}
