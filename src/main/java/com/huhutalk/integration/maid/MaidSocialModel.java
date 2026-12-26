package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.DefaultLLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.request.ChatCompletion;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.ChatCompletionResponse;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.chatbubble.implement.WaitingChatBubbleData;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.chat.SignalDelayManager;
import com.huhutalk.core.voice.PlayerCallSignalService;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.init.ItemMaidPhone;
import com.huhutalk.core.social.SocialModel;
import com.huhutalk.core.space.SpaceService.AutomaticSource;
import com.huhutalk.core.space.SpaceService.SourceStatus;
import com.huhutalk.core.social.SocialModel.Reply;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerPlayer;
import com.huhutalk.core.chat.MaidLanguage;
import net.minecraft.server.MinecraftServer;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Optional TLM boundary for owner-scoped task report text. */
public final class MaidSocialModel {
    private static final Gson GSON = new Gson();

    private MaidSocialModel() {}

    public static Optional<String> roleTemplate(Entity entity) {
        if (!(entity instanceof EntityMaid maid)) return Optional.empty();
        var manager = maid.getAiChatManager();
        if (manager.customSetting != null && !manager.customSetting.isBlank()) {
            return Optional.of(manager.customSetting);
        }
        return manager.getSetting().map(setting -> setting.getSetting(maid, manager.getChatLanguage()))
                .filter(template -> !template.isBlank());
    }

    public static boolean phoneAvailable(ServerPlayer owner, Entity entity, String maidId) {
        return entity instanceof EntityMaid maid && maid.isOwnedBy(owner) && PhoneHelper.hasPhone(maid)
                && IntStream.range(0, owner.getInventory().getContainerSize())
                        .mapToObj(owner.getInventory()::getItem)
                        .anyMatch(stack -> stack.getItem() instanceof ItemMaidPhone)
                && !isOccupied(owner.getServer(), owner.getUUID(), maid, maidId);
    }

    public static boolean archiveLifeMessage(ServerPlayer owner, Entity entity, String maidId, UUID id, String body) {
        return entity instanceof EntityMaid maid && maid.isOwnedBy(owner)
                && ArchiveService.recordMaidLifeMessage(owner.getServer(), owner, maid, maidId, id, body);
    }

    public static boolean hasArchivedLifeMessage(ServerPlayer owner, Entity entity, String maidId, UUID id) {
        return entity instanceof EntityMaid maid && maid.isOwnedBy(owner)
                && ArchiveService.hasMaidLifeMessage(owner.getServer(), owner, maid, maidId, id);
    }

    public static boolean hasSpacePhone(Entity entity) {
        return entity instanceof EntityMaid maid && PhoneHelper.hasPhone(maid);
    }

    public static boolean spaceInteractionAvailable(MinecraftServer server, UUID owner, Entity entity, String maidId) {
        return entity instanceof EntityMaid maid && canUseAutomaticModel(server, owner, maid)
                && !isOccupied(server, owner, maid, maidId)
                && !com.huhutalk.core.agent.AgentGoalService.hasActiveGoal(maid);
    }

    static boolean isOccupied(MinecraftServer server, UUID ownerId, EntityMaid maid, String maidId) {
        var owner = server.getPlayerList().getPlayer(ownerId);
        return VoiceCallService.hasActiveCallForMaid(server, maidId)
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
        return MaidLanguage.resolve(configured, owner == null ? null : owner.getLanguage());
    }

    public record DirectDecision(String provider, String modelName, SocialModel model) {}

