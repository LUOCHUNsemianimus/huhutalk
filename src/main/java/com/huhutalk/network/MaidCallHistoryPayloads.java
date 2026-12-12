package com.huhutalk.network;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.core.archive.ArchiveAccess;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.IPayloadContext;
import com.huhutalk.network.transport.StreamCodec;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

public final class MaidCallHistoryPayloads {
    private static final int PAGE_SIZE = 64;
    private static final int MAX_ID_LENGTH = 128;
    private static final int MAX_DURATION_LENGTH = 24;

    private MaidCallHistoryPayloads() {}

    public record Entry(String id, long gameTime, boolean own, String duration) {
        private void write(FriendlyByteBuf buffer) {
            buffer.writeUtf(id, MAX_ID_LENGTH);
            buffer.writeLong(gameTime);
            buffer.writeBoolean(own);
            buffer.writeUtf(duration, MAX_DURATION_LENGTH);
        }

        private static Entry read(FriendlyByteBuf buffer) {
            return new Entry(buffer.readUtf(MAX_ID_LENGTH), buffer.readLong(), buffer.readBoolean(),
                    buffer.readUtf(MAX_DURATION_LENGTH));
        }
    }

    public record Request(String maidId) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation(HuhuTalk.MOD_ID, "maid_call_history_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (buffer, value) -> buffer.writeUtf(value.maidId(), MAX_ID_LENGTH),
                buffer -> new Request(buffer.readUtf(MAX_ID_LENGTH)));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(String maidId, List<Entry> entries) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation(HuhuTalk.MOD_ID, "maid_call_history"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of(
                (buffer, value) -> {
                    buffer.writeUtf(value.maidId(), MAX_ID_LENGTH);
                    buffer.writeCollection(value.entries(), (out, entry) -> entry.write(out));
                },
                buffer -> new Result(buffer.readUtf(MAX_ID_LENGTH),
                        buffer.readCollection(FriendlyByteBuf.limitValue(ArrayList::new, PAGE_SIZE), Entry::read)));

        public Result {
            entries = List.copyOf(entries);
        }

        @Override public Type<Result> type() { return TYPE; }
    }

    public static void handle(Request request, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player) || player.getServer() == null) return;
            var server = player.getServer();
            if (!C2SRequestArchiveHistoryPacket.tryAcquire(player.getUUID(), server.getTickCount())) return;
            try {
                if (!ArchiveAccess.mayRead(server, player, request.maidId())) return;
                ArchiveService.snapshot(server, player.getUUID(), request.maidId()).ifPresent(snapshot ->
                        context.reply(new Result(request.maidId(), recentEntries(snapshot.records()))));
            } catch (ArchiveException exception) {
                HuhuTalk.LOGGER.debug("Maid call history unavailable for {}: {}", player.getUUID(), exception.getMessage());
            }
        });
    }

    static List<Entry> recentEntries(List<ArchiveRecord> records) {
        return records.stream()
                .filter(record -> record.source() == ArchiveSource.VIDEO_CALL_SUMMARY)
                .filter(record -> record.role() == ArchiveRole.MAID || record.role() == ArchiveRole.PLAYER)
                .filter(record -> record.messageId().startsWith(ConversationArchive.VIDEO_CALL_SUMMARY_PREFIX))
                .sorted(Comparator.comparingLong(ArchiveRecord::sequence).reversed())
                .limit(PAGE_SIZE)
                .map(MaidCallHistoryPayloads::entry)
                .toList();
    }

    public static Entry entry(ArchiveRecord record) {
        return new Entry(record.messageId(), record.originGameTime(), record.role() == ArchiveRole.PLAYER, record.text());
    }
}
