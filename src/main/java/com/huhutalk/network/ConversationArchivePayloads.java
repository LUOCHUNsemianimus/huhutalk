// Adapted from HuhuTalk v1.2.2 (57cad05a3006612f51f9fc778e9b88cb1482deef), Apache-2.0.
// https://github.com/LUOCHUNsemianimus/huhutalk — see LICENSE and NOTICE.
package com.huhutalk.network;

import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Kind;
import com.huhutalk.common.chat.ConversationArchive.Page;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.common.chat.ConversationArchive.Row;
import com.huhutalk.common.chat.ConversationArchive.Scope;
import com.huhutalk.core.chat.PlayerTextMessageService;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.integration.maid.MaidConversationArchive;
import com.huhutalk.integration.maid.MaidModPresence;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.PayloadRegistrar;

public final class ConversationArchivePayloads {
    private static final Map<ServerPlayer, Long> lastRead = new WeakHashMap<>();

    private ConversationArchivePayloads() {}

    public enum Status { OK, UNAVAILABLE, BUSY, ERROR }

    public record Read(UUID id, Scope scope, String query, long before, String target) implements CustomPacketPayload {
        public static final Type<Read> TYPE = new Type<>(location("conversation_archive_read_v1"));
        public static final StreamCodec<FriendlyByteBuf, Read> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.id());
                    b.writeEnum(p.scope().kind());
                    b.writeUtf(p.scope().id(), ConversationArchive.ID_LIMIT);
                    b.writeUtf(p.query(), ConversationArchive.QUERY_LIMIT);
                    b.writeVarLong(p.before());
                    b.writeNullable(p.target(), (buf, id) -> buf.writeUtf(id, ConversationArchive.ID_LIMIT));
                }, b -> new Read(b.readUUID(), new Scope(b.readEnum(Kind.class), b.readUtf(ConversationArchive.ID_LIMIT)),
                        b.readUtf(ConversationArchive.QUERY_LIMIT), b.readVarLong(),
                        b.readNullable(buf -> buf.readUtf(ConversationArchive.ID_LIMIT))));

        public Read {
            if (before < 0 || query.length() > ConversationArchive.QUERY_LIMIT) {
                throw new IllegalArgumentException("Invalid archive query");
            }
            if (target != null) ConversationArchive.requireId(target);
        }

        @Override public Type<Read> type() { return TYPE; }

        public Page page(List<Row> authorizedRows) {
            if (target != null) return ConversationArchive.around(authorizedRows, target);
            return ConversationArchive.search(authorizedRows, query, before);
        }
    }

    public record Result(UUID id, Status status, Page page) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(location("conversation_archive_result_v1"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.id());
                    b.writeEnum(p.status());
                    b.writeVarLong(p.page().nextCursor());
                    GroupChatPayloads.writeList(b, p.page().rows(), ConversationArchive.PAGE_SIZE,
                            ConversationArchivePayloads::writeRow);
                }, b -> {
                    UUID id = b.readUUID();
                    Status status = b.readEnum(Status.class);
                    long cursor = b.readVarLong();
                    var rows = GroupChatPayloads.readList(b, ConversationArchive.PAGE_SIZE, ConversationArchivePayloads::readRow);
                    return new Result(id, status, new Page(rows, cursor));
                });

        @Override public Type<Result> type() { return TYPE; }
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(Read.TYPE, Read.CODEC, (request, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) read(player, request);
        }));
        registrar.playToClient(Result.TYPE, Result.CODEC);
    }

    private static void read(ServerPlayer player, Read request) {
        if (!ServerFeaturePayloads.isCurrentPlayer(player)) return;
        long now = System.nanoTime();
        Long last = lastRead.get(player);
        if (last != null && now - last < 150_000_000L) {
            PacketDistributor.sendToPlayer(player, failed(request, Status.BUSY));
            return;
        }
        lastRead.put(player, now);
        Result result;
        try {
            var rows = switch (request.scope().kind()) {
                case GROUP -> GroupChatService.archive(player, UUID.fromString(request.scope().id()));
                case PLAYER -> PlayerTextMessageService.archive(player, UUID.fromString(request.scope().id()));
                case MAID -> {
                    if (!MaidModPresence.isLoaded()) throw new SecurityException("Maid integration unavailable");
                    yield MaidConversationArchive.rows(player, request.scope().id());
                }
            };
            result = new Result(request.id(), Status.OK, request.page(rows));
        } catch (IllegalArgumentException | SecurityException denied) {
            result = failed(request, Status.UNAVAILABLE);
        } catch (IOException | com.huhutalk.core.archive.ArchiveException failure) {
            com.huhutalk.HuhuTalk.LOGGER.warn("Could not read conversation archive", failure);
            result = failed(request, Status.ERROR);
        }
        PacketDistributor.sendToPlayer(player, result);
    }

    private static Result failed(Read request, Status status) {
        return new Result(request.id(), status, new Page(List.of(), 0));
    }

    static void writeRow(FriendlyByteBuf b, Row row) {
        b.writeUtf(row.id(), ConversationArchive.ID_LIMIT);
        b.writeVarLong(row.sequence());
        b.writeUtf(row.author(), ConversationArchive.AUTHOR_LIMIT);
        b.writeUtf(row.text(), ConversationArchive.TEXT_LIMIT);
    }

    static Row readRow(FriendlyByteBuf b) {
        return new Row(b.readUtf(ConversationArchive.ID_LIMIT), b.readVarLong(),
                b.readUtf(ConversationArchive.AUTHOR_LIMIT), b.readUtf(ConversationArchive.TEXT_LIMIT));
    }

    static void writeQuote(FriendlyByteBuf b, Quote quote) {
        b.writeUtf(quote.id(), ConversationArchive.ID_LIMIT);
        b.writeVarLong(quote.sequence());
        b.writeUtf(quote.author(), ConversationArchive.AUTHOR_LIMIT);
        b.writeUtf(quote.preview(), ConversationArchive.PREVIEW_LIMIT);
    }

    static Quote readQuote(FriendlyByteBuf b) {
        return new Quote(b.readUtf(ConversationArchive.ID_LIMIT), b.readVarLong(),
                b.readUtf(ConversationArchive.AUTHOR_LIMIT), b.readUtf(ConversationArchive.PREVIEW_LIMIT));
    }

    private static ResourceLocation location(String path) {
        return new ResourceLocation("huhutalk", path);
    }
}
