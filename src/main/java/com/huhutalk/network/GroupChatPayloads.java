package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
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

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;

public final class GroupChatPayloads {
    private static final int ATTACHMENT_TAIL = 127;
    private static final int QUOTE_TAIL = 126;
    private GroupChatPayloads() {}

    public enum Action {
        LIST, CANDIDATES, CREATE, ADD_MAIDS, HISTORY, SEND, SCHEDULING, UPDATE_SCHEDULING,
        INBOX, CONTACTS, CREATE_FROM_CONTACTS, NEARBY_OPEN, NEARBY_JOIN, NEARBY_FINISH,
        OPTIONS, SET_MUTED, CLEAR_HISTORY, INVITE_CANDIDATES, INVITE, LEAVE, KICK, SEND_MENTIONS,
        RENAME, SET_NICKNAME, SEND_QUOTE
    }
    public enum Status { OK, DENIED, INVALID, CONFLICT, ERROR, BUSY }

    /** Sender and maid owner are intentionally absent. */
    public record Request(UUID id, Action action, UUID group, long cursor, String text, List<Actor> selected,
                          Scheduling expected, Scheduling scheduling, List<Mention> mentions, String quoteId)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_chat_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC =
                StreamCodec.of(Request::write, Request::read);

        @Override public Type<Request> type() { return TYPE; }

        public Request(UUID id, Action action, UUID group, long cursor, String text, List<Actor> selected) {
            this(id, action, group, cursor, text, selected, null, null);
        }

        public Request(UUID id, Action action, UUID group, long cursor, String text, List<Actor> selected,
                       Scheduling expected, Scheduling scheduling) {
            this(id, action, group, cursor, text, selected, expected, scheduling, List.of());
        }

        public Request(UUID id, Action action, UUID group, long cursor, String text, List<Actor> selected,
                       Scheduling expected, Scheduling scheduling, List<Mention> mentions) {
            this(id, action, group, cursor, text, selected, expected, scheduling, mentions, null);
        }

        private boolean isOptionsAction() {
            return action.ordinal() >= Action.OPTIONS.ordinal() && !isNameAction();
        }

        private boolean isNameAction() {
            return action == Action.RENAME || action == Action.SET_NICKNAME;
        }

        public CustomPacketPayload payload() {
            if (isNameAction()) return new NameRequest(this);
            if (isOptionsAction()) return new OptionsRequest(this);
            if (isScheduling()) return new SchedulingRequest(this);
            return isInboxAction() ? new InboxRequest(this) : this;
        }

        private boolean isInboxAction() {
            return action.ordinal() >= Action.INBOX.ordinal() && action.ordinal() < Action.OPTIONS.ordinal();
        }

        private boolean isScheduling() {
            return action == Action.SCHEDULING || action == Action.UPDATE_SCHEDULING;
        }

