package com.huhutalk.network;

import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.core.voice.PlayerCallSessions.Code;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** requestId is absent for unsolicited participant updates. */
public record S2CPlayerCallPacket(UUID requestId, Code code, PlayerCallState state) implements CustomPacketPayload {
    public S2CPlayerCallPacket { Objects.requireNonNull(code); }
    public static final Type<S2CPlayerCallPacket> TYPE = new Type<>(new ResourceLocation("huhutalk", "player_call_response"));
    public static final StreamCodec<FriendlyByteBuf, S2CPlayerCallPacket> STREAM_CODEC = StreamCodec.of((b,p) -> {
        b.writeBoolean(p.requestId != null); if (p.requestId != null) b.writeUUID(p.requestId);
        b.writeEnum(p.code); b.writeBoolean(p.state != null);
        if (p.state != null) { var s = p.state; b.writeUUID(s.callId()); b.writeLong(s.version()); b.writeUUID(s.caller().uuid()); b.writeUUID(s.recipient().uuid()); b.writeEnum(s.kind()); b.writeEnum(s.phase()); if (s.phase() == PlayerCallState.Phase.ENDED) b.writeEnum(s.endReason()); }
    }, b -> {
        UUID request = b.readBoolean() ? b.readUUID() : null; Code code = b.readEnum(Code.class);
        PlayerCallState state = null;
        if (b.readBoolean()) { UUID id = b.readUUID(); long version = b.readLong(); var caller = new PlayerIdentity(b.readUUID()); var recipient = new PlayerIdentity(b.readUUID()); var kind = b.readEnum(PlayerCallState.Kind.class); var phase = b.readEnum(PlayerCallState.Phase.class); var reason = phase == PlayerCallState.Phase.ENDED ? b.readEnum(PlayerCallState.EndReason.class) : null; state = new PlayerCallState(id, version, caller, recipient, kind, phase, reason); }
        return new S2CPlayerCallPacket(request, code, state);
    });
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
