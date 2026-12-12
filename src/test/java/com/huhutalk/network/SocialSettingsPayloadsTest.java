package com.huhutalk.network;

import com.huhutalk.core.social.SocialPolicyStore.*;
import com.huhutalk.network.SocialSettingsPayloads.*;
import com.huhutalk.network.SocialSettingsPayloads.Request;
import com.huhutalk.network.SocialSettingsPayloads.Status;
import com.huhutalk.network.transport.StreamCodec;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;

public class SocialSettingsPayloadsTest {
    @Test public void wirePreservesPolicyAndIndependentEventBudget() {
        var world = WorldPolicy.DEFAULT.withBudget(7, true, true);
        var snapshot = new Snapshot(world, 5, true, Restrictions.INHERIT,
                new Effective(Activity.DAILY, true, false), new Preferences(-1, 1), ActivityPermissions.DISABLED);
        var exchange = UUID.randomUUID();
        roundTrip(Receipt.CODEC, new Receipt(exchange, Status.OK, snapshot));
        roundTrip(Receipt.CODEC, new Receipt(exchange, Status.FORBIDDEN, null));
        roundTrip(EventBudgetReceipt.CODEC, new EventBudgetReceipt(exchange, Status.OK, 0, 9, 0));
        var dimension = new ResourceLocation("minecraft", "the_nether");
        roundTrip(Request.CODEC, new Request(exchange, dimension, "", Field.OUTLET, -1));
        roundTrip(EventBudgetRequest.CODEC, new EventBudgetRequest(exchange, dimension, true, 0));
    }

    private static <T> void roundTrip(StreamCodec<FriendlyByteBuf, T> codec, T expected) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            codec.encode(buffer, expected);
            assertEquals(expected, codec.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }
}
