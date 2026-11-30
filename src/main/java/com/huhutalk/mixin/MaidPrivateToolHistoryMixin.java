package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.response.ToolCall;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback", remap = false)
abstract class MaidPrivateToolHistoryMixin {
    @WrapOperation(method = "onFunctionCall", at = @At(value = "INVOKE",
            target = "Lcom/github/tartaricacid/touhoulittlemaid/ai/manager/entity/MaidAIChatManager;addAssistantHistory(Ljava/lang/String;Ljava/util/List;)V"))
    private void huhutalk$keepPrivate(MaidAIChatManager manager, String text, List<ToolCall> calls,
                                     Operation<Void> original) {
        if (!((Object) this instanceof HuhuTalkChatCallback phone) || !phone.isPrivateOwnerText()) {
            original.call(manager, text, calls);
        }
    }
}
