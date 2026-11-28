package com.huhutalk.network;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record S2CPlayerConversationListPacket(UUID requestId, boolean success, List<Entry> entries) implements CustomPacketPayload {
    public record Entry(UUID peer, String name) {
        public Entry { Objects.requireNonNull(peer); Objects.requireNonNull(name); if (name.length() > 16) throw new IllegalArgumentException("Name too long"); }
    }
    public S2CPlayerConversationListPacket {
        Objects.requireNonNull(requestId); entries = List.copyOf(entries);
        if (entries.size() > 20 || (!success && !entries.isEmpty())) throw new IllegalArgumentException("Invalid page");
    }
    public static final Type<S2CPlayerConversationListPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_conversation_list"));
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CPlayerConversationListPacket> STREAM_CODEC = StreamCodec.of((b, p) -> {
        b.writeUUID(p.requestId); b.writeBoolean(p.success); b.writeVarInt(p.entries.size());
        for (Entry entry : p.entries) { b.writeUUID(entry.peer); b.writeUtf(entry.name, 16); }
    }, b -> {
        UUID request = b.readUUID(); boolean success = b.readBoolean(); int count = b.readVarInt();
        if (count < 0 || count > 20) throw new IllegalArgumentException("Invalid count");
        List<Entry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) entries.add(new Entry(b.readUUID(), b.readUtf(16)));
        return new S2CPlayerConversationListPacket(request, success, entries);
    });
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
