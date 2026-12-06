package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAIClient;
import com.huhutalk.core.social.SocialPolicyStore;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.ChatCompletionResponse;
import com.google.gson.JsonSyntaxException;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.voice.VoiceCallService;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class AutonomousChatAccounting {
    private final MinecraftServer server;
    private final SocialPolicyStore.Scope scope;
    private final LLMSite site;
    private final ServerPlayer owner;
    private final ServerGamePacketListenerImpl connection;
    private final AutonomousChatAccounting root;
    private Runnable firstDispatch;
    private boolean dispatchStarted;

    private final AtomicBoolean finished = new AtomicBoolean();
    private final Map<HttpRequest, Exchange> exchanges = new IdentityHashMap<>();

    AutonomousChatAccounting(MinecraftServer server, ServerPlayer owner, UUID ownerId, String stableId, LLMSite site) {
        this.server = server;
        this.scope = new SocialPolicyStore.Scope(ownerId, stableId);
        this.site = site;
        this.owner = owner;
        this.connection = owner.connection;
        this.root = this;
    }

    private AutonomousChatAccounting(AutonomousChatAccounting parent) {
        server = parent.server;
        scope = parent.scope;
        site = parent.site;
        owner = parent.owner;
        connection = parent.connection;
        root = parent.root;
    }

    public interface Continuation {
        AutonomousChatAccounting huhutalk$continuation();
        boolean huhutalk$inherit(AutonomousChatAccounting parent);
    }

    public static AutonomousChatAccounting of(LLMCallback callback) {
        if (callback instanceof HuhuTalkChatCallback chat && chat.autonomousAccounting() != null) {
            return chat.autonomousAccounting();
        }
        return callback instanceof Continuation marked ? marked.huhutalk$continuation() : null;
    }

    public AutonomousChatAccounting child() {
        return new AutonomousChatAccounting(this);
    }

    public boolean sameChain(AutonomousChatAccounting other) {
        return other != null && root == other.root;
    }

    static boolean sameSpeaker(Object parentMaid, Object childMaid) {
        return parentMaid != null && parentMaid == childMaid;
    }

    public static boolean markContinuation(LLMCallback parent, LLMCallback child, LLMClient client) {
        var accounting = of(parent);
        if (accounting == null) return true;
        if (!accounting.active() || !supports(client) || !sameSpeaker(parent.getMaid(), child.getMaid())
                || (child instanceof HuhuTalkChatCallback phone && phone.getSender() != accounting.owner)) {
            return false;
        }
        if (parent == child) return true;
        var existing = of(child);
        if (existing != null) return accounting.sameChain(existing);
        return child instanceof Continuation marker && marker.huhutalk$inherit(accounting);
    }

    void onFirstDispatch(Runnable action) {
        firstDispatch = action;
    }

    boolean dispatchStarted() {
        return dispatchStarted;
    }

    private boolean running() {
        return server.isRunning() && !server.isStopped() && ServerLifecycleHooks.getCurrentServer() == server;
    }

    public void onServer(Runnable action) {
        if (!running()) return;
        if (server.isSameThread()) action.run();
        else server.execute(() -> {
            if (running()) action.run();
        });
    }

    public boolean live(LLMCallback callback) {
        return active() && liveAfterSuccess(callback);
    }

    boolean liveAfterSuccess(LLMCallback callback) {
        if (!running() || server.getPlayerList().getPlayer(scope.owner()) != owner
                || owner.getServer() != server || owner.connection != connection || !connection.isAcceptingMessages()
                || !owner.isAlive() || owner.isRemoved()) return false;
        var maid = MaidChatHandler.findMaidByStableId(server, scope.maidId());
        if (maid == null || maid != callback.getMaid() || !maid.isAlive() || maid.isRemoved()
                || !maid.isOwnedBy(owner) || !site.enabled() || maid.getAiChatManager().getLLMSite() != site
                || VoiceCallService.hasActiveCallForMaid(scope.maidId())) return false;
        try {
            var effective = SpaceService.socialPolicy(server).effective(scope);
            return effective.privateChat() && effective.social();
        } catch (IOException failure) {
            LogUtils.getLogger().error("Could not check autonomous narration authorization", failure);
            return false;
        }
    }

    static boolean supports(LLMClient client) {
        return client != null && client.getClass() == LLMOpenAIClient.class;
    }

    boolean active() {
        return !finished.get();
    }

    boolean finish() {
        return finished.compareAndSet(false, true);
    }

    public void requireLiveTool(LLMCallback callback) {
        if (!server.isSameThread() || !live(callback)) throw new Denied();
    }

    public static boolean isDenied(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) {
            failure = failure.getCause();
        }
        return failure instanceof Denied;
    }

    public <T> CompletableFuture<HttpResponse<T>> send(LLMCallback callback, LLMSite actualSite, String model,
            HttpClient client, HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        if (!running()) return CompletableFuture.failedFuture(new Denied());
        if (server.isSameThread()) return sendOnServer(callback, actualSite, model, client, request, handler);
        return server.submit(() -> sendOnServer(callback, actualSite, model, client, request, handler))
                .thenCompose(response -> response);
    }

    private <T> CompletableFuture<HttpResponse<T>> sendOnServer(LLMCallback callback, LLMSite actualSite, String model,
            HttpClient client, HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        if (!live(callback) || actualSite != site || model == null || model.isBlank()
                || !model.equals(callback.getMaid().getAiChatManager().getLLMModel())) {
            return CompletableFuture.failedFuture(new Denied());
        }
        try {
            var policy = SpaceService.socialPolicy(server);
            var admission = policy.beginAutonomousNarration(scope, System.currentTimeMillis(), site.id(), model);
            if (admission.admission() != SocialPolicyStore.Admission.RESERVED) {
                return CompletableFuture.failedFuture(new Denied());
            }
            var exchange = new Exchange(policy, admission.request());
            synchronized (exchanges) {
                exchanges.put(request, exchange);
            }
            try {
                return client.sendAsync(request, headers -> {
                    onServer(() -> exchange.observe(headers.statusCode(), null));
                    return handler.apply(headers);
                });
            } finally {
                // A synchronous transport failure leaves the signed receipt UNKNOWN.
                if (!dispatchStarted) {
                    dispatchStarted = true;
                    Runnable notification = firstDispatch;
                    firstDispatch = null;
                    if (notification != null) {
                        try {
                            notification.run();
                        } catch (RuntimeException failure) {
                            LogUtils.getLogger().warn("Autonomous narration dispatch notification failed", failure);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    public void observeLateResponse(HttpRequest request, HttpResponse<String> response) {
        if (response == null || response.statusCode() != 200) return;
        try {
            var completion = LLMClient.GSON.fromJson(response.body(), ChatCompletionResponse.class);
            if (completion != null && completion.getUsage() != null) {
                observeUsage(request, response.statusCode(), completion.getUsage().getTotalTokens());
            }
        } catch (JsonSyntaxException failure) {
            LogUtils.getLogger().warn("Invalid late autonomous narration response", failure);
        }
    }

    public void discardResponse(LLMCallback callback, HttpRequest request) {
        if (callback instanceof HuhuTalkChatCallback phone) {
            synchronized (exchanges) {
                if (!exchanges.isEmpty() && !(exchanges.size() == 1 && exchanges.containsKey(request))) return;
            }
            phone.abandon();
        }
    }

    public void observeUsage(HttpRequest request, int status, int tokens) {
        Exchange exchange;
        synchronized (exchanges) {
            exchange = exchanges.get(request);
        }
        var usage = positiveUsage(tokens);
        if (exchange != null && usage != null) exchange.observe(status, usage);
    }

    static SocialPolicyStore.Usage positiveUsage(int tokens) {
        return tokens > 0 ? new SocialPolicyStore.Usage(tokens) : null;
    }

    public void complete(HttpRequest request) {
        Exchange exchange;
        synchronized (exchanges) {
            exchange = exchanges.remove(request);
        }
        if (exchange != null) exchange.complete();
    }

    private final class Exchange {
        private final SocialPolicyStore policy;
        private final SocialPolicyStore.Request receipt;

        private Exchange(SocialPolicyStore policy, SocialPolicyStore.Request receipt) {
            this.policy = policy;
            this.receipt = receipt;
        }

        void observe(int status, SocialPolicyStore.Usage usage) {
            try {
                if (!running() || SpaceService.socialPolicy(server) != policy) return;
                policy.observeAutonomousNarration(receipt, status, usage);
            } catch (IOException failure) {
                LogUtils.getLogger().error("Could not record autonomous narration response {}", receipt.id(), failure);
            }
        }

        void complete() {
            try {
                if (!running() || SpaceService.socialPolicy(server) != policy) return;
                policy.settle(receipt.id(), SocialPolicyStore.Status.UNKNOWN, "transport_finished", null, null);
            } catch (IOException failure) {
                LogUtils.getLogger().error("Could not settle autonomous narration {}", receipt.id(), failure);
            }
        }
    }

    private static final class Denied extends IllegalStateException {
        Denied() {
            super("Autonomous narration dispatch denied");
        }
    }
}
