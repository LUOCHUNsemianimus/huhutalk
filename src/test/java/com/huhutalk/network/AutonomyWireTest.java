package com.huhutalk.network;

import com.huhutalk.core.social.AutonomyService.*;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.Test;
import java.util.UUID;
import static org.junit.Assert.*;

public class AutonomyWireTest {
    @Test public void requestsRoundTripEveryAction() {
        for (Action action : Action.values()) {
            var request = new AutonomyPayloads.Request(UUID.randomUUID(), UUID.randomUUID(), action,
                    action == Action.READ ? null : UUID.randomUUID(), 5, 0, 240);
            var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
            try { AutonomyPayloads.Request.CODEC.encode(buffer, request); assertEquals(request, AutonomyPayloads.Request.CODEC.decode(buffer)); }
            finally { buffer.release(); }
        }
    }
    @Test public void responsesRoundTripFailuresAndPrivateFields() {
        for (Status status : Status.values()) {
            for (Notice notice : Notice.values()) {
                var world = new World(1, 2, 10, 3, 4, 20, false, false, false, Reason.LOW);
                var mine = status == Status.OK ? new Mine(1, 10, false, false, Reason.NONE) : null;
                var state = new State(status, status == Status.OK ? UUID.randomUUID() : null, true, mine != null,
                        world, mine, new Minutes(5, 0, 240), false, notice, true, false);
                var response = new AutonomyPayloads.Result(UUID.randomUUID(), UUID.randomUUID(), state);
                var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
                try { AutonomyPayloads.Result.CODEC.encode(buffer, response); assertEquals(response, AutonomyPayloads.Result.CODEC.decode(buffer)); }
                finally { buffer.release(); }
            }
        }
    }
    @Test public void v3RoundTripsRhythmAndV2OmitsExtension() {
        var minutes = new Minutes(60, 130, 60, com.huhutalk.core.social.SocialPolicyStore.Rhythm.SAVE, 5, 0, 240, true);
        var state = new State(Status.OK, UUID.randomUUID(), true, false, null, null, minutes, false, Notice.NONE, false, false);
        var v3 = new AutonomyPayloads.ResultV3(UUID.randomUUID(), UUID.randomUUID(), state);
        var request = new AutonomyPayloads.RequestV3(UUID.randomUUID(), UUID.randomUUID(), Action.RHYTHM_SAVE, UUID.randomUUID(), 0, 0, 0);
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            AutonomyPayloads.RequestV3.CODEC.encode(buffer, request);
            assertEquals(request, AutonomyPayloads.RequestV3.CODEC.decode(buffer));
            AutonomyPayloads.ResultV3.CODEC.encode(buffer, v3);
            assertEquals(v3, AutonomyPayloads.ResultV3.CODEC.decode(buffer));
            AutonomyPayloads.Result.CODEC.encode(buffer, new AutonomyPayloads.Result(v3.id(), v3.group(), state));
            var legacy = AutonomyPayloads.Result.CODEC.decode(buffer).state().minutes();
            assertNull(legacy.rhythm()); assertFalse(legacy.hasSavedCustom());
        } finally { buffer.release(); }
    }
    @Test public void v3RejectsMalformedRhythm() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            var state = new State(Status.OK, null, true, false, null, null, new Minutes(0, 0, 0), false, Notice.NONE, false, false);
            AutonomyPayloads.Result.CODEC.encode(buffer, new AutonomyPayloads.Result(UUID.randomUUID(), UUID.randomUUID(), state));
            buffer.writeBoolean(true); buffer.writeUtf("NOT_A_RHYTHM"); buffer.writeVarInt(0); buffer.writeVarInt(0); buffer.writeVarInt(0); buffer.writeBoolean(false);
            assertThrows(IllegalArgumentException.class, () -> AutonomyPayloads.ResultV3.CODEC.decode(buffer));
        } finally { buffer.release(); }
    }
}
