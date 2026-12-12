// Adapted from HuhuTalk v1.2.2 (57cad05a3006612f51f9fc778e9b88cb1482deef), Apache-2.0.
// https://github.com/LUOCHUNsemianimus/huhutalk — see LICENSE and NOTICE.
package com.huhutalk.network;

import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Direction;
import com.huhutalk.common.chat.ConversationArchive.Kind;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.common.chat.ConversationArchive.Row;
import com.huhutalk.common.chat.ConversationArchive.Scope;
import com.huhutalk.common.chat.ConversationArchive.Window;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.PlayerTimelineEntry;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.chat.PlayerTextMessageService;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.integration.maid.MaidConversationArchive;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.ConversationArchivePayloads.Status;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.PayloadRegistrar;

public final class ConversationTimelinePayloads {
    private static final Map<ServerPlayer, Long> lastRead = new WeakHashMap<>();
    private ConversationTimelinePayloads() {}

    public record Read(UUID id, Scope scope, Direction direction, long sequence, String target)
            implements CustomPacketPayload {
        public static final Type<Read> TYPE = typeOf("conversation_timeline_read_v1");
        public static final StreamCodec<FriendlyByteBuf, Read> CODEC = StreamCodec.of((b, p) -> {
            b.writeUUID(p.id);
            b.writeEnum(p.scope.kind());
            b.writeUtf(p.scope.id(), ConversationArchive.ID_LIMIT);
            b.writeEnum(p.direction);
            b.writeVarLong(p.sequence);
            b.writeNullable(p.target, (buf, value) -> buf.writeUtf(value, ConversationArchive.ID_LIMIT));
        }, b -> new Read(b.readUUID(), new Scope(b.readEnum(Kind.class), b.readUtf(ConversationArchive.ID_LIMIT)),
                b.readEnum(Direction.class), b.readVarLong(),
                b.readNullable(buf -> buf.readUtf(ConversationArchive.ID_LIMIT))));

        public Read {
            if (sequence < 0 || (direction == Direction.LATEST ? sequence != 0
                    : sequence == 0 && scope.kind() != Kind.MAID)
                    || (direction == Direction.AROUND) != (target != null)) {
                throw new IllegalArgumentException("Invalid timeline position");
            }
            if (target != null) ConversationArchive.requireId(target);
        }

        @Override public Type<Read> type() { return TYPE; }
    }

    public sealed interface Data permits GroupWindow, PlayerWindow, MaidWindow {}
    public record GroupWindow(GroupChat.Group group, Window<GroupChat.Message> window, java.util.List<GroupChat.Member> former) implements Data {}
    public record PlayerWindow(Window<PlayerTimelineEntry> window) implements Data {}
    public record MaidWindow(Window<MaidRow> window) implements Data {}
    public record MaidRow(Row row, boolean own, long time, Quote quoted, String emote, String localId,
                          java.util.List<String> assets) {
        public MaidRow {
            assets = java.util.List.copyOf(assets);
        }
    }

    public record Result(UUID id, Status status, Data data) implements CustomPacketPayload {
        public static final Type<Result> TYPE = typeOf("conversation_timeline_result_v1");
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((b, p) -> {
            b.writeUUID(p.id);
            b.writeEnum(p.status);
            if (p.data instanceof GroupWindow group) {
                b.writeEnum(Kind.GROUP);
                GroupChatPayloads.writeGroup(b, group.group());
                writeWindow(b, group.window(), GroupChatPayloads::writeTimelineMessage);
                GroupChatPayloads.writeList(b, group.former(), ConversationArchive.PAGE_SIZE, GroupChatPayloads::writeMember);
            } else if (p.data instanceof PlayerWindow player) {
                b.writeEnum(Kind.PLAYER);
                writeWindow(b, player.window(), ConversationTimelinePayloads::writePlayer);
            } else if (p.data instanceof MaidWindow maid) {
                b.writeEnum(Kind.MAID);
                writeWindow(b, maid.window(), ConversationTimelinePayloads::writeMaid);
            }
        }, b -> {
            UUID id = b.readUUID();
            Status status = b.readEnum(Status.class);
            Data data = status != Status.OK ? null : switch (b.readEnum(Kind.class)) {
                case GROUP -> new GroupWindow(GroupChatPayloads.readGroup(b),
                        readWindow(b, GroupChatPayloads::readTimelineMessage),
                        GroupChatPayloads.readList(b, ConversationArchive.PAGE_SIZE, GroupChatPayloads::readMember));
                case PLAYER -> new PlayerWindow(readWindow(b, ConversationTimelinePayloads::readPlayer));
                case MAID -> new MaidWindow(readWindow(b, ConversationTimelinePayloads::readMaid));
            };
            return new Result(id, status, data);
        });

        public Result {
            if ((status == Status.OK) != (data != null)) {
                throw new IllegalArgumentException("Invalid timeline result");
            }
        }

