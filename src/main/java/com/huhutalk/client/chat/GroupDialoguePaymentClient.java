package com.huhutalk.client.chat;

import com.huhutalk.network.GroupDialoguePaymentPayloads.Action;
import com.huhutalk.network.GroupDialoguePaymentPayloads.BudgetReceipt;
import com.huhutalk.network.GroupDialoguePaymentPayloads.BudgetRequest;
import com.huhutalk.network.GroupDialoguePaymentPayloads.DeepSeekRequest;
import com.huhutalk.network.GroupDialoguePaymentPayloads.PersonalReceipt;
import com.huhutalk.network.GroupDialoguePaymentPayloads.PersonalRequest;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Receipt;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Request;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.function.Consumer;

public final class GroupDialoguePaymentClient {
    private static Pending pending;
    private static ClientPacketListener counterConnection;
    private static long counter;

    public static long nextOperation() {
        var current = Minecraft.getInstance().getConnection();
        if (counterConnection != current) {
            counterConnection = current;
            counter = 0;
        }
        return ++counter;
    }

    private record Pending(ClientPacketListener connection, java.util.UUID exchange, boolean budget, Consumer<Receipt> handler) {}

    private GroupDialoguePaymentClient() {}

    public static boolean available(ClientPacketListener listener) {
        return listener != null && NetworkRegistry.hasChannel(listener, Request.TYPE.id())
                && NetworkRegistry.hasChannel(listener, Receipt.TYPE.id());
    }

    public static boolean budgetAvailable(ClientPacketListener listener) {
        return listener != null && NetworkRegistry.hasChannel(listener, BudgetRequest.TYPE.id())
                && NetworkRegistry.hasChannel(listener, BudgetReceipt.TYPE.id());
    }

    /** The server and this client negotiate the DeepSeek credential channel and its shared receipt. */
    public static boolean deepSeekAvailable(ClientPacketListener listener) {
        return listener != null && NetworkRegistry.hasChannel(listener, DeepSeekRequest.TYPE.id())
                && NetworkRegistry.hasChannel(listener, PersonalReceipt.TYPE.id());
    }

    public static boolean secure(ClientPacketListener listener) {
        if (listener == null) return false;
        var connection = listener.getConnection();
        return connection.isConnected() && (connection.isMemoryConnection()
                ? Minecraft.getInstance().getSingleplayerServer() != null : connection.isEncrypted());
    }

    public static boolean send(ClientPacketListener listener, Request request, long credentialVersion, Consumer<Receipt> handler) {
        if (listener != Minecraft.getInstance().getConnection() || !available(listener) || !secure(listener)) return false;
        boolean budget = request.group() != null && budgetAvailable(listener);
        if (!budget && (request.action() == Action.RESUME || request.group() != null
                && request.action() == Action.ENABLE && request.dailyLimit() <= 0)) return false;
        pending = new Pending(listener, request.exchange(), budget, handler);
        if (budget) {
            PacketDistributor.sendToServer(new BudgetRequest(request));
        } else if (request.group() == null && NetworkRegistry.hasChannel(listener, PersonalRequest.TYPE.id())
                && NetworkRegistry.hasChannel(listener, PersonalReceipt.TYPE.id())) {
            PacketDistributor.sendToServer(new PersonalRequest(request, credentialVersion));
        } else {
            PacketDistributor.sendToServer(request);
        }
        return true;
    }

    /** Stores only a personal DeepSeek SET_LLM credential; older servers never receive this secret. */
    public static boolean sendDeepSeek(ClientPacketListener listener, Request request, Consumer<Receipt> handler) {
        if (request == null || request.action() != Action.SET_LLM || request.group() != null) return false;
        if (listener != Minecraft.getInstance().getConnection() || !deepSeekAvailable(listener)
                || !secure(listener)) return false;
        pending = new Pending(listener, request.exchange(), false, handler);
        PacketDistributor.sendToServer(new DeepSeekRequest(request));
        return true;
    }

    public static void cancel(Consumer<Receipt> handler) {
        if (pending != null && pending.handler() == handler) pending = null;
    }

    public static void receive(Receipt receipt, Player player) {
        receive(receipt, player, false);
    }

    public static void receiveBudget(Receipt receipt, Player player) {
        receive(receipt, player, true);
    }

    private static void receive(Receipt receipt, Player player, boolean budget) {
        if (pending == null || pending.budget() != budget || pending.connection() != Minecraft.getInstance().getConnection()
                || player != Minecraft.getInstance().player || !pending.exchange().equals(receipt.exchange())) return;
        var handler = pending.handler();
        pending = null;
        handler.accept(receipt);
    }
}
