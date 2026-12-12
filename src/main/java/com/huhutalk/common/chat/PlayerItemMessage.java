package com.huhutalk.common.chat;

import com.huhutalk.phone.ItemTransfer;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Immutable authoritative transfer metadata. A null claim request denotes pending. */
public record PlayerItemMessage(UUID messageId, long sequence, UUID sender, UUID recipient, UUID requestId,
                                long timestampMillis, List<Stack> stacks, UUID claimRequestId) {
    public record Stack(String itemId, int count, String stackNbt) {
        public Stack {
            Objects.requireNonNull(itemId, "itemId");
            Objects.requireNonNull(stackNbt, "stackNbt");
            if (itemId.isBlank() || count < 1 || stackNbt.isBlank()) throw new IllegalArgumentException("Invalid item stack");
        }
    }
    public PlayerItemMessage {
        Objects.requireNonNull(messageId, "messageId"); Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(recipient, "recipient"); Objects.requireNonNull(requestId, "requestId");
        stacks = List.copyOf(stacks);
        if (sequence < 1 || timestampMillis < 0 || sender.equals(recipient) || stacks.isEmpty())
            throw new IllegalArgumentException("Invalid item message");
    }
    public boolean pending() { return claimRequestId == null; }
    public ItemTransfer.Payload payload() {
        return new ItemTransfer.Payload(messageId.toString(), stacks.stream()
                .map(s -> new ItemTransfer.Preview(s.itemId(), s.count(), s.stackNbt())).toList(),
                stacks.size(), pending() ? stacks.size() : 0);
    }
}
