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
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.ConversationArchivePage;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class ConversationTimelinePayloads {
    private static final Map<ServerPlayer, Long> lastRead = new WeakHashMap<>();
    private ConversationTimelinePayloads() {}

    public record Read(UUID id, Scope scope, Direction direction, long sequence, String target)
            implements CustomPacketPayload {
        public static final Type<Read> TYPE = typeOf("conversation_timeline_read");
        public static final StreamCodec<RegistryFriendlyByteBuf, Read> CODEC = StreamCodec.of((b, p) -> {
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
    public record MaidRow(Row row, boolean own, long time, Quote quoted, String emote, String localId) {}

    public record Result(UUID id, Status status, Data data) implements CustomPacketPayload {
        public static final Type<Result> TYPE = typeOf("conversation_timeline_result");
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((b, p) -> {
            b.writeUUID(p.id);
            b.writeEnum(p.status);
            switch (p.data) {
                case GroupWindow group -> {
                    b.writeEnum(Kind.GROUP);
                    GroupChatPayloads.writeGroup(b, group.group());
                    writeWindow(b, group.window(), GroupChatPayloads::writeTimelineMessage);
                    GroupChatPayloads.writeList(b, group.former(), ConversationArchive.PAGE_SIZE, GroupChatPayloads::writeMember);
                }
                case PlayerWindow player -> {
                    b.writeEnum(Kind.PLAYER);
                    writeWindow(b, player.window(), ConversationTimelinePayloads::writePlayer);
                }
                case MaidWindow maid -> {
                    b.writeEnum(Kind.MAID);
                    writeWindow(b, maid.window(), ConversationTimelinePayloads::writeMaid);
                }
                case null -> {}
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

        @Override public Type<Result> type() { return TYPE; }
    }

    public record MaidSent(String stableId, UUID requestId, Quote original) implements CustomPacketPayload {
        public static final Type<MaidSent> TYPE = typeOf("conversation_timeline_maid_sent");
        public static final StreamCodec<RegistryFriendlyByteBuf, MaidSent> CODEC = StreamCodec.of((b, p) -> {
            b.writeUtf(p.stableId, ConversationArchive.ID_LIMIT);
            b.writeUUID(p.requestId);
            ConversationArchivePayloads.writeQuote(b, p.original);
        }, b -> new MaidSent(b.readUtf(ConversationArchive.ID_LIMIT), b.readUUID(), ConversationArchivePayloads.readQuote(b)));
        @Override public Type<MaidSent> type() { return TYPE; }
    }

    static void register(PayloadRegistrar registrar) {
        var optional = registrar.optional();
        optional.playToServer(Read.TYPE, Read.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) read(player, packet);
        }));
        optional.playToClient(Result.TYPE, Result.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (FMLEnvironment.dist == Dist.CLIENT) ConversationArchivePage.receiveTimeline(packet);
        }));
        optional.playToClient(MaidSent.TYPE, MaidSent.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (FMLEnvironment.dist == Dist.CLIENT) ChatPage.receiveMaidSent(packet);
        }));
    }

    private static void read(ServerPlayer player, Read request) {
        if (!NetworkRegistry.hasChannel(player.connection, Result.TYPE.id())) return;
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

    private static <T> void writeWindow(RegistryFriendlyByteBuf b, Window<T> window,
                                        BiConsumer<RegistryFriendlyByteBuf, T> write) {
        b.writeBoolean(window.older());
        b.writeBoolean(window.newer());
        GroupChatPayloads.writeList(b, window.rows(), ConversationArchive.PAGE_SIZE, write);
    }

    private static <T> Window<T> readWindow(RegistryFriendlyByteBuf b, Function<RegistryFriendlyByteBuf, T> read) {
        boolean older = b.readBoolean(), newer = b.readBoolean();
        return new Window<>(GroupChatPayloads.readList(b, ConversationArchive.PAGE_SIZE, read), older, newer);
    }

    private enum PlayerType { TEXT, VOICE, IMAGE, ITEM }

    private static void writePlayer(RegistryFriendlyByteBuf b, PlayerTimelineEntry entry) {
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

    private static PlayerTimelineEntry readPlayer(RegistryFriendlyByteBuf b) {
        return switch (b.readEnum(PlayerType.class)) {
            case TEXT -> new PlayerTimelineEntry(S2CPlayerTextPacket.readMessage(b)
                    .withQuote(b.readNullable(buf -> ConversationArchivePayloads.readQuote(b))), null, null, null);
            case VOICE -> new PlayerTimelineEntry(null, S2CPlayerVoiceMessagePacket.readMessage(b), null, null);
            case IMAGE -> new PlayerTimelineEntry(null, null, S2CPlayerImageMessagePacket.readMessage(b), null);
            case ITEM -> new PlayerTimelineEntry(null, null, null, S2CPlayerItemTransferPacket.readMessage(b));
        };
    }

    private static void writeMaid(RegistryFriendlyByteBuf b, MaidRow entry) {
        ConversationArchivePayloads.writeRow(b, entry.row());
        b.writeBoolean(entry.own());
        b.writeLong(entry.time());
        b.writeNullable(entry.quoted(), (buf, quote) -> ConversationArchivePayloads.writeQuote(b, quote));
        b.writeNullable(entry.emote(), (buf, value) -> buf.writeUtf(value, 256));
        b.writeNullable(entry.localId(), (buf, value) -> buf.writeUtf(value, ConversationArchive.ID_LIMIT));
    }

    private static MaidRow readMaid(RegistryFriendlyByteBuf b) {
        return new MaidRow(ConversationArchivePayloads.readRow(b), b.readBoolean(), b.readLong(),
                b.readNullable(buf -> ConversationArchivePayloads.readQuote(b)), b.readNullable(buf -> buf.readUtf(256)),
                b.readNullable(buf -> buf.readUtf(ConversationArchive.ID_LIMIT)));
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> typeOf(String path) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", path));
    }
}
