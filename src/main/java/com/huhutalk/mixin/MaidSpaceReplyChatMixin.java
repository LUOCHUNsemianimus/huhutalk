package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.ChatClientInfo;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatData;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.summary.HistorySummaryManager;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.ReplyMaidSpaceTool;
import com.huhutalk.core.chat.ReplyMaidSpaceTool.NativeTurn;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager", remap = false)
abstract class MaidSpaceReplyChatMixin extends MaidAIChatData {
    @Unique private final ThreadLocal<NativeTurn> huhutalk$ownerTurn = new ThreadLocal<>();

    private MaidSpaceReplyChatMixin(EntityMaid maid) {
        super(maid);
    }

    @WrapMethod(method = "chat")
    private void huhutalk$captureOwner(String text, ChatClientInfo client, ServerPlayer sender,
                                      Operation<Void> original) {
        var turn = ReplyMaidSpaceTool.beginNativeTurn(getMaid(), sender, text);
        huhutalk$withTurn(turn, () -> original.call(text, client, sender));
    }

    // TLM 1.5.2 goes straight to normalChat without a compression continuation.
    @WrapOperation(method = "chat", require = 0, at = @At(value = "INVOKE",
            target = "Lcom/github/tartaricacid/touhoulittlemaid/ai/manager/entity/summary/HistorySummaryManager;tryCompressBeforeChat(Ljava/lang/Runnable;)Z"))
    private boolean huhutalk$carryOwnerThroughSummary(HistorySummaryManager history, Runnable continuation,
                                                     Operation<Boolean> original) {
        var turn = huhutalk$ownerTurn.get();
        Runnable bound = () -> huhutalk$withTurn(turn, continuation);
        return original.call(history, bound);
    }

    @WrapOperation(method = "normalChat", at = @At(value = "INVOKE",
            target = "Lcom/github/tartaricacid/touhoulittlemaid/ai/service/llm/LLMClient;chat(Lcom/github/tartaricacid/touhoulittlemaid/ai/manager/entity/LLMCallback;)V"))
    private void huhutalk$bindActualTurn(LLMClient client, LLMCallback callback, Operation<Void> original) {
        ReplyMaidSpaceTool.bindNativeTurn(callback, huhutalk$ownerTurn.get());
        original.call(client, callback);
    }

    @Unique
    private void huhutalk$withTurn(NativeTurn turn, Runnable action) {
        var previous = huhutalk$ownerTurn.get();
        huhutalk$ownerTurn.set(turn);
        try {
            action.run();
        } finally {
            if (previous == null) huhutalk$ownerTurn.remove();
            else huhutalk$ownerTurn.set(previous);
        }
    }
}
