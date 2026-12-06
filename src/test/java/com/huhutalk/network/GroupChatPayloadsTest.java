package com.huhutalk.network;

import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.chat.PhoneMessageQuote;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.InboxRequest;
import com.huhutalk.network.GroupChatPayloads.InboxResponse;
import com.huhutalk.network.GroupChatPayloads.Notice;
import com.huhutalk.network.GroupChatPayloads.OptionsRequest;
import com.huhutalk.network.GroupChatPayloads.OptionsUpdate;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupChatPayloads.Summary;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class GroupChatPayloadsTest {
    @Test public void groupPostReferenceRoundTripsAndLegacyRowsRetainTheirPosition() {
        var request = new GroupSpaceForwardPayloads.Request(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        roundTrip(GroupSpaceForwardPayloads.Request.CODEC, request);
        roundTrip(GroupSpaceForwardPayloads.Result.CODEC,
                new GroupSpaceForwardPayloads.Result(request.id(), GroupSpaceForwardPayloads.Outcome.NOT_FOUND));
        var modern = new Message(7, Actor.player(UUID.randomUUID()), "", 42, MessageType.SPACE_POST, request.postId());
        roundTrip(Response.CODEC, new Response(request.id(), Status.OK, List.of(), List.of(), List.of(modern), false));

        var legacy = GroupChatPayloads.legacyMessage(modern);
        assertEquals(MessageType.TEXT, legacy.type());
        assertEquals(null, legacy.attachment());
        assertEquals(modern.sequence(), legacy.sequence());
        assertEquals(modern.sender(), legacy.sender());
        assertEquals(modern.timestampMillis(), legacy.timestampMillis());
        roundTrip(Response.CODEC, new Response(request.id(), Status.OK, List.of(), List.of(), List.of(legacy), false));
    }

    @Test public void unavailablePostUsesOnlyTheReservedAttachmentAndPreservesOrdinaryText() {
        var sender = Actor.player(UUID.randomUUID());
        var postId = new UUID(0L, 1L);
        var visible = new Message(1, sender, GroupChat.SPACE_POST_PLACEHOLDER, 42, MessageType.SPACE_POST, postId);
        var unavailable = new Message(2, sender, GroupChat.SPACE_POST_UNAVAILABLE, 42,
                MessageType.SPACE_POST, GroupChat.UNAVAILABLE_SPACE_POST_ID);
        var ordinary = new Message(3, sender, GroupChat.SPACE_POST_UNAVAILABLE, 42);
        var rows = List.of(visible, unavailable, ordinary);
        roundTrip(Response.CODEC, new Response(UUID.randomUUID(), Status.OK, List.of(), List.of(), rows, false));
        for (var row : rows) {
            var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
            try {
                GroupChatPayloads.writeTimelineMessage(buf, row);
                assertEquals(row, GroupChatPayloads.readTimelineMessage(buf));
                assertEquals(0, buf.readableBytes());
            } finally {
                buf.release();
            }
        }
        assertEquals(new UUID(0L, 0L), unavailable.attachment());
        assertEquals(postId, visible.attachment());
        assertEquals(null, ordinary.attachment());
        assertEquals(new Message(2, sender, ordinary.text(), 42), GroupChatPayloads.legacyMessage(unavailable));
    }

    @Test public void legacySchedulingKeepsItsWireLayout() {
        var id = new UUID(0, 1);
        var group = new UUID(0, 2);
        var expected = new com.huhutalk.common.chat.GroupChat.Scheduling(false, 2, 1);
        var updated = new com.huhutalk.common.chat.GroupChat.Scheduling(true, 4, 2);
        var request = new Request(id, Action.UPDATE_SCHEDULING, group, 0, "", List.of(), expected, updated);
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            GroupChatPayloads.SchedulingRequest.CODEC.encode(buf, new GroupChatPayloads.SchedulingRequest(request));
            assertEquals(id, buf.readUUID());
            assertEquals(Action.UPDATE_SCHEDULING, buf.readEnum(Action.class));
            assertEquals(group, buf.readUUID());
            org.junit.Assert.assertArrayEquals(new byte[] {0, 2, 1, 1, 4, 2}, remaining(buf));
            Response.CODEC.encode(buf, new Response(id, Status.OK, List.of(), List.of(), List.of(), false, updated));
            org.junit.Assert.assertTrue(buf.readBoolean());
            assertEquals(id, buf.readUUID());
            org.junit.Assert.assertArrayEquals(new byte[] {0, 0, 0, 0, 0, 1, 4, 2}, remaining(buf));
        } finally {
            buf.release();
        }
    }

    private static byte[] remaining(RegistryFriendlyByteBuf buf) {
        byte[] bytes = new byte[buf.readableBytes()];
        buf.readBytes(bytes);
        return bytes;
    }

    @Test public void textSchedulingRoundTripsReadSaveRestoreAndLegacyDisabledState() {
        var id = UUID.randomUUID();
        var group = UUID.randomUUID();
        var disabled = new com.huhutalk.common.chat.GroupChat.TextProfileSnapshot(
                new com.huhutalk.common.chat.GroupChat.TextProfile(0, 1),
                com.huhutalk.common.chat.GroupChat.TextProfileSource.LEGACY_GROUP, true);
        var next = new com.huhutalk.common.chat.GroupChat.TextProfile(5, 3);
        roundTrip(GroupTextSchedulingPayloads.Request.CODEC,
                new GroupTextSchedulingPayloads.Request(id, group, null, null));
        roundTrip(GroupTextSchedulingPayloads.Request.CODEC,
                new GroupTextSchedulingPayloads.Request(id, group, disabled, next));
        roundTrip(GroupTextSchedulingPayloads.Request.CODEC,
                new GroupTextSchedulingPayloads.Request(id, group, disabled, null));
        roundTrip(GroupTextSchedulingPayloads.Result.CODEC,
                new GroupTextSchedulingPayloads.Result(id, group, Status.OK, disabled, true));
        roundTrip(GroupTextSchedulingPayloads.Result.CODEC,
                new GroupTextSchedulingPayloads.Result(id, group, Status.DENIED, null, false));
    }

    @Test public void highBudgetOptionalCodecRoundTrips() {
        var id = UUID.randomUUID(); var group = UUID.randomUUID();
        var off = new GroupAutonomyPayloads.HighSnapshot(false, false, false);
        var disabled = new GroupAutonomyPayloads.HighSnapshot(true, false, true);
        roundTrip(GroupAutonomyPayloads.HighRequest.CODEC, new GroupAutonomyPayloads.HighRequest(id, group, null, null));
        roundTrip(GroupAutonomyPayloads.HighRequest.CODEC, new GroupAutonomyPayloads.HighRequest(id, group, off, true));
        roundTrip(GroupAutonomyPayloads.HighRequest.CODEC, new GroupAutonomyPayloads.HighRequest(id, group, disabled, false));
        roundTrip(GroupAutonomyPayloads.HighResult.CODEC, new GroupAutonomyPayloads.HighResult(id, group, Status.OK, disabled, false));
        roundTrip(GroupAutonomyPayloads.HighResult.CODEC, new GroupAutonomyPayloads.HighResult(id, group, Status.CONFLICT, null, false));
    }

    @Test public void autonomyRoundTripsReadSaveRestoreAndLegacyDisabledState() {
        var id = UUID.randomUUID();
        var group = UUID.randomUUID();
        var disabled = new com.huhutalk.common.chat.GroupChat.AutonomySnapshot(
                new com.huhutalk.common.chat.GroupChat.AutonomyProfile(30, false, 0),
                com.huhutalk.common.chat.GroupChat.AutonomySource.LEGACY_GROUP, true);
        var next = new com.huhutalk.common.chat.GroupChat.AutonomyProfile(60, true, 4);
        roundTrip(GroupAutonomyPayloads.Request.CODEC,
                new GroupAutonomyPayloads.Request(id, group, null, null));
        roundTrip(GroupAutonomyPayloads.Request.CODEC,
                new GroupAutonomyPayloads.Request(id, group, disabled, next));
        roundTrip(GroupAutonomyPayloads.Request.CODEC,
                new GroupAutonomyPayloads.Request(id, group, disabled, null));
        roundTrip(GroupAutonomyPayloads.Result.CODEC,
                new GroupAutonomyPayloads.Result(id, group, Status.OK, disabled, false));
        roundTrip(GroupAutonomyPayloads.Result.CODEC,
                new GroupAutonomyPayloads.Result(id, group, Status.DENIED, null, false));
    }

    @Test public void firstMaidArchiveMessageCanBeDeliveredAndQuotedAtSequenceZero() {
        var stableId = UUID.randomUUID().toString();
        var messageId = UUID.randomUUID().toString();
        var requestId = UUID.randomUUID();
        var row = new ConversationArchive.Row(messageId, 0, "Maid", "Private reply");
        var original = ConversationArchive.Quote.from(row);
        var maid = new ConversationArchive.Scope(ConversationArchive.Kind.MAID, stableId);

        roundTrip(S2CMaidChatResponsePacket.STREAM_CODEC,
                new S2CMaidChatResponsePacket(stableId, row.text(), "", null, original));
        roundTrip(C2SMaidChatPacket.STREAM_CODEC,
                new C2SMaidChatPacket(stableId, "Follow-up", true, true, original.id(), requestId));
        roundTrip(ConversationTimelinePayloads.Read.CODEC, new ConversationTimelinePayloads.Read(requestId,
                maid, ConversationArchive.Direction.AROUND, original.sequence(), original.id()));
        roundTrip(ConversationTimelinePayloads.Read.CODEC, new ConversationTimelinePayloads.Read(requestId,
                maid, ConversationArchive.Direction.NEWER, original.sequence(), null));
        var maidRow = new ConversationTimelinePayloads.MaidRow(row, false, 100, null, null, null);
        roundTrip(ConversationTimelinePayloads.Result.CODEC, new ConversationTimelinePayloads.Result(requestId,
                ConversationArchivePayloads.Status.OK,
                new ConversationTimelinePayloads.MaidWindow(new ConversationArchive.Window<>(List.of(maidRow), false, false))));

        var legacyQuote = new PhoneMessageQuote(messageId, ArchiveRole.MAID, PhoneMessageQuote.Kind.TEXT, row.text(), 100);
        roundTrip(S2CMaidChatResponsePacket.STREAM_CODEC,
                new S2CMaidChatResponsePacket(stableId, "Legacy quote reply", "", legacyQuote));
        for (var kind : List.of(ConversationArchive.Kind.GROUP, ConversationArchive.Kind.PLAYER)) {
            var scope = new ConversationArchive.Scope(kind, stableId);
            assertThrows(IllegalArgumentException.class, () -> new ConversationTimelinePayloads.Read(requestId,
                    scope, ConversationArchive.Direction.NEWER, 0, null));
        }
    }

    @Test public void realQuoteRoundTripsWithArchiveWindowAndNormalGroupDelivery() {
        UUID groupId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        var actor = Actor.player(UUID.randomUUID());
        var row = new com.huhutalk.common.chat.ConversationArchive.Row(groupId + ":1", 1, "Alice", "Actual original");
        var quote = com.huhutalk.common.chat.ConversationArchive.Quote.from(row);
        var scope = new com.huhutalk.common.chat.ConversationArchive.Scope(
                com.huhutalk.common.chat.ConversationArchive.Kind.GROUP, groupId.toString());
        var read = new ConversationArchivePayloads.Read(requestId, scope, "", 0, row.id());
        roundTrip(ConversationArchivePayloads.Read.CODEC, read);
        roundTrip(ConversationArchivePayloads.Result.CODEC, new ConversationArchivePayloads.Result(requestId,
                ConversationArchivePayloads.Status.OK, read.page(List.of(row))));
        roundTrip(OptionsRequest.CODEC, new OptionsRequest(new Request(requestId, Action.SEND_QUOTE, groupId,
                0, "A reply", List.of(), null, null, List.of(), row.id())));
        var reply = new Message(3, actor, "A reply", 200, MessageType.TEXT, null, quote);
        var attachment = new Message(2, Actor.maid(UUID.randomUUID()), "", 100, MessageType.IMAGE, UUID.randomUUID(), quote);
        roundTrip(Response.CODEC, new Response(null, Status.OK, List.of(), List.of(), List.of(attachment, reply), false));
        var playerQuote = new com.huhutalk.common.chat.ConversationArchive.Quote(UUID.randomUUID().toString(),
                1, "Alice", "Actual original");
        var playerReply = new com.huhutalk.common.chat.PlayerTextMessage(UUID.randomUUID(), 2, actor.id(),
                "Reply", 50).withQuote(playerQuote);
        roundTrip(S2CPlayerTextPacket.STREAM_CODEC, new S2CPlayerTextPacket(S2CPlayerTextPacket.Kind.DELIVERY,
                S2CPlayerTextPacket.Status.OK, requestId, groupId, List.of(playerReply)));
        roundTrip(C2SPlayerTextSendPacket.STREAM_CODEC,
                new C2SPlayerTextSendPacket(requestId, groupId, "Reply", UUID.fromString(playerQuote.id())));
        roundTrip(C2SMaidChatPacket.STREAM_CODEC, new C2SMaidChatPacket(groupId.toString(), "Reply", true, false,
                playerQuote.id()));
    }

    @Test public void groupMediaUsesBoundedChunksAndTheNormalHistoryAndInboxEnvelopes() {
        UUID request = UUID.randomUUID();
        UUID gid = UUID.randomUUID();
        var actor = Actor.player(UUID.randomUUID());
        var group = new Group(gid, "Group", List.of(new Member(actor, "Member", null)));
        byte[] image = new byte[com.huhutalk.common.chat.PlayerImageMessageProtocol.MAX_CHUNK_BYTES];
        String hash = com.huhutalk.common.voice.VoiceUploadProtocol.sha256Hex(image);
        var messages = List.of(new Message(1, actor, "Text", 10),
                new Message(2, actor, "", 11, MessageType.ITEM, UUID.randomUUID()),
                new Message(3, actor, "", 12, MessageType.STICKER, UUID.randomUUID()),
                new Message(4, actor, "Caption", 13, MessageType.IMAGE, UUID.randomUUID()),
                new Message(5, actor, "", 14, MessageType.VOICE, UUID.randomUUID()));
        var voice = messages.getLast();
        roundTrip(Response.CODEC, new Response(request, Status.OK, List.of(group), List.of(), messages, false));
        roundTrip(InboxResponse.CODEC, new InboxResponse(request, List.of(new Summary(group, voice, 14, 1)), false));
        roundTrip(GroupMediaPayloads.Packet.CODEC, GroupMediaPayloads.Packet.readRequest(request, gid, voice.sequence(), voice.attachment()));
        roundTrip(GroupMediaPayloads.Packet.CODEC, GroupMediaPayloads.Packet.begin(request, gid, MessageType.IMAGE, "Caption", image.length, hash));
        roundTrip(GroupMediaPayloads.Capture.CODEC,
                new GroupMediaPayloads.Capture(request, gid, UUID.randomUUID().toString(), 23, UUID.randomUUID()));
        roundTrip(GroupMediaPayloads.Packet.CODEC, GroupMediaPayloads.Packet.captureBegin(request, gid, image.length, hash));
        var chunk = GroupMediaPayloads.Packet.chunk(request, gid, 0, image);
        var encoded = buffer();
        try {
            GroupMediaPayloads.Packet.CODEC.encode(encoded, chunk);
            var decoded = GroupMediaPayloads.Packet.CODEC.decode(encoded);
            org.junit.Assert.assertArrayEquals(image, decoded.bytes());
            assertEquals(request, decoded.request());
            assertEquals(gid, decoded.group());
        } finally {
            encoded.release();
        }
        assertThrows(IllegalArgumentException.class,
                () -> GroupMediaPayloads.Packet.chunk(request, gid, 0, new byte[image.length + 1]));
        assertEquals(MessageType.TEXT, GroupChatPayloads.legacyMessage(voice).type());
    }
    @Test public void sendWireCarriesOnlyRequestGroupAndText() {
        UUID id = UUID.randomUUID();
        UUID group = UUID.randomUUID();
        var forged = Actor.maid(UUID.randomUUID());
        var packet = new Request(id, Action.SEND, group, 0, "群消息", List.of(forged));
        var buffer = buffer();
        try {
            Request.CODEC.encode(buffer, packet);
            assertEquals(new Request(id, Action.SEND, group, 0, "群消息", List.of()), Request.CODEC.decode(buffer));
            buffer.clear();
            Request.CODEC.encode(buffer, packet);
            buffer.writeEnum(forged.kind());
            buffer.writeUUID(forged.id());
            assertThrows(IllegalArgumentException.class, () -> Request.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test public void groupRequestsAndOrderedHistoryRoundTrip() {
        UUID request = UUID.randomUUID();
        Actor player = Actor.player(UUID.randomUUID());
        Actor maid = Actor.maid(UUID.randomUUID());
        var group = new Group(UUID.randomUUID(), "群聊", List.of(new Member(player, "Alice", null),
                new Member(maid, "女仆", player.id())));
        roundTrip(Request.CODEC, new Request(request, Action.LIST, null, 0, "", List.of()));
        roundTrip(Request.CODEC, new Request(request, Action.CANDIDATES, group.id(), 32, "", List.of()));
        roundTrip(Request.CODEC, new Request(request, Action.CREATE, null, 0, group.name(), List.of(maid)));
        roundTrip(Request.CODEC, new Request(request, Action.ADD_MAIDS, group.id(), 0, "", List.of(maid)));
        roundTrip(Request.CODEC, new Request(request, Action.HISTORY, group.id(), 23, "", List.of()));
        var messages = List.of(new Message(21, maid, "你好", 100), new Message(22, player, "Hi", 100));
        roundTrip(Response.CODEC, new Response(request, Status.OK, List.of(group), List.of(), messages, true));
        roundTrip(Response.CODEC, new Response(null, Status.OK, List.of(group), List.of(), messages, false));
    }

    @Test public void inboxAndNearbyRequestsUseTheirOwnChannel() {
        UUID request = UUID.randomUUID();
        Actor alice = Actor.player(UUID.randomUUID());
        Actor bob = Actor.player(UUID.randomUUID());
        var group = new Group(UUID.randomUUID(), "Alice, Bob",
                List.of(new Member(alice, "Alice", null), new Member(bob, "Bob", null)));
        roundTrip(InboxRequest.CODEC, new InboxRequest(new Request(request, Action.INBOX, group.id(), 0, "", List.of())));
        roundTrip(InboxRequest.CODEC, new InboxRequest(new Request(request, Action.CONTACTS, null, 32, "", List.of())));
        roundTrip(InboxRequest.CODEC, new InboxRequest(
                new Request(request, Action.CREATE_FROM_CONTACTS, null, 0, "", List.of(bob))));
        for (Action action : List.of(Action.NEARBY_OPEN, Action.NEARBY_JOIN, Action.NEARBY_FINISH)) {
            var nearby = new Request(request, action, null, 0, "0123", List.of());
            assertEquals(InboxRequest.TYPE, nearby.payload().type());
            roundTrip(InboxRequest.CODEC, new InboxRequest(nearby));
        }
        var message = new Message(1, bob, "Latest", 100);
        roundTrip(InboxResponse.CODEC,
                new InboxResponse(request, List.of(new Summary(group, message, 100, 1)), true));
        roundTrip(InboxResponse.CODEC,
                new InboxResponse(request, List.of(new Summary(group, null, 90, 0)), false));
    }

    @Test public void attachmentsKeepCaptionsAndIdentitiesInHistoryAndInbox() {
        UUID request = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        var player = new Member(Actor.player(UUID.randomUUID()), "Alice", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", player.actor().id());
        var group = new Group(groupId, "Items", List.of(player, maid));
        var attachment = new Message(1, player.actor(), "", 100, MessageType.ITEM, UUID.randomUUID());
        var captioned = new Message(2, player.actor(), "Caption", 101, MessageType.ITEM, UUID.randomUUID());
        var text = new Message(3, maid.actor(), "Text", 102);
        roundTrip(Response.CODEC, new Response(request, Status.OK, List.of(group), List.of(),
                List.of(attachment, captioned, text), false));
        roundTrip(InboxResponse.CODEC, new InboxResponse(request, List.of(new Summary(group, attachment, 100, 1),
                new Summary(group, null, 100, 0)), false));
        assertEquals(MessageType.TEXT, GroupChatPayloads.legacyMessage(attachment).type());
        roundTrip(GroupItemPayloads.TransferRequest.CODEC, new GroupItemPayloads.TransferRequest(request, groupId,
                GroupItemPayloads.Operation.SEND, null, "Caption", List.of(0, 5), List.of(maid.actor()), null));
        roundTrip(GroupItemPayloads.TransferRequest.CODEC, new GroupItemPayloads.TransferRequest(request, groupId,
                GroupItemPayloads.Operation.CLAIM, attachment.attachment(), "", List.of(), List.of(), maid.actor()));
        roundTrip(GroupItemPayloads.TransferResult.CODEC, new GroupItemPayloads.TransferResult(request, groupId,
                GroupItemPayloads.Result.OK, GroupItemPayloads.State.OPEN,
                List.of(new GroupItemPayloads.Preview("minecraft:iron_ingot", 8)), List.of(maid)));
    }

    @Test public void optionsAndMentionWirePreserveTypedTargets() {
        UUID group = UUID.randomUUID();
        UUID identity = UUID.randomUUID();
        var mentions = List.of(new Mention(Actor.player(identity), 0), new Mention(Actor.maid(identity), 5));
        var request = new Request(UUID.randomUUID(), Action.SEND_MENTIONS, group, 0, "@Bob @Bob",
                List.of(), null, null, mentions);
        assertEquals(OptionsRequest.TYPE, request.payload().type());
        roundTrip(OptionsRequest.CODEC, new OptionsRequest(request));
        roundTrip(OptionsRequest.CODEC, new OptionsRequest(new Request(UUID.randomUUID(),
                Action.CLEAR_HISTORY, group, 42, "", List.of())));
        roundTrip(OptionsUpdate.CODEC, new OptionsUpdate(group, 42, 43, true, false, Notice.NONE,
                List.of(new Member(Actor.player(identity), "Bob", null))));
        roundTrip(OptionsUpdate.CODEC, new OptionsUpdate(group, 0, 0, false, false, Notice.MENTION, List.of()));
    }

    private static RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
    }

    private static <T> void roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T packet) {
        var buffer = buffer();
        try {
            codec.encode(buffer, packet);
            assertEquals(packet, codec.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }
}
