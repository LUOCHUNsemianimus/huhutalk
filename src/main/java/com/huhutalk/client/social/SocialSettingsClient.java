package com.huhutalk.client.social;

import com.huhutalk.client.network.ServerFeatureClient;
import com.huhutalk.network.SocialSettingsPayloads.*;
import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.PacketTransport;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

import java.util.UUID;
import java.util.function.Consumer;

@Mod.EventBusSubscriber(modid = "huhutalk", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class SocialSettingsClient {
    public record Session(net.minecraft.client.multiplayer.ClientPacketListener connection,
                          net.minecraft.client.multiplayer.ClientLevel level,
                          net.minecraft.client.player.LocalPlayer player) {
        public static Session current() {
            var client = net.minecraft.client.Minecraft.getInstance();
            var listener = client.getConnection();
            if (listener == null || !listener.getConnection().isConnected()
                    || client.level == null || client.player == null) return null;
            return new Session(listener, client.level, client.player);
        }
    }

    private static Pending<Receipt> settings;
    private static Pending<EventBudgetReceipt> budget;
    private static Pending<SourceReceipt> source;

    private SocialSettingsClient() {}

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            var registrar = PacketTransport.registrar();
            registrar.playToClient(SourceReceipt.TYPE, SourceReceipt.CODEC, (reply, context) -> {
                if (matches(source, reply.exchange())) {
                    var callback = source.callback();
                    source = null;
                    callback.accept(reply);
                }
            });
            registrar.playToClient(Receipt.TYPE, Receipt.CODEC, (reply, context) -> {
                if (matches(settings, reply.exchange())) {
                    var callback = settings.callback();
                    settings = null;
                    callback.accept(reply);
                }
            });
            registrar.playToClient(EventBudgetReceipt.TYPE, EventBudgetReceipt.CODEC, (reply, context) -> {
                if (matches(budget, reply.exchange())) {
                    var callback = budget.callback();
                    budget = null;
                    callback.accept(reply);
                }
            });
        });
    }

    public static boolean request(String maidId, Field field, int value, Consumer<Receipt> callback) {
        var player = Minecraft.getInstance().player;
        if (player == null || !ServerFeatureClient.socialSettings()) return false;
        var request = new Request(UUID.randomUUID(), player.level().dimension().location(), maidId, field, value);
        settings = new Pending<>(connection(), request.dimension(), request.exchange(), callback);
        send(request);
        return true;
    }

    public static boolean eventBudget(boolean write, int limit, Consumer<EventBudgetReceipt> callback) {
        var player = Minecraft.getInstance().player;
        if (player == null || !ServerFeatureClient.socialSettings()) return false;
        var request = new EventBudgetRequest(UUID.randomUUID(), player.level().dimension().location(), write, limit);
        budget = new Pending<>(connection(), request.dimension(), request.exchange(), callback);
        send(request);
        return true;
    }

    public static boolean source(String maidId, Consumer<SourceReceipt> callback) {
        var player = Minecraft.getInstance().player;
        if (player == null || !ServerFeatureClient.socialSettings()) return false;
        var request = new SourceRequest(UUID.randomUUID(), player.level().dimension().location(), maidId);
        source = new Pending<>(connection(), request.dimension(), request.exchange(), callback);
        send(request);
        return true;
    }

    private static void send(CustomPacketPayload request) {
        PacketTransport.sendToServer(request);
    }

    private static Connection connection() {
        var listener = Minecraft.getInstance().getConnection();
        return listener == null ? null : listener.getConnection();
    }

    private static boolean matches(Pending<?> pending, UUID exchange) {
        var player = Minecraft.getInstance().player;
        return pending != null && pending.connection() == connection() && player != null
                && pending.dimension().equals(player.level().dimension().location())
                && pending.exchange().equals(exchange);
    }

    private record Pending<T>(Connection connection, ResourceLocation dimension, UUID exchange, Consumer<T> callback) {}
}
