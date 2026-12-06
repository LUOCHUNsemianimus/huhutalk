package com.huhutalk.mixin;

import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
abstract class KeyboardHandlerMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void dismissGroupMentionPicker(long window, int key, int scanCode, int action, int modifiers,
                                           CallbackInfo ci) {
        if (key != GLFW.GLFW_KEY_ESCAPE || action != GLFW.GLFW_PRESS) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (window == minecraft.getWindow().getWindow() && minecraft.screen == null && PhoneOverlay.isVisible()
                && PhoneOverlay.getCurrentPage() instanceof GroupChatPage chat && chat.dismissMentionPicker()) {
            ci.cancel();
        }
    }
}
