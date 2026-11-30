package com.huhutalk.client.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Request;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** One in-flight exchange for the active phone settings page, confined to the client thread. */
@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class SocialSettingsClient {
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(10);
    private static Pending pending;

    private SocialSettingsClient() {}

    public record Session(ClientPacketListener connection, ClientLevel level, Player player) {
        public static Session current() {
            var mc = Minecraft.getInstance();
            return new Session(mc.getConnection(), mc.level, mc.player);
        }

        private boolean supported() {
            return connection != null && level != null && player != null
                    && NetworkRegistry.hasChannel(connection, Request.TYPE.id())
                    && NetworkRegistry.hasChannel(connection, Receipt.TYPE.id());
        }
    }

    private record Pending(Session session, UUID exchange, long started, CompletableFuture<Receipt> response) {}

    public static CompletableFuture<Receipt> request(Session session, String maidId, Field field, int value) {
        if (!session.equals(Session.current()) || !session.supported()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Social settings channel unavailable"));
        }
        if (pending != null && !pending.response().isDone()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Social settings request already pending"));
        }
        var response = new CompletableFuture<Receipt>();
        var request = new Request(UUID.randomUUID(), session.level().dimension().location(), maidId, field, value);
        pending = new Pending(session, request.exchange(), System.nanoTime(), response);
        try {
            PacketDistributor.sendToServer(request);
        } catch (RuntimeException error) {
            pending = null;
            response.completeExceptionally(error);
        }
        return response;
    }

    public static void receive(Receipt receipt, Player receiver) {
        Pending current = pending;
        if (current != null && current.exchange().equals(receipt.exchange())
                && current.session().player() == receiver && current.session().equals(Session.current())) {
            pending = null;
            current.response().complete(receipt);
        }
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        Pending current = pending;
        if (current == null) return;
        if (current.response().isDone() || !current.session().equals(Session.current())) {
            pending = null;
            current.response().cancel(false);
        } else if (System.nanoTime() - current.started() >= TIMEOUT) {
            pending = null;
            current.response().completeExceptionally(new IllegalStateException("Social settings receipt timed out"));
        }
    }
}
