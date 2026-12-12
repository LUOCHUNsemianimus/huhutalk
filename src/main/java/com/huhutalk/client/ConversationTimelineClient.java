package com.huhutalk.client;

import com.huhutalk.client.network.ServerFeatureClient;
import com.huhutalk.network.ConversationArchivePayloads;
import com.huhutalk.network.ConversationTimelinePayloads;
import com.huhutalk.network.ServerFeaturePayloads;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.PayloadRegistrar;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;

/** Client-thread entry points. A new request supersedes the previous request of the same kind. */
public final class ConversationTimelineClient {
    private static Connection supportedConnection;
    private static Pending<ConversationTimelinePayloads.Result> timeline;
    private static Pending<ConversationArchivePayloads.Result> archive;

    private ConversationTimelineClient() {}

    private record Pending<T>(Connection connection, UUID id, Consumer<T> receive) {
        boolean matches(UUID response) {
            return connection == activeConnection() && id.equals(response);
        }
    }

    private static Connection activeConnection() {
        var listener = Minecraft.getInstance().getConnection();
        return listener == null ? null : listener.getConnection();
    }

    public static void receiveFeatures(ServerFeaturePayloads.FeatureReply reply, UUID acceptedSession) {
        if (reply.nonce().equals(acceptedSession)
                && (reply.features() & ServerFeaturePayloads.CONVERSATION_WINDOWS_V1) != 0) {
            supportedConnection = activeConnection();
        }
    }

    public static boolean supportsWindows() {
        var active = activeConnection();
        if (active == null || !active.isConnected()) return false;
        ServerFeatureClient.maidDirectorySession();
        return active == supportedConnection;
    }

    public static boolean read(ConversationTimelinePayloads.Read request,
                               Consumer<ConversationTimelinePayloads.Result> receive) {
        if (!supportsWindows()) return false;
        timeline = new Pending<>(supportedConnection, request.id(), receive);
        PacketDistributor.sendToServer(request);
        return true;
    }

    public static boolean read(ConversationArchivePayloads.Read request,
                               Consumer<ConversationArchivePayloads.Result> receive) {
        if (!supportsWindows()) return false;
        archive = new Pending<>(supportedConnection, request.id(), receive);
        PacketDistributor.sendToServer(request);
        return true;
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.playToClient(ConversationTimelinePayloads.Result.TYPE, ConversationTimelinePayloads.Result.CODEC,
                (result, context) -> context.enqueueWork(() -> {
                    var pending = timeline;
                    if (pending != null && pending.matches(result.id())) {
                        timeline = null;
                        pending.receive().accept(result);
                    }
                }));
        registrar.playToClient(ConversationArchivePayloads.Result.TYPE, ConversationArchivePayloads.Result.CODEC,
                (result, context) -> context.enqueueWork(() -> {
                    var pending = archive;
                    if (pending != null && pending.matches(result.id())) {
                        archive = null;
                        pending.receive().accept(result);
                    }
                }));
    }
}
