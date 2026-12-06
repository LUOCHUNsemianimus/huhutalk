package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.core.social.GroupChatService.OrdinaryMode;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Change;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Reason;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Request;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Result;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Snapshot;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class GroupOrdinaryParticipationPayloadsTest {
    @Test
    public void roundTripsVersionedChangeAndReceipt() {
        var member = UUID.randomUUID();
        var request = new Request(UUID.randomUUID(), UUID.randomUUID(),
                new Change(0, OrdinaryMode.SELECTED, List.of(member)));
        var result = new Result(request.id(), request.group(), Status.OK,
                new Snapshot(1, OrdinaryMode.SELECTED, List.of(member), List.of(), 2, 3, 0,
                        true, true, Reason.NO_ELIGIBLE));

        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            Request.CODEC.encode(buffer, request);
            assertEquals(request, Request.CODEC.decode(buffer));
            buffer.clear();
            Result.CODEC.encode(buffer, result);
            assertEquals(result, Result.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test
    public void rejectsOversizedRosterBeforeReadingMembers() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            buffer.writeUUID(UUID.randomUUID());
            buffer.writeUUID(UUID.randomUUID());
            buffer.writeBoolean(true);
            buffer.writeVarLong(0);
            buffer.writeEnum(OrdinaryMode.SELECTED);
            buffer.writeVarInt(GroupChat.MAX_MEMBERS + 1);
            assertThrows(DecoderException.class, () -> Request.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }
}
