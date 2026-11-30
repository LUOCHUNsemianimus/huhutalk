package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Mention;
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
