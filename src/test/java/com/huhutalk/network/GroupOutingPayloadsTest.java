package com.huhutalk.network;

import com.huhutalk.core.social.GroupChatSchedulingSettings.OutingPolicy;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupOutingPayloads.Action;
import com.huhutalk.network.GroupOutingPayloads.Phase;
import com.huhutalk.network.GroupOutingPayloads.Plan;
import com.huhutalk.network.GroupOutingPayloads.Request;
import com.huhutalk.network.GroupOutingPayloads.Result;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class GroupOutingPayloadsTest {
    @Test public void roundTripPreservesActionPolicyVersionAndPlanEpoch() {
        var requestId = UUID.randomUUID();
        var group = UUID.randomUUID();
        var planId = UUID.randomUUID();
        var policy = new OutingPolicy(true, Set.of(UUID.randomUUID(), UUID.randomUUID()), 2, 24, 120, 60, false);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var request : List.of(new Request(requestId, group, Action.READ, -1, null, null, -1),
                    new Request(requestId, group, Action.SAVE, 9, policy, null, -1),
                    new Request(requestId, group, Action.APPROVE, -1, null, planId, 420),
                    new Request(requestId, group, Action.RECALL, -1, null, planId, 420),
                    new Request(requestId, group, Action.CANCEL, -1, null, planId, 420))) {
                Request.CODEC.encode(buffer, request);
                assertEquals(request, Request.CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
                buffer.clear();
            }
            var plan = new Plan(planId, 420, Phase.WAITING_APPROVAL, 120, true, false, true, List.of(UUID.randomUUID()));
            for (var result : List.of(new Result(requestId, group, Status.OK, 9, policy, plan),
                    new Result(requestId, group, Status.OK, -1, null, plan),
                    new Result(requestId, group, Status.CONFLICT, -1, null, null))) {
                Result.CODEC.encode(buffer, result);
                assertEquals(result, Result.CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
                buffer.clear();
            }
        } finally {
            buffer.release();
        }
    }
}
