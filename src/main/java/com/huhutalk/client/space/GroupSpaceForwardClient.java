package com.huhutalk.client.space;

import com.huhutalk.client.network.ServerFeatureClient;
import com.huhutalk.network.GroupSpaceForwardPayloads.Outcome;
import com.huhutalk.network.GroupSpaceForwardPayloads.Request;
import com.huhutalk.network.GroupSpaceForwardPayloads.Result;
import com.huhutalk.network.transport.PacketTransport;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class GroupSpaceForwardClient {
    private static Pending pending;

    private GroupSpaceForwardClient() {}

    public static boolean available() {
        return Minecraft.getInstance().player != null && ServerFeatureClient.groupSpaceForward();
    }

    public static CompletableFuture<Outcome> submit(UUID request, UUID group, UUID post) {
        var player = Minecraft.getInstance().player;
        if (!available() || pending != null && pending.player() == player && !pending.future().isDone()) {
            return CompletableFuture.completedFuture(Outcome.REJECTED);
        }
        var future = new CompletableFuture<Outcome>().completeOnTimeout(Outcome.FAILED, 15, TimeUnit.SECONDS);
        pending = new Pending(player, request, future);
        PacketTransport.sendToServer(new Request(request, group, post));
        return future;
    }

    public static void receive(Result result, Player player) {
        if (pending == null || player != Minecraft.getInstance().player || pending.player() != player
                || !pending.request().equals(result.id())) return;
        var completed = pending;
        pending = null;
        completed.future().complete(result.outcome());
    }

    private record Pending(Player player, UUID request, CompletableFuture<Outcome> future) {}
}