    public static Optional<DirectDecision> directDecision(Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !MaidActivityObservation.isEligible(maid)
                || !AIConfig.LLM_ENABLED.get()) return Optional.empty();
        var manager = maid.getAiChatManager();
        String model = manager.getLLMModel();
        if (!(manager.getLLMSite() instanceof LLMOpenAISite site) || !site.enabled() || model.isBlank()
                || (DefaultLLMSite.DEEPSEEK.id().equals(site.id()) && site.secretKey().isBlank())) {
            return Optional.empty();
        }
        return Optional.of(new DirectDecision(site.id(), model, new DirectTransport(site, model, site.url(),
                site.secretKey(), java.util.Map.copyOf(site.headers()), site.isReasoningModel(model),
                site.hasThinkingField())));
    }

    private record DirectTransport(LLMOpenAISite site, String model, String endpoint, String credential,
                                   java.util.Map<String, String> headers, boolean reasoning,
                                   boolean thinking) implements SocialModel.Tracked {
        @Override
        public CompletableFuture<Reply> request(String instruction, String input, SocialModel.DispatchObserver observer) {
            return trackedDecision(site, model, () -> site.enabled() && Objects.equals(endpoint, site.url())
                    && Objects.equals(credential, site.secretKey()) && headers.equals(site.headers())
                    && reasoning == site.isReasoningModel(model) && thinking == site.hasThinkingField())
                    .request(instruction, input, observer);
        }

        @Override
        public String toString() {
            return "DirectTransport";
        }
    }

    public record AutomaticDecision(AutomaticSource source, Optional<SocialModel.Tracked> invocation) {}

    public static AutomaticDecision automaticDecision(MinecraftServer server, UUID owner, Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !canUseAutomaticModel(server, owner, maid)) {
            return unavailable(SourceStatus.MAID_UNAVAILABLE);
        }
        var selection = selectAutomaticModel(maid);
        if (selection.site() == null) return unavailable(selection.status());
        var site = selection.site();
        var manager = maid.getAiChatManager();
        String configuredSite = manager.llmSite;
        String configuredModel = manager.llmModel;
        String credential = site.secretKey();
        var source = new AutomaticSource(SourceStatus.AVAILABLE,
                AutomaticSource.publicLabel(site.id()), AutomaticSource.publicLabel(selection.model()));
        SocialModel.Tracked invocation = trackedDecision(site, selection.model(), () -> {
            if (!canUseAutomaticModel(server, owner, maid) || !Objects.equals(configuredSite, manager.llmSite)
                    || !Objects.equals(configuredModel, manager.llmModel)
                    || !Objects.equals(credential, site.secretKey())) return false;
            var current = selectAutomaticModel(maid);
            return current.site() == site && selection.model().equals(current.model());
        });
        return new AutomaticDecision(source, Optional.of((instruction, input, observer) -> observer == null
                ? CompletableFuture.completedFuture(new Reply(Status.FAILED, null, "dispatch_denied", null))
                : invocation.request(instruction, input, observer)));
    }

    private static boolean canUseAutomaticModel(MinecraftServer server, UUID owner, EntityMaid maid) {
        return server != null && server.isSameThread() && maid.getServer() == server && maid.isTame()
                && owner != null && owner.equals(maid.getOwnerUUID())
                && MaidActivityObservation.isEligible(maid) && PhoneHelper.hasPhone(maid);
    }

    private static AutomaticDecision unavailable(SourceStatus status) {
        return new AutomaticDecision(AutomaticSource.unavailable(status), Optional.empty());
    }

    record AutomaticSelection(SourceStatus status, LLMOpenAISite site, String model) {
        private AutomaticSelection(SourceStatus status) { this(status, null, ""); }
    }

    private static AutomaticSelection selectAutomaticModel(EntityMaid maid) {
        var manager = maid.getAiChatManager();
        return selectAutomaticModel(AIConfig.LLM_ENABLED.get(), manager.llmSite, manager.llmModel,
                manager::getLLMSite, manager::getLLMModel, AvailableSites::getLLMSite);
    }

    static AutomaticSelection selectAutomaticModel(boolean enabled, String configuredSite, String configuredModel,
                                                   Supplier<LLMSite> privateSite, Supplier<String> privateModel,
                                                   Function<String, LLMSite> explicitSite) {
        if (!enabled) return new AutomaticSelection(SourceStatus.LLM_DISABLED);
        boolean inherits = configuredSite == null || configuredSite.isBlank();
        LLMSite selected = inherits ? privateSite.get() : explicitSite.apply(configuredSite);
        if (selected == null) return new AutomaticSelection(SourceStatus.SITE_MISSING);
        if (!selected.enabled()) return new AutomaticSelection(SourceStatus.SITE_DISABLED);
        if (!(selected instanceof LLMOpenAISite site) || site.models().isEmpty()) {
            return new AutomaticSelection(SourceStatus.MODEL_MISSING);
        }
        String model = inherits ? privateModel.get() : configuredModel;
        if (!inherits && (model == null || model.isBlank())) model = site.getDefaultModel();
        if (model == null || model.isBlank() || !site.models().containsKey(model)) {
            return new AutomaticSelection(SourceStatus.MODEL_MISSING);
        }
        if (DefaultLLMSite.DEEPSEEK.id().equals(site.id()) && site.secretKey().isBlank()) {
            return new AutomaticSelection(SourceStatus.CREDENTIAL_MISSING);
        }
        return new AutomaticSelection(SourceStatus.AVAILABLE, site, model);
    }

    static SocialModel.Tracked trackedDecision(LLMOpenAISite site, String model, BooleanSupplier stillCurrent) {
        return (instruction, input, observer) -> {
            if (!stillCurrent.getAsBoolean()) {
                return CompletableFuture.completedFuture(new Reply(Status.FAILED, null, "model_source_changed", null));
            }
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

}
