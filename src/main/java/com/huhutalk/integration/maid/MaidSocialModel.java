package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.DefaultLLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.request.ChatCompletion;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.ChatCompletionResponse;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.Message;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.chatbubble.implement.WaitingChatBubbleData;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.chat.MaidLanguage;
import com.huhutalk.core.chat.PhoneChatSourceController;
import com.huhutalk.core.chat.SignalDelayManager;
import com.huhutalk.core.social.OutingService.Why;
import com.huhutalk.core.voice.PlayerCallSignalService;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.init.ItemMaidPhone;
import com.huhutalk.core.social.SocialModel;
import com.huhutalk.core.social.SocialModel.Reply;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import com.huhutalk.mixin.maid.CharacterSettingAccessor;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Optional TLM boundary. The model sees only the two messages supplied for this request. */
public final class MaidSocialModel {
    public static Runnable openGroupTyping(Entity entity) {
        return entity instanceof EntityMaid maid && maid.isAlive() && PhoneHelper.hasPhone(maid)
                ? PhoneChatSourceController.openGroupReply(maid) : () -> {};
    }

    public static void groupReplyPublished(Entity entity) {
        if (entity instanceof EntityMaid maid && maid.isAlive() && PhoneHelper.hasPhone(maid)) {
            PhoneChatSourceController.groupReplyPublished(maid);
        }
    }
    private static final Gson GSON = new Gson();
    private MaidSocialModel() {}

    public static Optional<String> roleTemplate(Entity entity) {
        if (!(entity instanceof EntityMaid maid)) return Optional.empty();
        var manager = maid.getAiChatManager();
        if (manager.customSetting != null && !manager.customSetting.isBlank()) {
            return Optional.of(manager.customSetting);
        }
        return manager.getSetting().map(setting -> {
            if (setting instanceof CharacterSettingAccessor accessor) return accessor.huhutalk$getRawSetting();
            throw new IllegalStateException("TLM character setting accessor unavailable");
        }).filter(template -> !template.isBlank());
    }

    public static Why phoneGate(ServerPlayer owner, Entity entity, String maidId) {
        if (!(entity instanceof EntityMaid maid) || !maid.isOwnedBy(owner) || !PhoneHelper.hasPhone(maid)
                || !owner.getInventory().contains(stack -> stack.getItem() instanceof ItemMaidPhone)) {
            return Why.PHONE_UNAVAILABLE;
        }
        return isOccupied(owner, maid, maidId) ? Why.BUSY : Why.CHOSEN;
    }

    static boolean isOccupied(ServerPlayer owner, EntityMaid maid, String maidId) {
        return isOccupied(owner.getServer(), owner.getUUID(), maid, maidId);
    }

    static boolean isOccupied(MinecraftServer server, UUID ownerId, EntityMaid maid, String maidId) {
        var owner = server.getPlayerList().getPlayer(ownerId);
        return VoiceCallService.hasActiveCallForMaid(maidId)
                || VoiceCallService.hasActiveCallForPlayer(server, ownerId)
                || PlayerCallSignalService.hasActiveCall(server, ownerId)
                || HuhuTalkChatCallback.isPhoneChatActive(maid)
                || (owner != null && SignalDelayManager.hasPendingReply(owner, maidId))
                || maid.getChatBubbleManager().getChatBubbleDataCollection().chatBubbles().values().stream()
                        .anyMatch(WaitingChatBubbleData.class::isInstance);
    }

