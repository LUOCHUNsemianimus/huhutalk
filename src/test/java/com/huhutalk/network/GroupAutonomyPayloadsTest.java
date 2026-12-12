package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.network.GroupAutonomyPayloads.IdleRequest;
import com.huhutalk.network.GroupAutonomyPayloads.IdleResult;
import com.huhutalk.network.GroupAutonomyPayloads.IdleSnapshot;
import com.huhutalk.network.GroupAutonomyPayloads.IdleSource;
import com.huhutalk.network.GroupChatPayloads.Status;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class GroupAutonomyPayloadsTest {
    @Test
    public void idleRosterWireKeepsRequestAndGroupCorrelation() {
        var maid = UUID.randomUUID();
        var request = new GroupOrdinaryParticipationPayloads.Request(UUID.randomUUID(), UUID.randomUUID(),
                new GroupOrdinaryParticipationPayloads.Change(2,
                        GroupOrdinaryParticipationPayloads.OrdinaryMode.SELECTED, List.of(maid)));
        var snapshot = new GroupOrdinaryParticipationPayloads.Snapshot(3,
                GroupOrdinaryParticipationPayloads.OrdinaryMode.ALL, List.of(), List.of(maid),
                1, 0, 1, true, false, null);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var envelope = new GroupAutonomyPayloads.IdleRosterRequest(request);
            GroupAutonomyPayloads.IdleRosterRequest.CODEC.encode(buffer, envelope);
            assertEquals(envelope, GroupAutonomyPayloads.IdleRosterRequest.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
            for (var status : List.of(Status.CONFLICT, Status.DENIED)) {
                var result = new GroupAutonomyPayloads.IdleRosterResult(new GroupOrdinaryParticipationPayloads.Result(
                        request.id(), request.group(), status, status == Status.CONFLICT ? snapshot : null));
                GroupAutonomyPayloads.IdleRosterResult.CODEC.encode(buffer, result);
                assertEquals(result, GroupAutonomyPayloads.IdleRosterResult.CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
            }
        } finally {
            buffer.release();
        }
    }

    @Test public void idleProtocolPreservesReadSaveRestoreAndLegacyNullProfile() {
        var id = UUID.randomUUID();
        var group = UUID.randomUUID();
        var legacy = new IdleSnapshot(null, IdleSource.LEGACY_SINGLE, true, false);
        var override = new IdleSnapshot(new TextProfile(2, 2), IdleSource.IDLE_OVERRIDE, false, true);
        var fallback = new IdleSnapshot(new TextProfile(1, 1), IdleSource.TEXT_FALLBACK, true, false);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var request : List.of(new IdleRequest(id, group, null, null),
                    new IdleRequest(id, group, legacy, override.profile()), new IdleRequest(id, group, override, null))) {
                IdleRequest.CODEC.encode(buffer, request);
                assertEquals(request, IdleRequest.CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
                buffer.clear();
            }
            for (var result : List.of(new IdleResult(id, group, Status.OK, legacy, true),
                    new IdleResult(id, group, Status.OK, override, false),
                    new IdleResult(id, group, Status.OK, fallback, true),
                    new IdleResult(id, group, Status.CONFLICT, null, false))) {
                IdleResult.CODEC.encode(buffer, result);
                assertEquals(result, IdleResult.CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
                buffer.clear();
            }
        } finally {
            buffer.release();
        }
    }
}
