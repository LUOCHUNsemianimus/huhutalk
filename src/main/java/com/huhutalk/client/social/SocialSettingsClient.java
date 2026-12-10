package com.huhutalk.client.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.network.SocialSettingsPayloads.BudgetReceipt;
import com.huhutalk.network.SocialSettingsPayloads.BudgetRequest;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.EventBudgetRequest;
import com.huhutalk.network.SocialSettingsPayloads.EventBudgetReceipt;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Request;
import com.huhutalk.core.space.SpaceService.AutomaticSource;
import com.huhutalk.network.SocialSettingsPayloads.SourceRequest;
import com.huhutalk.network.SocialSettingsPayloads.SourceReceipt;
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
    private static PendingSource pendingSource;
    private static PendingEventBudget pendingEventBudget;

    private SocialSettingsClient() {}

    public record Session(ClientPacketListener connection, ClientLevel level, Player player) {
        public static Session current() {
            var mc = Minecraft.getInstance();
            return new Session(mc.getConnection(), mc.level, mc.player);
        }

        private boolean supported() {
            return connected()
                    && NetworkRegistry.hasChannel(connection, Request.TYPE.id())
                    && NetworkRegistry.hasChannel(connection, Receipt.TYPE.id());
        }

        private boolean connected() {
            return connection != null && level != null && player != null && connection.getConnection().isConnected();
        }

        /**
         * 最小只读能力查询：正则 READ 请求走常规回执频道，或由预算频道承载。
         * 仅用于区分“旧服务端没有读取频道”，不改变服务端授权。
         */
        public boolean supportsRead() {
            return supportsBudget() || supported();
        }

        public boolean supportsSource() {
            return connected()
                    && NetworkRegistry.hasChannel(connection, SourceRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(connection, SourceReceipt.TYPE.id());
        }

        public boolean supportsEventBudget() {
            return connected()
                    && NetworkRegistry.hasChannel(connection, EventBudgetRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(connection, EventBudgetReceipt.TYPE.id());
        }

        public boolean supportsBudget() {
            return connected()
                    && NetworkRegistry.hasChannel(connection, BudgetRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(connection, BudgetReceipt.TYPE.id());
        }
    }

    private record Pending(Session session, UUID exchange, boolean extended, long started, CompletableFuture<Receipt> response) {}

    public static CompletableFuture<Receipt> request(Session session, String maidId, Field field, int value) {
        boolean extended = session.supportsBudget();
        if (!session.equals(Session.current()) || (!extended && (!session.supported() || field.requiresBudgetChannel()))) {
            return CompletableFuture.failedFuture(new IllegalStateException("Social settings channel unavailable"));
        }
        if (pending != null && !pending.response().isDone()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Social settings request already pending"));
        }
        var response = new CompletableFuture<Receipt>();
        var request = new Request(UUID.randomUUID(), session.level().dimension().location(), maidId, field, value);
        pending = new Pending(session, request.exchange(), extended, System.nanoTime(), response);
        try {
            PacketDistributor.sendToServer(extended ? new BudgetRequest(request) : request);
        } catch (RuntimeException error) {
            pending = null;
            response.completeExceptionally(error);
        }
        return response;
    }

    private record PendingEventBudget(Session session, UUID exchange, long started,
                                      CompletableFuture<EventBudgetReceipt> response) {}

    public static CompletableFuture<EventBudgetReceipt> requestEventBudget(Session session, boolean write, int limit) {
        if (!session.equals(Session.current()) || !session.supportsEventBudget()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Group event budget channel unavailable"));
        }
        if (pendingEventBudget != null && !pendingEventBudget.response().isDone()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Group event budget request already pending"));
        }
        var response = new CompletableFuture<EventBudgetReceipt>();
        var request = new EventBudgetRequest(UUID.randomUUID(), session.level().dimension().location(), write, limit);
        pendingEventBudget = new PendingEventBudget(session, request.exchange(), System.nanoTime(), response);
        try {
            PacketDistributor.sendToServer(request);
        } catch (RuntimeException error) {
            pendingEventBudget = null;
            response.completeExceptionally(error);
        }
        return response;
    }

    public static void receiveEventBudget(EventBudgetReceipt receipt, Player receiver) {
        var current = pendingEventBudget;
        if (current != null && current.session().supportsEventBudget() && current.exchange().equals(receipt.exchange())
                && current.session().player() == receiver && current.session().equals(Session.current())) {
            pendingEventBudget = null;
            current.response().complete(receipt);
        }
    }

    private record PendingSource(Session session, SourceRequest request, long started,
                                 CompletableFuture<AutomaticSource> response) {}

    public static CompletableFuture<AutomaticSource> requestSource(Session session, String maidId) {
        if (!session.equals(Session.current()) || !session.supportsSource()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Automatic source channel unavailable"));
        }
        if (pendingSource != null && !pendingSource.response().isDone()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Automatic source request already pending"));
        }
        var response = new CompletableFuture<AutomaticSource>();
        var request = new SourceRequest(UUID.randomUUID(), session.level().dimension().location(), maidId);
        pendingSource = new PendingSource(session, request, System.nanoTime(), response);
        try {
            PacketDistributor.sendToServer(request);
        } catch (RuntimeException error) {
            pendingSource = null;
            response.completeExceptionally(error);
        }
        return response;
    }

    public static void receiveSource(SourceReceipt receipt, Player receiver) {
        var current = pendingSource;
        if (current != null && current.session().supportsSource() && current.request().equals(receipt.request())
                && current.session().player() == receiver && current.session().equals(Session.current())) {
            pendingSource = null;
            current.response().complete(receipt.source());
        }
    }

    public static void receive(Receipt receipt, Player receiver) {
        receive(receipt, receiver, false);
    }

    public static void receiveBudget(BudgetReceipt packet, Player receiver) {
        receive(packet.receipt(), receiver, true);
    }

    private static void receive(Receipt receipt, Player receiver, boolean extended) {
        Pending current = pending;
        if (current != null && current.extended() == extended
                && (extended ? current.session().supportsBudget() : current.session().supported())
                && current.exchange().equals(receipt.exchange())
                && current.session().player() == receiver && current.session().equals(Session.current())) {
            pending = null;
            current.response().complete(receipt);
        }
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        var budget = pendingEventBudget;
        if (budget != null) {
            if (budget.response().isDone() || !budget.session().equals(Session.current())) {
                pendingEventBudget = null;
                budget.response().cancel(false);
            } else if (System.nanoTime() - budget.started() >= TIMEOUT) {
                pendingEventBudget = null;
                budget.response().completeExceptionally(new IllegalStateException("Group event budget receipt timed out"));
            }
        }
        var source = pendingSource;
        if (source != null) {
            if (source.response().isDone() || !source.session().equals(Session.current())) {
                pendingSource = null;
                source.response().cancel(false);
            } else if (System.nanoTime() - source.started() >= TIMEOUT) {
                pendingSource = null;
                source.response().completeExceptionally(new IllegalStateException("Automatic source receipt timed out"));
            }
        }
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