    public static String chatLanguage(Entity entity) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected maid");
        String configured = maid.getAiChatManager().chatLanguage;
        if (MaidLanguage.isValid(configured)) return MaidLanguage.resolve(configured, null);
        MinecraftServer server = maid.getServer();
        UUID ownerId = maid.getOwnerUUID();
        if (server == null || !server.isSameThread() || ownerId == null) {
            return MaidLanguage.resolve(configured, null);
        }
        ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
        return MaidLanguage.resolve(configured, owner == null ? null : owner.clientInformation().language());
    }

    public static boolean archiveOuting(ServerPlayer owner, Entity entity, String maidId, UUID episode, String body) {
        return entity instanceof EntityMaid maid
                && ArchiveService.recordMaidOuting(owner.getServer(), owner, maid, maidId, episode, body);
    }

    public static boolean hasArchivedOuting(ServerPlayer owner, Entity entity, String maidId, UUID episode) {
        return entity instanceof EntityMaid maid
                && ArchiveService.hasMaidOuting(owner.getServer(), owner, maid, maidId, episode);
    }

    public static boolean archiveLifeMessage(ServerPlayer owner, Entity entity, String maidId, UUID batch, String body) {
        return entity instanceof EntityMaid maid
                && ArchiveService.recordMaidLifeMessage(owner.getServer(), owner, maid, maidId, batch, body);
    }

    public static boolean hasArchivedLifeMessage(ServerPlayer owner, Entity entity, String maidId, UUID message) {
        return entity instanceof EntityMaid maid
                && ArchiveService.hasMaidLifeMessage(owner.getServer(), owner, maid, maidId, message);
    }

    /** Use the configured transport and OpenAI wire types, preserving the raw model message. */
    public static Optional<SocialModel> lifeDecision(Entity entity) {
        return directDecision(entity).map(DirectDecision::model);
    }

    public record DirectDecision(String provider, String modelName, SocialModel model) {}

    public static Optional<DirectDecision> directDecision(Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !MaidSpacePublishing.isEligible(maid)
                || !AIConfig.LLM_ENABLED.get()) return Optional.empty();
        var manager = maid.getAiChatManager();
        String model = manager.getLLMModel();
        if (!(manager.getLLMSite() instanceof LLMOpenAISite site) || !site.enabled() || model.isBlank()
                || (DefaultLLMSite.DEEPSEEK.id().equals(site.id()) && site.secretKey().isBlank())) {
            return Optional.empty();
        }
        SocialModel.Tracked decision = (instruction, input, observer) -> {
            var payload = ChatCompletion.create().model(model);
            if (site.isReasoningModel(model)) payload.developerChat(instruction);
            else payload.systemChat(instruction);
            payload.userChat(input);
            if (site.hasThinkingField()) payload.disableThinking();
            String body = SpaceSampling.apply(GSON.toJson(payload), observer != null && observer.freeThought(),
                    site.id(), DefaultLLMSite.DEEPSEEK.id(), site.url(), model, site.isReasoningModel(model));
            var request = HttpRequest.newBuilder(URI.create(site.url()))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + site.secretKey())
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            site.headers().forEach(request::header);
            var built = request.build();
            if (observer == null) {
                return LLMSite.LLM_HTTP_CLIENT.sendAsync(built, HttpResponse.BodyHandlers.ofString())
                        .thenApply(MaidSocialModel::lifeReply).orTimeout(65, TimeUnit.SECONDS);
            }
            try {
                if (!observer.beforeSend(site.id(), model)) {
                    return CompletableFuture.completedFuture(new Reply(Status.FAILED, null, "dispatch_denied", null));
                }
            } catch (java.io.IOException failure) {
                return CompletableFuture.failedFuture(failure);
            }
            return LLMSite.LLM_HTTP_CLIENT.sendAsync(built, info -> {
                observeResponse(observer, info.statusCode(), null);
                return HttpResponse.BodyHandlers.ofString().apply(info);
            }).thenApply(response -> {
                Reply reply = lifeReply(response);
                if (reply.usage() != null) observeResponse(observer, response.statusCode(), reply.usage());
                return reply;
            }).copy().orTimeout(65, TimeUnit.SECONDS);
        };
        return Optional.of(new DirectDecision(site.id(), model, decision));
    }

    private static void observeResponse(SocialModel.DispatchObserver observer, int status, Usage usage) {
        try {
            observer.response(status, usage);
        } catch (java.io.IOException failure) {
            throw new java.util.concurrent.CompletionException(failure);
        }
    }

    private static Reply lifeReply(HttpResponse<String> response) {
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            return new Reply(Status.FAILED, null, "http_" + response.statusCode(), null);
        }
        try {
            var completion = GSON.fromJson(response.body(), ChatCompletionResponse.class);
            if (completion == null) return new Reply(Status.FAILED, null, "invalid_model_response", null);
            var tokens = completion.getUsage();
            Usage usage = tokens != null && tokens.getTotalTokens() > 0 ? new Usage(tokens.getTotalTokens()) : null;
            var choices = completion.getChoices();
            var message = choices == null || choices.length == 0 || choices[0] == null
                    ? null : choices[0].getMessage();
            if (message == null) return new Reply(Status.FAILED, null, "empty_response", usage);
            if (message.hasToolCall()) return new Reply(Status.FAILED, null, "unexpected_tool_call", usage);
            return new Reply(Status.SUCCEEDED, message.getContent(), "response", usage);
        } catch (JsonParseException malformed) {
            return new Reply(Status.FAILED, null, "invalid_model_response", null);
        }
    }

    public static Optional<SocialModel> available(Entity entity) {
        return configuredDecision(entity, false, 65);
    }

    public static Optional<SocialModel> agreementDecision(Entity entity) {
        return configuredDecision(entity, true, 20);
    }

    private static Optional<SocialModel> configuredDecision(Entity entity, boolean agreement, int timeoutSeconds) {
        if (!(entity instanceof EntityMaid maid) || !MaidSpacePublishing.isEligible(maid)
                || !AIConfig.LLM_ENABLED.get()) return Optional.empty();
        var manager = maid.getAiChatManager();
        var site = manager.getLLMSite();
        // TLM's built-in OpenAI-compatible client honors needAddTools.
        String model = manager.getLLMModel();
        if (!(site instanceof LLMOpenAISite openAI) || !site.enabled() || model.isBlank()
                || (DefaultLLMSite.DEEPSEEK.id().equals(site.id()) && openAI.secretKey().isBlank())) {
            return Optional.empty();
        }
        SocialModel.Tracked decision = (instruction, input, observer) -> {
            if (agreement && (manager.getLLMSite() != site || !model.equals(manager.getLLMModel()))) {
                return CompletableFuture.completedFuture(new Reply(Status.FAILED, null, "model_changed", null));
            }
            var callback = new SocialCallback(manager, instruction, input, agreement,
                    observer == null ? null : (provider, actualModel) ->
                            MaidSpacePublishing.isEligible(maid) && AIConfig.LLM_ENABLED.get()
                            && manager.getLLMSite() == site && site.enabled()
                            && (!DefaultLLMSite.DEEPSEEK.id().equals(site.id()) || !openAI.secretKey().isBlank())
                            && site.id().equals(provider) && model.equals(actualModel)
                            && model.equals(manager.getLLMModel()) && observer.beforeSend(provider, actualModel),
                    observer);
            try {
                site.client().chat(callback);
            } catch (RuntimeException failure) {
                // The client may already have submitted the request, so the charge is unresolved.
                callback.finish(Status.UNKNOWN, null, "dispatch_error");
            }
            return callback.response.completeOnTimeout(new Reply(Status.UNKNOWN, null, "no_callback", null),
                    timeoutSeconds, TimeUnit.SECONDS);
        };
        // Only the exact site used by SPACE guarantees the mixin's transport.
        if (!agreement && site.getClass() == LLMOpenAISite.class) return Optional.of(decision);
        return Optional.of(decision::request);
    }

    @FunctionalInterface
    private interface PersonaSend {
        boolean begin(String provider, String model) throws IOException;
    }

    public static void capturePersonaModel(LLMCallback callback, String model) {
        if (callback instanceof SocialCallback social && social.observer != null) {
            social.transportModel = model;
        }
    }

    public static SocialModel.DispatchObserver personaObserver(LLMCallback callback, String provider)
            throws IOException {
        if (!(callback instanceof SocialCallback social) || social.observer == null) return null;
        if (social.transportModel == null || !social.send.begin(provider, social.transportModel)) {
            throw new IllegalStateException("Persona dispatch no longer authorized");
        }
        return social.observer;
    }

    public static void observePersonaUsage(LLMCallback callback, int status, int totalTokens) throws IOException {
        if (callback instanceof SocialCallback social && social.observer != null && totalTokens > 0) {
            social.observer.response(status, new Usage(totalTokens));
        }
    }

    public static void recordUsage(LLMCallback callback, int totalTokens) {
        if (callback instanceof SocialCallback social && totalTokens > 0) {
            social.usage = new Usage(totalTokens);
        }
    }

    public static boolean isAgreementDecision(LLMCallback callback) {
        return callback instanceof SocialCallback social && social.agreement;
    }

    private static final class SocialCallback extends LLMCallback {
        private final CompletableFuture<Reply> response = new CompletableFuture<>();
        private final boolean agreement;
        private volatile Usage usage;

        private final PersonaSend send;
        private final SocialModel.DispatchObserver observer;
        private String transportModel;

        SocialCallback(MaidAIChatManager manager, String instruction, String input, boolean agreement,
                       PersonaSend send, SocialModel.DispatchObserver observer) {
            super(manager, new ArrayList<>(List.of(LLMMessage.systemChat(manager.getMaid(), instruction),
                    LLMMessage.userChat(manager.getMaid(), input))), true);
            needAddTools = false;
            this.agreement = agreement;
            this.send = send;
            this.observer = observer;
        }

        @Override
        public boolean shouldCacheTokenUsage() {
            return false;
        }

        @Override
        public void onSuccess(ResponseChat result) {
            if (result == null || result.getChatText() == null || result.getChatText().isBlank()) {
                finish(Status.FAILED, null, "empty_response");
            } else {
                finish(Status.SUCCEEDED, result.getChatText(), "response");
            }
        }

        @Override
        public void onFailure(HttpRequest request, Throwable failure, int errorCode) {
            finish(Status.FAILED, null, "model_error_" + errorCode);
        }

        @Override
        public void onFunctionCall(Message message, LLMClient client) {
            finish(Status.FAILED, null, "unexpected_tool_call");
        }

        private void finish(Status status, String text, String result) {
            response.complete(new Reply(status, text, result, usage));
        }
    }
}
