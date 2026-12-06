package com.huhutalk.client.space;

import com.huhutalk.network.GroupSpaceForwardPayloads.Outcome;
import com.huhutalk.network.GroupSpaceForwardPayloads.Request;
import com.huhutalk.network.GroupSpaceForwardPayloads.Result;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class GroupSpaceForwardClient {
    private static Pending pending;

    private GroupSpaceForwardClient() {}

    public static boolean available() {
        var client = Minecraft.getInstance();
        var connection = client.getConnection();
        return connection != null && client.player != null
                && NetworkRegistry.hasChannel(connection, Request.TYPE.id())
                && NetworkRegistry.hasChannel(connection, Result.TYPE.id());
    }

    public static CompletableFuture<Outcome> submit(UUID request, UUID group, UUID postId) {
        var client = Minecraft.getInstance();
        if (!available()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Group space forwarding unavailable"));
        }
        if (pending != null && pending.player() == client.player && !pending.future().isDone()) {
            return CompletableFuture.completedFuture(Outcome.BUSY);
        }
        var future = new CompletableFuture<Outcome>().orTimeout(15, java.util.concurrent.TimeUnit.SECONDS);
        pending = new Pending(client.player, request, future);
        PacketDistributor.sendToServer(new Request(request, group, postId));
        return future;
    }

    public static void receive(Result result, Player player) {
        if (pending == null || player != Minecraft.getInstance().player
                || player != pending.player() || !result.id().equals(pending.request())) return;
        var completed = pending;
        pending = null;
        completed.future().complete(result.outcome());
    }

    private record Pending(Player player, UUID request, CompletableFuture<Outcome> future) {}
}
