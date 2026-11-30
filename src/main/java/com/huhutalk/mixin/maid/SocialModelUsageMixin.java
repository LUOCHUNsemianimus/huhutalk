package com.huhutalk.mixin.maid;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.service.ResponseCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.request.ResponseFormat;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.ChatCompletionResponse;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.Message;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.core.chat.CommentMaidSpaceTool;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAIClient", remap = false)
abstract class SocialModelUsageMixin {
    @Redirect(method = "chat", at = @At(value = "INVOKE", target =
            "Lcom/github/tartaricacid/touhoulittlemaid/ai/service/llm/openai/request/ResponseFormat;text()Lcom/github/tartaricacid/touhoulittlemaid/ai/service/llm/openai/request/ResponseFormat;"))
    private ResponseFormat huhutalk$decisionResponseFormat(LLMCallback callback) {
        return MaidSocialModel.isAgreementDecision(callback) ? ResponseFormat.json() : ResponseFormat.text();
    }

    @Inject(method = "onTextCall", at = @At("HEAD"), cancellable = true)
    private void huhutalk$keepDecisionJson(ResponseCallback<ResponseChat> callback, Message message, CallbackInfo ci) {
        if (callback instanceof LLMCallback llm && MaidSocialModel.isAgreementDecision(llm)) {
            callback.onSuccess(new ResponseChat(message.getContent(), ""));
            ci.cancel();
        }
    }

    @Inject(method = "lambda$handle$1", at = @At("HEAD"))
    private void huhutalk$captureUsage(LLMCallback callback, HttpRequest request, HttpResponse<?> response,
                                        ChatCompletionResponse completion, CallbackInfo ci) {
        if (completion != null && completion.getUsage() != null) {
            int totalTokens = completion.getUsage().getTotalTokens();
            MaidSocialModel.recordUsage(callback, totalTokens);
            CommentMaidSpaceTool.recordUsage(callback, totalTokens);
        }
    }
}
