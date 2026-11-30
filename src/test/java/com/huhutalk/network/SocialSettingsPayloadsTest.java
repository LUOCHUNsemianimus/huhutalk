package com.huhutalk.network;

import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions;
import com.huhutalk.core.social.SocialPolicyStore.Effective;
import com.huhutalk.core.social.SocialPolicyStore.Preferences;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Request;
import com.huhutalk.network.SocialSettingsPayloads.Snapshot;
import com.huhutalk.network.SocialSettingsPayloads.Status;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class SocialSettingsPayloadsTest {
    @Test public void requestRoundTripsOwnerAndMaidOperations() {
        var exchange = UUID.randomUUID();
        var dimension = ResourceLocation.withDefaultNamespace("overworld");
        for (int value : new int[]{0, 719, Integer.MAX_VALUE}) {
            roundTrip(Request.STREAM_CODEC, new Request(exchange, dimension, "", Field.DAILY_LIMIT, value));
        }
        roundTrip(Request.STREAM_CODEC, new Request(exchange, dimension, "女仆", Field.PRIVATE_CHAT, 0));
        roundTrip(Request.STREAM_CODEC, new Request(exchange, dimension, "", Field.WORLD_VOICE, 1));
        roundTrip(Request.STREAM_CODEC, new Request(exchange, dimension, "女仆", Field.MAID_PAUSE_WORK, 1));
        assertThrows(RuntimeException.class, () -> roundTrip(Request.STREAM_CODEC,
                new Request(exchange, dimension, "x".repeat(129), Field.READ, 0)));
    }

    @Test public void receiptRoundTripsUsageAndEffectivePermissions() {
        var exchange = UUID.randomUUID();
        var snapshot = new Snapshot(new WorldPolicy(Activity.QUIET, 0), 7, true,
                new Restrictions(false, true, false, false, true, false, true),
                new Effective(Activity.QUIET, true, false));
        roundTrip(Receipt.STREAM_CODEC, new Receipt(exchange, Status.OK, snapshot));
        var activitySnapshot = new Snapshot(new WorldPolicy(Activity.ACTIVE, 0).withFreeWorld(true)
                .withActivityPermissions(new ActivityPermissions(true, false)), 0, false,
                Restrictions.INHERIT.withActivityPermissions(new ActivityPermissions(true, true)),
                new Effective(Activity.ACTIVE, true, false), Preferences.DEFAULT, new ActivityPermissions(true, false));
        roundTrip(Receipt.STREAM_CODEC, new Receipt(exchange, Status.OK, activitySnapshot));
        for (Status status : Status.values()) {
            if (status != Status.OK) roundTrip(Receipt.STREAM_CODEC, new Receipt(exchange, status, null));
        }
    }

    private static <T> void roundTrip(StreamCodec<FriendlyByteBuf, T> codec, T message) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            codec.encode(buffer, message);
            assertEquals(message, codec.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }
}
