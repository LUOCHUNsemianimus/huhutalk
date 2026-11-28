package com.huhutalk.core.chat;

import com.huhutalk.common.chat.PlayerItemMessage;
import com.huhutalk.network.C2SPlayerItemTransferPacket;
import com.huhutalk.network.S2CPlayerItemTransferPacket;
import java.io.IOException;
import java.util.List;
import java.util.WeakHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Server-side attachment handling on the authenticated player thread. */
public final class PlayerItemTransferNetwork {
    private static final WeakHashMap<ServerPlayer, Long> LAST_MUTATION = new WeakHashMap<>();

    private PlayerItemTransferNetwork() {}
    public static void handle(ServerPlayer player, C2SPlayerItemTransferPacket request) {
        var server = player.getServer();
        if (server == null || server.getPlayerList().getPlayer(player.getUUID()) != player
                || !NetworkRegistry.hasChannel(player.connection, S2CPlayerItemTransferPacket.TYPE.id())) return;
        var op = S2CPlayerItemTransferPacket.Operation.valueOf(request.operation().name());
        var result = S2CPlayerItemTransferPacket.Result.OK;
        List<PlayerItemMessage> messages = List.of();
        S2CPlayerItemTransferPacket.Operation notifyPeer = null;
        var target = server.getPlayerList().getPlayer(request.peer());
        try {
            var store = new PlayerTextMessageStore(server.getWorldPath(LevelResource.ROOT));
            if (request.peer().equals(player.getUUID())) result = S2CPlayerItemTransferPacket.Result.INVALID_REQUEST;
            else if (request.operation() == C2SPlayerItemTransferPacket.Operation.HISTORY) {
                messages = store.itemHistory(player.getUUID(), request.peer(), request.afterSequence(), S2CPlayerItemTransferPacket.MAX_HISTORY)
                        .stream().map(PlayerItemTransferNetwork::preview).toList();
            } else if (!allowMutation(player)) {
                result = S2CPlayerItemTransferPacket.Result.RATE_LIMITED;
            } else if (request.operation() == C2SPlayerItemTransferPacket.Operation.SEND) {
                if (target != null && !NetworkRegistry.hasChannel(target.connection, S2CPlayerItemTransferPacket.TYPE.id())
                        || target == null && !store.hasConversation(player.getUUID(), request.peer())
                            && server.getProfileCache().get(request.peer()).isEmpty()) {
                    result = S2CPlayerItemTransferPacket.Result.UNAVAILABLE;
                } else {
                    var sent = PlayerItemInventoryTransfer.send(player, request.peer(), request.requestId(), request.slots());
                    messages = List.of(preview(sent.message()));
                    if (sent.created()) notifyPeer = S2CPlayerItemTransferPacket.Operation.DELIVERY;
                }
            } else {
                messages = List.of(preview(PlayerItemInventoryTransfer.claim(player, request.peer(), request.messageId())));
                notifyPeer = S2CPlayerItemTransferPacket.Operation.UPDATE;
            }
        } catch (PlayerItemInventoryTransfer.InventoryFull full) {
            result = S2CPlayerItemTransferPacket.Result.INVENTORY_FULL;
        } catch (IllegalArgumentException | SecurityException | java.nio.file.NoSuchFileException invalid) {
            result = S2CPlayerItemTransferPacket.Result.INVALID_REQUEST;
        } catch (IOException | RuntimeException failure) {
            result = S2CPlayerItemTransferPacket.Result.ERROR;
        }
        PacketDistributor.sendToPlayer(player, new S2CPlayerItemTransferPacket(request.requestId(), request.peer(), op, result, messages));
        if (notifyPeer != null && target != null && NetworkRegistry.hasChannel(target.connection, S2CPlayerItemTransferPacket.TYPE.id())) {
            PacketDistributor.sendToPlayer(target, new S2CPlayerItemTransferPacket(null, player.getUUID(), notifyPeer, result, messages));
        }
    }

    private static boolean allowMutation(ServerPlayer player) {
        long now = System.nanoTime();
        Long last = LAST_MUTATION.get(player);
        if (last != null && now - last < 250_000_000L) return false;
        LAST_MUTATION.put(player, now);
        return true;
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