        @Override public Type<Result> type() { return TYPE; }
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(Read.TYPE, Read.CODEC, (request, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) read(player, request);
        }));
        registrar.playToClient(Result.TYPE, Result.CODEC);
        registrar.playToServer(ServerFeaturePayloads.MaidTimelineReady.TYPE,
                ServerFeaturePayloads.MaidTimelineReady.CODEC, (ready, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        ServerFeaturePayloads.registerMaidTimelineClient(player);
                    }
                }));
        registrar.playToClient(S2CMaidTimelineReplyPacket.TYPE, S2CMaidTimelineReplyPacket.CODEC);
    }

    private static void read(ServerPlayer player, Read request) {
        if (!ServerFeaturePayloads.isCurrentPlayer(player)) return;
        long now = System.nanoTime();
        Long previous = lastRead.get(player);
        if (previous != null && now - previous < 120_000_000L) {
            PacketDistributor.sendToPlayer(player, new Result(request.id(), Status.BUSY, null));
            return;
        }
        lastRead.put(player, now);
        Result result;
        try {
            var scope = request.scope;
            Data data = switch (scope.kind()) {
                case GROUP -> GroupChatService.timeline(player, UUID.fromString(scope.id()),
                        request.direction, request.sequence, request.target);
                case PLAYER -> new PlayerWindow(PlayerTextMessageService.timeline(player, UUID.fromString(scope.id()),
                        request.direction, request.sequence, request.target));
                case MAID -> {
                    if (!MaidModPresence.isLoaded()) throw new SecurityException("Maid integration unavailable");
                    yield new MaidWindow(MaidConversationArchive.timeline(player, scope.id(),
                            request.direction, request.sequence, request.target));
                }
            };
            result = new Result(request.id(), Status.OK, data);
        } catch (IllegalArgumentException | SecurityException denied) {
            result = new Result(request.id(), Status.UNAVAILABLE, null);
        } catch (IOException | ArchiveException failure) {
            com.huhutalk.HuhuTalk.LOGGER.warn("Could not read conversation timeline", failure);
            result = new Result(request.id(), Status.ERROR, null);
        }
        PacketDistributor.sendToPlayer(player, result);
    }

    private static <T> void writeWindow(FriendlyByteBuf b, Window<T> window,
                                        BiConsumer<FriendlyByteBuf, T> write) {
        b.writeBoolean(window.older());
        b.writeBoolean(window.newer());
        GroupChatPayloads.writeList(b, window.rows(), ConversationArchive.PAGE_SIZE, write);
    }

    private static <T> Window<T> readWindow(FriendlyByteBuf b, Function<FriendlyByteBuf, T> read) {
        boolean older = b.readBoolean(), newer = b.readBoolean();
        return new Window<>(GroupChatPayloads.readList(b, ConversationArchive.PAGE_SIZE, read), older, newer);
    }

    private enum PlayerType { TEXT, VOICE, IMAGE, ITEM }

    private static void writePlayer(FriendlyByteBuf b, PlayerTimelineEntry entry) {
        if (entry.text() != null) {
            b.writeEnum(PlayerType.TEXT);
            S2CPlayerTextPacket.writeMessage(b, entry.text());
            b.writeNullable(entry.text().quote(), (buf, quote) -> ConversationArchivePayloads.writeQuote(b, quote));
        } else if (entry.voice() != null) {
            b.writeEnum(PlayerType.VOICE);
            S2CPlayerVoiceMessagePacket.writeMessage(b, entry.voice());
        } else if (entry.image() != null) {
            b.writeEnum(PlayerType.IMAGE);
            S2CPlayerImageMessagePacket.writeMessage(b, entry.image());
        } else {
            b.writeEnum(PlayerType.ITEM);
            S2CPlayerItemTransferPacket.writeMessage(b, entry.item());
        }
    }

    private static PlayerTimelineEntry readPlayer(FriendlyByteBuf b) {
        return switch (b.readEnum(PlayerType.class)) {
            case TEXT -> new PlayerTimelineEntry(S2CPlayerTextPacket.readMessage(b)
                    .withQuote(b.readNullable(buf -> ConversationArchivePayloads.readQuote(b))), null, null, null);
            case VOICE -> new PlayerTimelineEntry(null, S2CPlayerVoiceMessagePacket.readMessage(b), null, null);
            case IMAGE -> new PlayerTimelineEntry(null, null, S2CPlayerImageMessagePacket.readMessage(b), null);
            case ITEM -> new PlayerTimelineEntry(null, null, null, S2CPlayerItemTransferPacket.readMessage(b));
        };
    }

    private static void writeMaid(FriendlyByteBuf b, MaidRow entry) {
        ConversationArchivePayloads.writeRow(b, entry.row());
        b.writeBoolean(entry.own());
        b.writeLong(entry.time());
        b.writeNullable(entry.quoted(), (buf, quote) -> ConversationArchivePayloads.writeQuote(b, quote));
        b.writeNullable(entry.emote(), (buf, value) -> buf.writeUtf(value, 256));
        b.writeNullable(entry.localId(), (buf, value) -> buf.writeUtf(value, ConversationArchive.ID_LIMIT));
        GroupChatPayloads.writeList(b, entry.assets(), com.huhutalk.core.archive.ArchiveHistoryRecord.MAX_ATTACHMENT_REFS,
                (buf, hash) -> buf.writeUtf(hash, 64));
    }

    private static MaidRow readMaid(FriendlyByteBuf b) {
        return new MaidRow(ConversationArchivePayloads.readRow(b), b.readBoolean(), b.readLong(),
                b.readNullable(buf -> ConversationArchivePayloads.readQuote(b)), b.readNullable(buf -> buf.readUtf(256)),
                b.readNullable(buf -> buf.readUtf(ConversationArchive.ID_LIMIT)),
                GroupChatPayloads.readList(b, com.huhutalk.core.archive.ArchiveHistoryRecord.MAX_ATTACHMENT_REFS,
                        buf -> buf.readUtf(64)));
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> typeOf(String path) {
        return new CustomPacketPayload.Type<>(new ResourceLocation("huhutalk", path));
    }
}
