package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.chatbubble.ChatBubbleRenderer;
import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.chatbubble.EntityGraphics;
import com.huhutalk.client.MaidAvatarManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ChatBubbleRenderer.class, remap = false)
abstract class ChatBubbleRendererMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true, remap = false)
    private void huhutalk$skipAvatarBubble(EntityGraphics graphics, CallbackInfo ci) {
        if (MaidAvatarManager.isCapturingAvatarOf(graphics.getMaid())) {
            ci.cancel();
        }
    }
}
