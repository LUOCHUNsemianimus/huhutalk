package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.ToolCall;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.huhutalk.core.chat.AutonomousChatAccounting;
import org.spongepowered.asm.mixin.Unique;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback", remap = false)
abstract class MaidPrivateToolHistoryMixin implements AutonomousChatAccounting.Continuation {
    @Unique private volatile AutonomousChatAccounting huhutalk$accounting;

    @Override
    public AutonomousChatAccounting huhutalk$continuation() {
        return huhutalk$accounting;
    }

    @Override
    public synchronized boolean huhutalk$inherit(AutonomousChatAccounting parent) {
        if (huhutalk$accounting == null) huhutalk$accounting = parent.child();
        return parent.sameChain(huhutalk$accounting);
    }

    @WrapOperation(method = "lambda$onFunctionCall$2", at = @At(value = "INVOKE", target =
            "Lcom/github/tartaricacid/touhoulittlemaid/ai/service/llm/LLMClient;chat(Lcom/github/tartaricacid/touhoulittlemaid/ai/manager/entity/LLMCallback;)V"),
            require = 2, allow = 2)
    private void huhutalk$markContinuation(LLMClient client, LLMCallback child, Operation<Void> original) {
        if ((Object) this instanceof LLMCallback parent
                && AutonomousChatAccounting.markContinuation(parent, child, client)) {
            original.call(client, child);
        }
    }

    @Inject(method = "onSingleCall", at = @At("HEAD"))
    private void huhutalk$checkTool(ToolCall tool, LLMCallback target, LLMClient client,
                                    CallbackInfoReturnable<?> cir) {
        if ((Object) this instanceof LLMCallback parent) {
            var accounting = AutonomousChatAccounting.of(parent);
            if (accounting != null) accounting.requireLiveTool(parent);
        }
    }

    @WrapOperation(method = "onFunctionCall", at = @At(value = "INVOKE",
            target = "Lcom/github/tartaricacid/touhoulittlemaid/ai/manager/entity/MaidAIChatManager;addAssistantHistory(Ljava/lang/String;Ljava/util/List;)V"))
    private void huhutalk$keepPrivate(MaidAIChatManager manager, String text, List<ToolCall> calls,
                                     Operation<Void> original) {
        if (!((Object) this instanceof HuhuTalkChatCallback phone) || !phone.isPrivateOwnerText()) {
            original.call(manager, text, calls);
        }
    }
}
