package com.huhutalk.core.chat;

import com.huhutalk.common.chat.PlayerItemMessage;
import com.huhutalk.network.C2SPlayerItemTransferPacket;
import com.huhutalk.network.S2CPlayerItemTransferPacket;
import java.io.IOException;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Server-thread entry point; inventory mutation is implemented in a later phase. */
public final class PlayerItemTransferNetwork {
    private PlayerItemTransferNetwork() {}
    public static void handle(ServerPlayer player, C2SPlayerItemTransferPacket request) {
        if (!NetworkRegistry.hasChannel(player.connection, S2CPlayerItemTransferPacket.TYPE.id())) return;
        var op = S2CPlayerItemTransferPacket.Operation.valueOf(request.operation().name());
        var result = S2CPlayerItemTransferPacket.Result.UNAVAILABLE;
        List<PlayerItemMessage> messages = List.of();
        try {
            if (request.peer().equals(player.getUUID())) result = S2CPlayerItemTransferPacket.Result.INVALID_REQUEST;
            else if (request.operation() == C2SPlayerItemTransferPacket.Operation.HISTORY) {
                var store = new PlayerTextMessageStore(player.getServer().getWorldPath(LevelResource.ROOT));
                messages = new PlayerItemTransferService(store).history(player.getUUID(), request.peer(), request.afterSequence(), S2CPlayerItemTransferPacket.MAX_HISTORY)
                        .stream().map(PlayerItemTransferNetwork::preview).toList();
                result = S2CPlayerItemTransferPacket.Result.OK;
            }
        } catch (IOException | RuntimeException e) { result = S2CPlayerItemTransferPacket.Result.ERROR; messages = List.of(); }
        PacketDistributor.sendToPlayer(player, new S2CPlayerItemTransferPacket(request.requestId(), request.peer(), op, result, messages));
    }
    /** Strip stored components before exposing an item preview to another client. */
    public static PlayerItemMessage preview(PlayerItemMessage message) {
        if (message.stacks().size() > S2CPlayerItemTransferPacket.MAX_STACKS) throw new IllegalArgumentException("Too many stacks");
        var stacks = message.stacks().stream().map(stack -> {
            var id = ResourceLocation.tryParse(stack.itemId());
            if (id == null || stack.itemId().length() > S2CPlayerItemTransferPacket.MAX_ID) throw new IllegalArgumentException("Invalid item ID");
            var tag = new CompoundTag(); tag.putString("id", id.toString());
            return new PlayerItemMessage.Stack(id.toString(), stack.count(), tag.toString());
        }).toList();
        return new PlayerItemMessage(message.messageId(), message.sequence(), message.sender(), message.recipient(), message.requestId(), message.timestampMillis(), stacks, message.claimRequestId());
    }
}
