package com.huhutalk.network;

import com.google.gson.Gson;
import com.huhutalk.common.voice.VoiceCallCues;
import com.huhutalk.common.voice.VoiceCallText;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.List;
import java.util.UUID;

/** Optional side channel; never changes the legacy voice call packet schema. */
public record S2CVoiceCallCuesPacket(String json) implements CustomPacketPayload {
    public static final Type<S2CVoiceCallCuesPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "voice_call_cues"));
    private static final Gson GSON = new Gson();
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CVoiceCallCuesPacket> STREAM_CODEC =
            StreamCodec.composite(ByteBufCodecs.stringUtf8(16384), S2CVoiceCallCuesPacket::json, S2CVoiceCallCuesPacket::new);
    public record Data(UUID callId, int turn, int part, String messageId, String hash, int textLength, List<VoiceCallCues.Cue> cues) {}
    public S2CVoiceCallCuesPacket {
        if (json == null || json.length() > 16384) throw new IllegalArgumentException("invalid cues packet");
        validate(GSON.fromJson(json, Data.class));
    }
    public static S2CVoiceCallCuesPacket create(Data data) { validate(data); return new S2CVoiceCallCuesPacket(GSON.toJson(data)); }
    public Data data() { return validate(GSON.fromJson(json, Data.class)); }
    private static Data validate(Data data) {
        if (data == null || data.callId() == null || data.turn() < 0 || data.part() < 0
                || data.messageId() == null || !data.messageId().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
                || data.hash() == null || !data.hash().matches("[0-9a-f]{64}")
                || data.textLength() < 0 || data.textLength() > VoiceCallText.MAX_PIECE_CHARS
                || data.cues() == null || data.cues().size() > VoiceCallCues.MAX_CUES)
            throw new IllegalArgumentException("invalid cues data");
        for (var cue : data.cues()) if (cue == null || cue.action() == null || cue.start() < 0 || cue.end() < cue.start() || cue.end() > data.textLength())
            throw new IllegalArgumentException("invalid cue");
        return new Data(data.callId(), data.turn(), data.part(), data.messageId(), data.hash(), data.textLength(), List.copyOf(data.cues()));
    }
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
