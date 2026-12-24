package com.huhutalk.network;

import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;

public class GroupRhythmWireTest {
    @Test public void rhythmRequestsRoundTripPresetsManualMinutesAndRaise() {
        for (var plan : GroupPlanPayloads.Plan.values()) {
            for (int minutes : new int[] {0, 30, 130}) {
                for (boolean raise : new boolean[] {false, true}) {
                    var request = new GroupPlanPayloads.Request(UUID.randomUUID(), UUID.randomUUID(),
                            UUID.randomUUID(), plan, true, false);
                    var panel = new GroupPlanPayloads.PanelRequest(request,
                            plan == GroupPlanPayloads.Plan.CUSTOM ? new GroupPlanPayloads.Values(true, 42, 17) : null);
                    var rhythm = new GroupPlanPayloads.RhythmRequest(panel, minutes, raise);
                    var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
                    try {
                        GroupPlanPayloads.RhythmRequest.CODEC.encode(buffer, rhythm);
                        assertEquals(rhythm, GroupPlanPayloads.RhythmRequest.CODEC.decode(buffer));
                        assertEquals(0, buffer.readableBytes());
                    } finally { buffer.release(); }
                }
            }
        }
    }

    @Test public void rhythmReadResultsRoundTrip() {
        for (boolean off : new boolean[] {false, true}) {
            for (boolean customWorld : new boolean[] {false, true}) {
                var result = new GroupPlanPayloads.Result(UUID.randomUUID(), UUID.randomUUID(),
                        GroupPlanPayloads.Status.OK, null);
                var panel = new GroupPlanPayloads.PanelResult(result,
                        new GroupPlanPayloads.Values(true, 45, 100), new GroupPlanPayloads.Values(false, 90, 20));
                var pace = new GroupPlanPayloads.PaceResult(new GroupPlanPayloads.LinkedResult(panel, null), true);
                var rhythm = new GroupPlanPayloads.RhythmResult(pace, 60, 130, 30, off, customWorld);
                var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
                try {
                    GroupPlanPayloads.RhythmResult.CODEC.encode(buffer, rhythm);
                    assertEquals(rhythm, GroupPlanPayloads.RhythmResult.CODEC.decode(buffer));
                    assertEquals(0, buffer.readableBytes());
                } finally { buffer.release(); }
            }
        }
    }

    @Test public void legacyPaceRequestRoundTripsIndependently() {
        var request = new GroupPlanPayloads.Request(UUID.randomUUID(), UUID.randomUUID(), null,
                GroupPlanPayloads.Plan.DAILY, false, true);
        var panel = new GroupPlanPayloads.PanelRequest(request, null);
        var pace = new GroupPlanPayloads.PaceRequest(new GroupPlanPayloads.LinkedRequest(panel, true));
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            GroupPlanPayloads.PaceRequest.CODEC.encode(buffer, pace);
            assertEquals(pace, GroupPlanPayloads.PaceRequest.CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally { buffer.release(); }
    }
}
