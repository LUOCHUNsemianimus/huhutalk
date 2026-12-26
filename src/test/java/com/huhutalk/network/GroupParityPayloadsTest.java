package com.huhutalk.network;

import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.network.transport.StreamCodec;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupParityPayloadsTest {
    private final UUID id = new UUID(1, 2);
    private final UUID group = new UUID(3, 4);

    @Test
    public void roundTripsPresentAndAbsentSavedPace() {
        var snapshot = new GroupPlanPayloads.Snapshot(id, GroupPlanPayloads.Plan.CUSTOM,
                true, true, false, Funding.SELF, TextState.READY, false, 50, 2);
        var result = new GroupPlanPayloads.Result(id, group, GroupPlanPayloads.Status.OK, snapshot);
        var active = new GroupPlanPayloads.Values(true, 120, 50);
        var linked = new GroupPlanPayloads.LinkedResult(new GroupPlanPayloads.PanelResult(result, active, null), null);
        roundTrip(GroupPlanPayloads.PaceResult.CODEC, new GroupPlanPayloads.PaceResult(linked, true,
                com.huhutalk.common.chat.PaceProfile.DAILY));
        var absent = new GroupPlanPayloads.PaceResult(linked, true);
        assertNull(absent.savedPace());
        roundTrip(GroupPlanPayloads.PaceResult.CODEC, absent);
    }

    @Test
    public void roundTripsPermissionsAndOptionalPlanValues() {
        var snapshot = new GroupPlanPayloads.Snapshot(id, GroupPlanPayloads.Plan.DAILY,
                true, false, true, Funding.SHARED, TextState.DAILY_LIMIT, false, 50, 49);
        var result = new GroupPlanPayloads.Result(id, group, GroupPlanPayloads.Status.OK, snapshot);
        var values = new GroupPlanPayloads.Values(true, 120, -1);
        roundTrip(GroupPlanPayloads.PanelResult.CODEC, new GroupPlanPayloads.PanelResult(result, values, null));
        assertEquals("huhutalk:plan_panel_result", GroupPlanPayloads.PanelResult.TYPE.id().toString());

        var budget = new GroupBudgetPayloads.Snapshot(id, true, 20, 5, 15, 4, 1, false,
                new GroupBudgetPayloads.Model(Funding.SELF, TextState.READY, true, false, true, 30, 2));
        roundTrip(GroupBudgetPayloads.Result.CODEC,
                new GroupBudgetPayloads.Result(id, group, GroupBudgetPayloads.Status.OK, budget));
    }

    @Test
    public void roundTripsAbsentDiagnosticAndRepairToken() {
        roundTrip(GroupDiagnosticPayloads.Result.CODEC, new GroupDiagnosticPayloads.Result(id, group, null));
        roundTrip(GroupRepairPayloads.Request.CODEC,
                new GroupRepairPayloads.Request(id, group, GroupRepairPayloads.Topic.OPENING, null));
    }

    @Test
    public void checksTraceBoundsOnConstructionAndDecoding() {
        var row = new GroupTracePayloads.Row(10, 20, GroupTracePayloads.State.PUBLISHED);
        var rows = Collections.nCopies(GroupTracePayloads.LIMIT, row);
        var result = new GroupTracePayloads.Result(id, group, true, rows);
        roundTrip(GroupTracePayloads.Candidates.CODEC,
                new GroupTracePayloads.Candidates(result, Collections.nCopies(rows.size(), "text")));
        assertThrows(IllegalArgumentException.class, () -> new GroupTracePayloads.Candidates(result, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new GroupTracePayloads.Result(id, group, false, rows));
        assertThrows(IllegalArgumentException.class, () -> new GroupTracePayloads.Result(id, group, true,
                Collections.nCopies(GroupTracePayloads.LIMIT + 1, row)));
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeUUID(id);
            buffer.writeUUID(group);
            buffer.writeBoolean(true);
            buffer.writeVarInt(GroupTracePayloads.LIMIT + 1);
            assertThrows(io.netty.handler.codec.DecoderException.class, () -> GroupTracePayloads.Result.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    private static <T> void roundTrip(StreamCodec<FriendlyByteBuf, T> codec, T value) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            codec.encode(buffer, value);
            assertEquals(value, codec.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }
}