        private static void write(RegistryFriendlyByteBuf buf, Request packet) {
            buf.writeUUID(packet.id);
            buf.writeEnum(packet.action);
            switch (packet.action) {
                case LIST, INBOX -> writeId(buf, packet.group);
                case CONTACTS -> buf.writeVarLong(packet.cursor);
                case NEARBY_OPEN, NEARBY_JOIN, NEARBY_FINISH -> buf.writeUtf(packet.text, 4);
                case CANDIDATES -> {
                    writeId(buf, packet.group);
                    buf.writeVarLong(packet.cursor);
                }
                case CREATE, CREATE_FROM_CONTACTS -> {
                    buf.writeUtf(packet.text, GroupChat.MAX_NAME);
                    writeSelected(buf, packet.selected);
                }
                case ADD_MAIDS, INVITE, KICK -> {
                    buf.writeUUID(packet.group);
                    writeSelected(buf, packet.selected);
                }
                case HISTORY, INVITE_CANDIDATES, CLEAR_HISTORY -> {
                    buf.writeUUID(packet.group);
                    buf.writeVarLong(packet.cursor);
                }
                case OPTIONS, LEAVE -> buf.writeUUID(packet.group);
                case RENAME, SET_NICKNAME -> {
                    buf.writeUUID(packet.group);
                    buf.writeUtf(packet.text, GroupChat.MAX_NAME);
                }
                case SET_MUTED -> {
                    buf.writeUUID(packet.group);
                    buf.writeVarLong(packet.cursor);
                }
                case SEND, SEND_MENTIONS, SEND_QUOTE -> {
                    buf.writeUUID(packet.group);
                    buf.writeUtf(packet.text, GroupChat.MAX_TEXT);
                    if (packet.action != Action.SEND) {
                        writeList(buf, packet.mentions, GroupChat.MAX_MENTIONS, (b, mention) -> {
                            writeActor(b, mention.target());
                            b.writeVarInt(mention.start());
                        });
                    }
                    if (packet.action == Action.SEND_QUOTE) {
                        buf.writeUtf(packet.quoteId, com.huhutalk.common.chat.ConversationArchive.ID_LIMIT);
                    }
                }
                case SCHEDULING -> buf.writeUUID(packet.group);
                case UPDATE_SCHEDULING -> {
                    buf.writeUUID(packet.group);
                    writeScheduling(buf, packet.expected);
                    writeScheduling(buf, packet.scheduling);
                }
            }
        }

        private static Request read(RegistryFriendlyByteBuf buf) {
            UUID id = buf.readUUID();
            Action action = buf.readEnum(Action.class);
            Request request = switch (action) {
                case LIST, INBOX -> new Request(id, action, readId(buf), 0, "", List.of());
                case CONTACTS -> new Request(id, action, null, buf.readVarLong(), "", List.of());
                case NEARBY_OPEN, NEARBY_JOIN, NEARBY_FINISH ->
                        new Request(id, action, null, 0, buf.readUtf(4), List.of());
                case CANDIDATES -> new Request(id, action, readId(buf), buf.readVarLong(), "", List.of());
                case CREATE, CREATE_FROM_CONTACTS ->
                        new Request(id, action, null, 0, buf.readUtf(GroupChat.MAX_NAME), readSelected(buf));
                case ADD_MAIDS, INVITE, KICK -> new Request(id, action, buf.readUUID(), 0, "", readSelected(buf));
                case HISTORY, INVITE_CANDIDATES, SET_MUTED, CLEAR_HISTORY -> new Request(id, action, buf.readUUID(), buf.readVarLong(), "", List.of());
                case SEND -> new Request(id, action, buf.readUUID(), 0, buf.readUtf(GroupChat.MAX_TEXT), List.of());
                case SEND_MENTIONS, SEND_QUOTE -> {
                    UUID group = buf.readUUID();
                    String text = buf.readUtf(GroupChat.MAX_TEXT);
                    var mentions = readList(buf, GroupChat.MAX_MENTIONS, b -> new Mention(readActor(b), b.readVarInt()));
                    String quote = action == Action.SEND_QUOTE
                            ? buf.readUtf(com.huhutalk.common.chat.ConversationArchive.ID_LIMIT) : null;
                    yield new Request(id, action, group, 0, text, List.of(), null, null, mentions, quote);
                }
                case SCHEDULING, OPTIONS, LEAVE -> new Request(id, action, buf.readUUID(), 0, "", List.of());
                case RENAME, SET_NICKNAME ->
                        new Request(id, action, buf.readUUID(), 0, buf.readUtf(GroupChat.MAX_NAME), List.of());
                case UPDATE_SCHEDULING -> new Request(id, action, buf.readUUID(), 0, "", List.of(),
                        readScheduling(buf), readScheduling(buf));
            };
            if (buf.isReadable()) throw new IllegalArgumentException("Unexpected group chat request data");
            return request;
        }

        private static void writeSelected(RegistryFriendlyByteBuf buf, List<Actor> selected) {
            writeList(buf, selected, GroupChat.MAX_MEMBERS - 1, GroupChatPayloads::writeActor);
        }

