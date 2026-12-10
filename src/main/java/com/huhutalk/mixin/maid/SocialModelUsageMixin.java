package com.huhutalk.mixin.maid;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.service.ResponseCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.request.ResponseFormat;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.ChatCompletionResponse;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.Message;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.core.chat.CommentMaidSpaceTool;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.chat.AutonomousChatAccounting;
import com.huhutalk.core.agent.AgentBackgroundPlanner;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.huhutalk.core.social.SocialModel.DispatchObserver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.util.concurrent.CompletableFuture;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.request.ChatCompletion;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAIClient", remap = false)
abstract class SocialModelUsageMixin {
    @Shadow @Final protected LLMOpenAISite site;

    @WrapOperation(method = "chat", at = @At(value = "INVOKE", target =
            "Lcom/github/tartaricacid/touhoulittlemaid/ai/service/llm/openai/request/ChatCompletion;model(Ljava/lang/String;)Lcom/github/tartaricacid/touhoulittlemaid/ai/service/llm/openai/request/ChatCompletion;"), require = 1)
    private ChatCompletion huhutalk$captureModel(ChatCompletion completion, String model,
            Operation<ChatCompletion> original, LLMCallback callback, @Share("narrationModel") LocalRef<String> captured) {
        if (AutonomousChatAccounting.of(callback) != null || AgentBackgroundPlanner.teamExchange(callback) != null) captured.set(model);
        CommentMaidSpaceTool.captureAutomaticModel(callback, model);
        MaidSocialModel.capturePersonaModel(callback, model);
        return original.call(completion, model);
    }

    @WrapOperation(method = "chat", at = @At(value = "INVOKE", target =
            "Ljava/net/http/HttpClient;sendAsync(Ljava/net/http/HttpRequest;Ljava/net/http/HttpResponse$BodyHandler;)Ljava/util/concurrent/CompletableFuture;"), require = 1)
    private <T> CompletableFuture<HttpResponse<T>> huhutalk$observeAutomaticSend(
            HttpClient client, HttpRequest request, HttpResponse.BodyHandler<T> handler,
            Operation<CompletableFuture<HttpResponse<T>>> original, LLMCallback callback,
            @Share("narrationModel") LocalRef<String> captured) {
        var autonomous = AutonomousChatAccounting.of(callback);
        if (autonomous != null) return autonomous.send(callback, site, captured.get(), client, request, handler);
        try {
            var team = AgentBackgroundPlanner.teamExchange(callback);
            if (team != null) {
                if (!team.beforeSend(site, captured.get(), request)) {
                    callback.onFailure(request, new IllegalStateException("Delegated planner dispatch denied"), 0);
                    return CompletableFuture.failedFuture(new IllegalStateException("Delegated planner dispatch denied"));
                }
                HttpResponse.BodyHandler<T> observed = headers -> {
                    team.headers(request, headers.statusCode());
                    return handler.apply(headers);
                };
                return original.call(client, request, observed);
            }
            var comment = CommentMaidSpaceTool.automaticObserver(callback, site.id());
            DispatchObserver observer = comment != null ? comment : MaidSocialModel.personaObserver(callback, site.id());
            if (observer == null) return original.call(client, request, handler);
            HttpResponse.BodyHandler<T> observed = response -> {
                try {
                    observer.response(response.statusCode(), null);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                return handler.apply(response);
            };
            return original.call(client, request, observed);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Redirect(method = "chat", at = @At(value = "INVOKE", target =
            "Lcom/github/tartaricacid/touhoulittlemaid/ai/service/llm/openai/request/ResponseFormat;text()Lcom/github/tartaricacid/touhoulittlemaid/ai/service/llm/openai/request/ResponseFormat;"))
    private ResponseFormat huhutalk$decisionResponseFormat(LLMCallback callback) {
        return MaidSocialModel.isAgreementDecision(callback) ? ResponseFormat.json() : ResponseFormat.text();
    }

    @Inject(method = "onTextCall", at = @At("HEAD"), cancellable = true)
    private void huhutalk$keepDecisionJson(ResponseCallback<ResponseChat> callback, Message message, CallbackInfo ci) {
        String content = message.getContent();
        if (callback instanceof LLMCallback llm && MaidSocialModel.isAgreementDecision(llm)
                || callback instanceof HuhuTalkChatCallback phone && phone.isPrivateOwnerText() && content != null
                    && (content.stripLeading().startsWith("{") || content.stripLeading().startsWith("```"))) {
            // TLM's ResponseChat(String) interprets --- as an in-world display/TTS delimiter.
            callback.onSuccess(new ResponseChat(content, ""));
            ci.cancel();
        }
    }

    @WrapMethod(method = "lambda$chat$0")
    private void huhutalk$finishExchange(LLMCallback callback, HttpRequest request, HttpResponse<String> response,
                                         Throwable failure, Operation<Void> original) {
        var autonomous = AutonomousChatAccounting.of(callback);
        var team = AgentBackgroundPlanner.teamExchange(callback);
        if (team != null) {
            team.finish(request, response, () -> original.call(callback, request, response, failure));
            return;
        }
        if (autonomous == null) {
            original.call(callback, request, response, failure);
            return;
        }
        autonomous.onServer(() -> {
            try {
                if (autonomous.live(callback) && !AutonomousChatAccounting.isDenied(failure)) {
                    original.call(callback, request, response, failure);
                } else {
                    autonomous.observeLateResponse(request, response);
                    autonomous.discardResponse(callback, request);
                }
            } finally {
                autonomous.complete(request);
            }
        });
    }

    @Inject(method = "lambda$handle$1", at = @At("HEAD"))
    private void huhutalk$captureUsage(LLMCallback callback, HttpRequest request, HttpResponse<?> response,
                                        ChatCompletionResponse completion, CallbackInfo ci) throws IOException {
        if (completion != null && completion.getUsage() != null) {
            int totalTokens = completion.getUsage().getTotalTokens();
            var autonomous = AutonomousChatAccounting.of(callback);
            if (autonomous != null) autonomous.observeUsage(request, response.statusCode(), totalTokens);
            MaidSocialModel.recordUsage(callback, totalTokens);

            CommentMaidSpaceTool.recordUsage(callback, totalTokens);
            CommentMaidSpaceTool.observeAutomaticUsage(callback, response.statusCode(), totalTokens);
            MaidSocialModel.observePersonaUsage(callback, response.statusCode(), totalTokens);
        }
    }
}
