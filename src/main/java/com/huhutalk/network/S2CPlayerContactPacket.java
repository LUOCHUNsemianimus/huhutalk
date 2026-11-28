package com.huhutalk.network;

import com.huhutalk.common.contact.PlayerContactProtocol.*;
import com.huhutalk.common.contact.PlayerContactProtocol;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record S2CPlayerContactPacket(UUID requestId, Kind kind, Status status, int page, boolean hasMore, UUID target, List<Entry> entries) implements CustomPacketPayload {
    public static final Type<S2CPlayerContactPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_contact_response"));
    public S2CPlayerContactPacket { entries = List.copyOf(entries); if (entries.size() > PlayerContactProtocol.PAGE_SIZE) throw new IllegalArgumentException("Too many contacts"); }
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CPlayerContactPacket> STREAM_CODEC = StreamCodec.of((b,p) -> {
        b.writeUUID(p.requestId); b.writeEnum(p.kind); b.writeEnum(p.status); b.writeInt(p.page); b.writeBoolean(p.hasMore); b.writeUUID(p.target); b.writeVarInt(p.entries.size());
        for (Entry e : p.entries) { b.writeUUID(e.id()); b.writeUtf(e.name(), PlayerContactProtocol.MAX_NAME); }
    }, b -> {
        UUID id=b.readUUID(); Kind kind=b.readEnum(Kind.class); Status status=b.readEnum(Status.class); int page=b.readInt(); boolean more=b.readBoolean(); UUID target=b.readUUID(); int count=b.readVarInt();
        if (count < 0 || count > PlayerContactProtocol.PAGE_SIZE) throw new IllegalArgumentException("Invalid contact count");
        List<Entry> entries=new ArrayList<>(count); for(int i=0;i<count;i++) entries.add(new Entry(b.readUUID(), b.readUtf(PlayerContactProtocol.MAX_NAME)));
        return new S2CPlayerContactPacket(id,kind,status,page,more,target,entries);
    });
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