        private static List<Actor> readSelected(RegistryFriendlyByteBuf buf) {
            return readList(buf, GroupChat.MAX_MEMBERS - 1, GroupChatPayloads::readActor);
        }
    }

    public record InboxRequest(Request request) implements CustomPacketPayload {
        public static final Type<InboxRequest> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_inbox_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, InboxRequest> CODEC =
                StreamCodec.of((b, p) -> Request.CODEC.encode(b, p.request),
                        b -> new InboxRequest(Request.CODEC.decode(b)));

        public InboxRequest {
            if (!request.isInboxAction()) throw new IllegalArgumentException("Invalid group inbox action");
        }

        @Override public Type<InboxRequest> type() { return TYPE; }
    }

    public record Summary(Group group, Message latest, long activity, int unread) {}

    public record InboxResponse(UUID request, List<Summary> summaries, boolean more) implements CustomPacketPayload {
        public static final Type<InboxResponse> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_inbox_response"));
        public static final StreamCodec<RegistryFriendlyByteBuf, InboxResponse> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.request);
                    writeList(b, p.summaries, GroupChat.PAGE_SIZE, (buf, row) -> {
                        writeGroup(buf, row.group);
                        buf.writeBoolean(row.latest != null);
                        if (row.latest != null) writeMessage(buf, row.latest);
                        buf.writeLong(row.activity);
                        buf.writeVarInt(row.unread);
                    });
                    b.writeBoolean(p.more);
                    writeAttachments(b, p.summaries.stream().map(Summary::latest).toList());
                }, InboxResponse::read);

        private static InboxResponse read(RegistryFriendlyByteBuf b) {
            UUID request = b.readUUID();
            var rows = readList(b, GroupChat.PAGE_SIZE, buf ->
                    new Summary(readGroup(buf), buf.readBoolean() ? readMessage(buf) : null,
                            buf.readLong(), buf.readVarInt()));
            boolean more = b.readBoolean();
            if (!b.isReadable()) return new InboxResponse(request, rows, more);
            var messages = readAttachments(b, rows.stream().map(Summary::latest).toList());
            if (b.isReadable()) throw new IllegalArgumentException("Unexpected group inbox attachment data");
            var restored = new ArrayList<Summary>(rows.size());
            for (int i = 0; i < rows.size(); i++) {
                var row = rows.get(i);
                restored.add(new Summary(row.group, messages.get(i), row.activity, row.unread));
            }
            return new InboxResponse(request, List.copyOf(restored), more);
        }

        @Override public Type<InboxResponse> type() { return TYPE; }
    }

    /** Dedicated optional channel advertises scheduling support to phone clients. */
    public record SchedulingRequest(Request request) implements CustomPacketPayload {
        public static final Type<SchedulingRequest> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_scheduling_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SchedulingRequest> CODEC =
                StreamCodec.of((b, p) -> Request.CODEC.encode(b, p.request),
                        b -> new SchedulingRequest(Request.CODEC.decode(b)));

        public SchedulingRequest {
            if (!request.isScheduling()) {
                throw new IllegalArgumentException("Invalid group scheduling action");
            }
        }

        @Override public Type<SchedulingRequest> type() { return TYPE; }
    }

    public record OptionsRequest(Request request) implements CustomPacketPayload {
        public static final Type<OptionsRequest> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_options_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, OptionsRequest> CODEC =
                StreamCodec.of((b, p) -> Request.CODEC.encode(b, p.request),
                        b -> new OptionsRequest(Request.CODEC.decode(b)));

        public OptionsRequest {
            if (!request.isOptionsAction()) throw new IllegalArgumentException("Invalid group options action");
        }

        @Override public Type<OptionsRequest> type() { return TYPE; }
    }

    public record NameRequest(Request request) implements CustomPacketPayload {
        public static final Type<NameRequest> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_name_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, NameRequest> CODEC =
                StreamCodec.of((b, p) -> Request.CODEC.encode(b, p.request),
                        b -> new NameRequest(Request.CODEC.decode(b)));

        public NameRequest {
            if (!request.isNameAction()) throw new IllegalArgumentException("Invalid group name action");
        }

        @Override public Type<NameRequest> type() { return TYPE; }
    }

    public enum Notice { NONE, NORMAL, MENTION }

    /** Recipient-specific state. Current membership and history still use the existing response format. */
    public record OptionsUpdate(UUID group, long clearedThrough, long latest, boolean muted, boolean removed,
                                Notice notice, List<Member> former) implements CustomPacketPayload {
        public static final Type<OptionsUpdate> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_options_update"));
        public static final StreamCodec<RegistryFriendlyByteBuf, OptionsUpdate> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.group);
                    b.writeVarLong(p.clearedThrough);
                    b.writeVarLong(p.latest);
                    b.writeBoolean(p.muted);
                    b.writeBoolean(p.removed);
                    b.writeEnum(p.notice);
                    writeList(b, p.former, GroupChat.PAGE_SIZE, GroupChatPayloads::writeMember);
                }, b -> new OptionsUpdate(b.readUUID(), b.readVarLong(), b.readVarLong(), b.readBoolean(), b.readBoolean(),
                        b.readEnum(Notice.class), readList(b, GroupChat.PAGE_SIZE, GroupChatPayloads::readMember)));

        @Override public Type<OptionsUpdate> type() { return TYPE; }
    }

    /** A null request ID denotes a server-initiated delivery to current player members. */
    public record Response(UUID request, Status status, List<Group> groups, List<Member> candidates,
                           List<Message> messages, boolean more, Scheduling scheduling) implements CustomPacketPayload {
        public static final Type<Response> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_chat_response"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Response> CODEC = StreamCodec.of(
                (b, p) -> {
                    writeId(b, p.request);
                    b.writeEnum(p.status);
                    writeList(b, p.groups, GroupChat.PAGE_SIZE, GroupChatPayloads::writeGroup);
                    writeList(b, p.candidates, GroupChat.PAGE_SIZE, GroupChatPayloads::writeMember);
                    writeList(b, p.messages, GroupChat.PAGE_SIZE, GroupChatPayloads::writeMessage);
                    b.writeBoolean(p.more);
                    if (p.scheduling != null) writeScheduling(b, p.scheduling);
                    writeAttachments(b, p.messages);
                    writeQuotes(b, p.messages);
                }, b -> {
                    UUID request = readId(b);
                    Status status = b.readEnum(Status.class);
                    var groups = readList(b, GroupChat.PAGE_SIZE, GroupChatPayloads::readGroup);
                    var candidates = readList(b, GroupChat.PAGE_SIZE, GroupChatPayloads::readMember);
                    var messages = readList(b, GroupChat.PAGE_SIZE, GroupChatPayloads::readMessage);
                    boolean more = b.readBoolean();
                    Scheduling scheduling = b.isReadable() && b.getUnsignedByte(b.readerIndex()) < QUOTE_TAIL
                            ? readScheduling(b) : null;
                    if (b.isReadable() && b.getUnsignedByte(b.readerIndex()) == ATTACHMENT_TAIL) {
                        messages = readAttachments(b, messages);
                    }
                    if (b.isReadable()) messages = readQuotes(b, messages);
                    return new Response(request, status, groups, candidates, messages, more, scheduling);
                });

        public Response(UUID request, Status status, List<Group> groups, List<Member> candidates,
                        List<Message> messages, boolean more) {
            this(request, status, groups, candidates, messages, more, null);
        }

        @Override public Type<Response> type() { return TYPE; }
    }

    /** Client acknowledges the last message shown in the open chat. The server echoes persisted receipts. */
    public record ReadThrough(UUID group, long sequence) implements CustomPacketPayload {
        public static final Type<ReadThrough> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_chat_read"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ReadThrough> CODEC = StreamCodec.of(
                (buf, p) -> { buf.writeUUID(p.group); buf.writeVarLong(p.sequence); },
                buf -> new ReadThrough(buf.readUUID(), buf.readVarLong()));
        @Override public Type<ReadThrough> type() { return TYPE; }
    }

    /** Sent to the addressed player only. Rendering uses the nearby maid's local world-space bubble. */
    public record Reminder(int maidEntity, UUID maidUuid, UUID group, long sequence, String groupName)
            implements CustomPacketPayload {
        public static final Type<Reminder> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_chat_reminder"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Reminder> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.maidEntity);
                    buf.writeUUID(p.maidUuid);
                    buf.writeUUID(p.group);
                    buf.writeVarLong(p.sequence);
                    buf.writeUtf(p.groupName, GroupChat.MAX_NAME);
                },
                buf -> new Reminder(buf.readVarInt(), buf.readUUID(), buf.readUUID(), buf.readVarLong(),
                        buf.readUtf(GroupChat.MAX_NAME)));
        @Override public Type<Reminder> type() { return TYPE; }
    }

    public static void register(PayloadRegistrar registrar) {
        var optional = registrar.optional();
        GroupSpaceForwardPayloads.register(registrar);
        GroupAutonomyPayloads.register(registrar);
        GroupTextSchedulingPayloads.register(registrar);
        GoalControlPayloads.register(optional);
        GroupItemPayloads.register(optional);
        GroupQuickSetupPayloads.register(optional);
        GroupMediaPayloads.register(optional);
        optional.playBidirectional(ReadThrough.TYPE, ReadThrough.CODEC, (packet, context) -> {
            var player = context.player();
            context.enqueueWork(() -> {
                if (player instanceof ServerPlayer serverPlayer) {
                    if (GroupChatService.markRead(serverPlayer, packet.group(), packet.sequence())) {
                        PacketDistributor.sendToPlayer(serverPlayer, packet);
                    }
                } else if (FMLEnvironment.dist == Dist.CLIENT) {
                    GroupChatPage.receiveRead(packet, player);
                }
            });
        });
        optional.playToClient(Reminder.TYPE, Reminder.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT && MaidModPresence.isLoaded()) {
                var player = context.player();
                context.enqueueWork(() -> MaidGroupChatMembers.showReminder(player, packet));
            }
        });
        optional.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && !packet.isScheduling() && !packet.isInboxAction()
                    && !packet.isOptionsAction() && !packet.isNameAction()) {
                GroupChatService.handle(player, packet);
            }
        }));
        optional.playToServer(InboxRequest.TYPE, InboxRequest.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) GroupChatService.handle(player, packet.request());
        }));
        optional.playToClient(InboxResponse.TYPE, InboxResponse.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupInboxClient.receive(packet, player));
            }
        });
        optional.playToServer(OptionsRequest.TYPE, OptionsRequest.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && NetworkRegistry.hasChannel(player.connection, OptionsUpdate.TYPE.id())) {
                GroupChatService.handle(player, packet.request());
            }
        }));
        optional.playToClient(OptionsUpdate.TYPE, OptionsUpdate.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupChatPage.receiveOptions(packet, player));
            }
        });
        optional.playToServer(NameRequest.TYPE, NameRequest.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) GroupChatService.handle(player, packet.request());
        }));
        optional.playToServer(SchedulingRequest.TYPE, SchedulingRequest.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) GroupChatService.handle(player, packet.request());
        }));
        optional.playToClient(Response.TYPE, Response.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupChatPage.receive(packet, player));
            }
        });
    }

    private static void writeScheduling(RegistryFriendlyByteBuf b, Scheduling settings) {
        b.writeBoolean(settings.opening());
        b.writeByte(settings.playerRounds());
        b.writeByte(settings.autonomousRounds());
    }

    private static Scheduling readScheduling(RegistryFriendlyByteBuf b) {
        return new Scheduling(b.readBoolean(), b.readUnsignedByte(), b.readUnsignedByte());
    }

    private static void writeId(RegistryFriendlyByteBuf b, UUID id) {
        b.writeBoolean(id != null);
        if (id != null) b.writeUUID(id);
    }

    private static UUID readId(RegistryFriendlyByteBuf b) {
        return b.readBoolean() ? b.readUUID() : null;
    }

    static void writeActor(RegistryFriendlyByteBuf b, Actor actor) {
        b.writeEnum(actor.kind());
        b.writeUUID(actor.id());
    }

    static Actor readActor(RegistryFriendlyByteBuf b) {
        return new Actor(b.readEnum(Kind.class), b.readUUID());
    }

    static void writeMember(RegistryFriendlyByteBuf b, Member member) {
        writeActor(b, member.actor());
        b.writeUtf(member.name(), GroupChat.MAX_NAME);
        writeId(b, member.owner());
    }

    static Member readMember(RegistryFriendlyByteBuf b) {
        return new Member(readActor(b), b.readUtf(GroupChat.MAX_NAME), readId(b));
    }

    static void writeGroup(RegistryFriendlyByteBuf b, Group group) {
        b.writeUUID(group.id());
        b.writeUtf(group.name(), GroupChat.MAX_NAME);
        writeList(b, group.members(), GroupChat.MAX_MEMBERS, GroupChatPayloads::writeMember);
    }

    static Group readGroup(RegistryFriendlyByteBuf b) {
        return new Group(b.readUUID(), b.readUtf(GroupChat.MAX_NAME),
                readList(b, GroupChat.MAX_MEMBERS, GroupChatPayloads::readMember));
    }

    static void writeTimelineMessage(RegistryFriendlyByteBuf b, Message message) {
        b.writeVarLong(message.replyTurn() == null ? message.sequence() : -message.sequence());
        writeActor(b, message.sender());
        b.writeUtf(message.text(), GroupChat.MAX_TEXT);
        b.writeLong(message.timestampMillis());
        b.writeEnum(message.type());
        writeId(b, message.attachment());
        b.writeNullable(message.quote(), (buf, quote) -> ConversationArchivePayloads.writeQuote(b, quote));
        if (message.replyTurn() != null) b.writeUUID(message.replyTurn());
    }

    static Message readTimelineMessage(RegistryFriendlyByteBuf b) {
        long position = b.readVarLong();
        return new Message(Math.abs(position), readActor(b), b.readUtf(GroupChat.MAX_TEXT), b.readLong(),
                b.readEnum(MessageType.class), readId(b), b.readNullable(buf -> ConversationArchivePayloads.readQuote(b)),
                position < 0 ? b.readUUID() : null);
    }

    private static void writeMessage(RegistryFriendlyByteBuf b, Message message) {
        b.writeVarLong(message.replyTurn() == null ? message.sequence() : -message.sequence());
        writeActor(b, message.sender());
        b.writeUtf(message.text().isBlank() ? legacyMessage(message).text() : message.text(), GroupChat.MAX_TEXT);
        b.writeLong(message.timestampMillis());
        if (message.replyTurn() != null) b.writeUUID(message.replyTurn());
    }

    private static Message readMessage(RegistryFriendlyByteBuf b) {
        long position = b.readVarLong();
        return new Message(Math.abs(position), readActor(b), b.readUtf(GroupChat.MAX_TEXT), b.readLong(),
                MessageType.TEXT, null, null, position < 0 ? b.readUUID() : null);
    }

    public static Message legacyMessage(Message message) {
        if (message == null || message.type() == MessageType.TEXT) return message;
        if (message.type() == MessageType.CALL_RECORD) {
            return new Message(message.sequence(), message.sender(), GroupChat.archiveText(message), message.timestampMillis());
        }
        return new Message(message.sequence(), message.sender(), message.text().isBlank() ? switch (message.type()) {
            case SPACE_POST -> GroupChat.SPACE_POST_PLACEHOLDER;
            case ITEM -> "[Items]";
            case STICKER -> "[Sticker]";
            case IMAGE -> "[Image]";
            case VOICE -> "[Voice message]";
            case TEXT, CALL_RECORD -> message.text();
        } : message.text(),
                message.timestampMillis());
    }

    private static void writeAttachments(RegistryFriendlyByteBuf b, List<Message> messages) {
        int count = (int) messages.stream().filter(message -> message != null && message.attachment() != null).count();
        if (count == 0) return;
        b.writeByte(ATTACHMENT_TAIL);
        b.writeVarInt(count);
        for (int i = 0; i < messages.size(); i++) {
            Message message = messages.get(i);
            if (message == null || message.attachment() == null) continue;
            b.writeVarInt(i);
            b.writeEnum(message.type());
            b.writeUUID(message.attachment());
            b.writeBoolean(message.text().isBlank());
            if (message.text().isBlank()) b.writeUtf(message.text(), GroupChat.MAX_TEXT);
        }
    }

    private static List<Message> readAttachments(RegistryFriendlyByteBuf b, List<Message> messages) {
        if (b.readUnsignedByte() != ATTACHMENT_TAIL) throw new IllegalArgumentException("Invalid group attachment tail");
        int count = b.readVarInt();
        if (count <= 0 || count > messages.size()) throw new IllegalArgumentException("Invalid group attachment count");
        var restored = new ArrayList<>(messages);
        for (int i = 0; i < count; i++) {
            int index = b.readVarInt();
            if (index < 0 || index >= restored.size() || restored.get(index) == null
                    || restored.get(index).attachment() != null) {
                throw new IllegalArgumentException("Invalid group attachment index");
            }
            var base = restored.get(index);
            var type = b.readEnum(MessageType.class);
            var id = b.readUUID();
            String caption = b.readBoolean() ? b.readUtf(GroupChat.MAX_TEXT) : base.text();
            restored.set(index, new Message(base.sequence(), base.sender(), caption, base.timestampMillis(), type, id, null, base.replyTurn()));
        }
        return restored;
    }

    private static void writeQuotes(RegistryFriendlyByteBuf b, List<Message> messages) {
        var quoted = messages.stream().filter(message -> message.quote() != null).toList();
        if (quoted.isEmpty()) return;
        b.writeByte(QUOTE_TAIL);
        b.writeVarInt(quoted.size());
        for (var message : quoted) {
            b.writeVarInt(messages.indexOf(message));
            ConversationArchivePayloads.writeQuote(b, message.quote());
        }
    }

    private static List<Message> readQuotes(RegistryFriendlyByteBuf b, List<Message> messages) {
        if (b.readUnsignedByte() != QUOTE_TAIL) throw new IllegalArgumentException("Invalid group quote tail");
        int count = b.readVarInt();
        if (count <= 0 || count > messages.size()) throw new IllegalArgumentException("Invalid group quote count");
        var restored = new ArrayList<>(messages);
        for (int i = 0; i < count; i++) {
            int index = b.readVarInt();
            if (index < 0 || index >= messages.size() || restored.get(index).quote() != null) {
                throw new IllegalArgumentException("Invalid group quote index");
            }
            var message = restored.get(index);
            restored.set(index, new Message(message.sequence(), message.sender(), message.text(), message.timestampMillis(),
                    message.type(), message.attachment(), ConversationArchivePayloads.readQuote(b), message.replyTurn()));
        }
        if (b.isReadable()) throw new IllegalArgumentException("Unexpected group quote data");
        return restored;
    }

    static <T> void writeList(RegistryFriendlyByteBuf b, List<T> items, int bound,
                                      BiConsumer<RegistryFriendlyByteBuf, T> write) {
        if (items.size() > bound) throw new IllegalArgumentException("Oversized group chat list");
        b.writeVarInt(items.size());
        for (T item : items) write.accept(b, item);
    }

    static <T> List<T> readList(RegistryFriendlyByteBuf b, int bound, Function<RegistryFriendlyByteBuf, T> read) {
        int size = b.readVarInt();
        if (size < 0 || size > bound) throw new IllegalArgumentException("Invalid group chat list size");
        List<T> items = new ArrayList<>(size);
        for (int i = 0; i < size; i++) items.add(read.apply(b));
        return List.copyOf(items);
    }
}
