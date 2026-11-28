package com.huhutalk.core.chat;

import com.huhutalk.common.chat.PlayerItemMessage;
import com.huhutalk.phone.ItemTransfer;
import net.minecraft.world.item.ItemStack;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Server-side metadata operations only; inventory changes belong to the caller. */
public final class PlayerItemTransferService {
    private final PlayerTextMessageStore store;
    public PlayerItemTransferService(PlayerTextMessageStore store) { this.store = Objects.requireNonNull(store); }

    public PlayerItemMessage send(UUID operator, UUID peer, UUID requestId, List<ItemStack> stacks) throws IOException {
        List<PlayerItemMessage.Stack> data = stacks.stream().map(stack -> {
            if (stack == null || stack.isEmpty()) throw new IllegalArgumentException("Empty item stack");
            ItemTransfer.Preview preview = ItemTransfer.Preview.of(stack);
            return new PlayerItemMessage.Stack(preview.itemId, preview.count, preview.stackNbt);
        }).toList();
        return store.sendItem(operator, peer, requestId, data);
    }
    public List<PlayerItemMessage> history(UUID operator, UUID peer, long afterSequence, int limit) throws IOException {
        return store.itemHistory(operator, peer, afterSequence, limit);
    }
    public PlayerItemMessage get(UUID operator, UUID peer, UUID messageId) throws IOException {
        return store.itemMessage(operator, peer, messageId);
    }
    public PlayerItemMessage claim(UUID operator, UUID peer, UUID messageId, UUID requestId) throws IOException {
        return store.claimItem(operator, peer, messageId, requestId);
    }
}
