package com.huhutalk.client.space;

import com.huhutalk.api.phone.demo.DemoPhoneHost.Conversation;
import com.huhutalk.api.phone.demo.DemoPhoneHost.ConversationMessage;
import com.huhutalk.api.phone.demo.DemoPhoneHost.MessageType;
import net.minecraft.resources.ResourceLocation;
import java.util.*;

/** Validated, session-local inbox. A failed replacement leaves the prior inbox intact. */
public final class DemoConversationSource {
    private final DemoSpaceSource actors;
    private List<Conversation> entries = List.of();
    private boolean closed;
    public DemoConversationSource(DemoSpaceSource actors) { this.actors = Objects.requireNonNull(actors); }
    public void load(List<Conversation> input) {
        checkOpen();
        Set<UUID> ids = new HashSet<>(), messageIds = new HashSet<>();
        List<Conversation> validated = new ArrayList<>();
        for (Conversation c : Objects.requireNonNull(input)) {
            Objects.requireNonNull(c);
            if (c.id() == null || !ids.add(c.id())) throw new IllegalArgumentException("Duplicate or missing conversation ID");
            actors.actor(c.localActorId()); actors.actor(c.peerActorId());
            if (c.localActorId().equals(c.peerActorId())) throw new IllegalArgumentException("Actors must differ");
            List<ConversationMessage> history = new ArrayList<>(c.messages());
            for (ConversationMessage m : history) {
                Objects.requireNonNull(m);
                if (m.id() == null || !messageIds.add(m.id())) throw new IllegalArgumentException("Duplicate or missing message ID");
                if (!c.localActorId().equals(m.authorId()) && !c.peerActorId().equals(m.authorId())) throw new IllegalArgumentException("Invalid author");
                if (m.createdAtMillis() <= 0 || m.createdAtMillis() > System.currentTimeMillis()) throw new IllegalArgumentException("Invalid timestamp");
                if (m.type() == null) throw new IllegalArgumentException("Invalid message type");
                if (m.type() == MessageType.FILE) {
                    validateItem(m.item());
                    if (m.content() != null && m.content().length() > 4096) throw new IllegalArgumentException("Invalid message payload");
                } else {
                    if (m.item() != null || m.content() == null || m.content().isBlank() || m.content().length() > 4096) throw new IllegalArgumentException("Invalid message payload");
                    if (m.type() == MessageType.EMOTE && ResourceLocation.tryParse(m.content()) == null) throw new IllegalArgumentException("Invalid resource ID");
                    if (m.type() == MessageType.IMAGE && (m.content().contains("://") || m.content().contains("..") || m.content().contains("/") || m.content().contains("\\"))) throw new IllegalArgumentException("Invalid local image key");
                }
            }
            history.sort(Comparator.comparingLong(ConversationMessage::createdAtMillis));
            validated.add(new Conversation(c.id(), c.localActorId(), c.peerActorId(), history));
        }
        validated.sort(Comparator.comparingLong(DemoConversationSource::activity).reversed());
        entries = List.copyOf(validated);
    }
    private static void validateItem(com.huhutalk.phone.ItemTransfer.Payload item) {
        if (item == null || item.transferId == null || item.transferId.isBlank() || item.previews == null
                || item.previews.isEmpty() || item.previews.size() > 3 || item.total < item.previews.size()
                || item.pending < 0 || item.pending > item.total || item.effectText == null) {
            throw new IllegalArgumentException("Invalid file payload");
        }
        for (var preview : item.previews) {
            if (preview == null || preview.itemId == null || preview.itemId.isBlank()
                    || ResourceLocation.tryParse(preview.itemId) == null || preview.count <= 0 || preview.stackNbt == null) {
                throw new IllegalArgumentException("Invalid file preview");
            }
        }
    }
    public List<Conversation> conversations() { checkOpen(); return entries; }
    public static long activity(Conversation c) { return c.messages().isEmpty() ? 0 : c.messages().get(c.messages().size() - 1).createdAtMillis(); }
    public void close() { entries = List.of(); closed = true; }
    private void checkOpen() { if (closed) throw new IllegalStateException("Demo inbox is closed"); }
}
