package com.huhutalk.client.render;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.voice.VoiceCallHud;
import com.huhutalk.integration.maid.MaidModPresence;
import java.util.UUID;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.theme.ThemeManager;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.anim.AnimEasing;
import com.huhutalk.phone.pages.ChatPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/** A single notification displayed inside the phone. */
public final class PhoneMessageNotificationHud {
    private static NotificationManager.NewNotification current;
    private static String currentName;
    private static long visibleNanos;
    private static long lastFrame;
    private static boolean registered;
    private static final long HOLD_NANOS = 4_000_000_000L;

    private PhoneMessageNotificationHud() {}

    public static void register() {
        if (!registered) {
            NotificationManager.addNotificationListener(PhoneMessageNotificationHud::onNotification);
            registered = true;
        }
    }

    private static void onNotification(NotificationManager.NewNotification notification) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || HuhuTalkClientSettings.isDndEnabled()
                || isOpen(notification)) return;
        current = notification;
        currentName = sourceName(notification, mc);
        visibleNanos = 0;
        lastFrame = 0;
        PhoneOverlay.requestRedraw();
    }

    private static boolean isOpen(NotificationManager.NewNotification notification) {
        if (notification.type() == NotificationManager.ContactType.PLAYER) {
            var peer = PlayerConversationClient.activePeer();
            return peer != null && peer.toString().equals(notification.contactId());
        }
        return PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() instanceof ChatPage page
                && page.matchesMaid(notification.contactId());
    }

    public static void reset() {
        current = null;
        currentName = null;
        visibleNanos = 0;
        lastFrame = 0;
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || HuhuTalkClientSettings.isDndEnabled()) {
            reset();
        } else if (current != null && isOpen(current)) {
            reset();
        } else if (!PhoneOverlay.isVisible()) {
            lastFrame = 0;
        }
    }

    public static boolean hasActiveAnimation() {
        return current != null && PhoneOverlay.isVisible();
    }

    public static void render(GuiGraphics g, int phoneX, int phoneY, int phoneWidth, int phoneHeight) {
        Minecraft mc = Minecraft.getInstance();
        if (VoiceCallHud.hasCall()) { lastFrame = 0; VoiceCallHud.renderPhone(g, phoneX, phoneY, phoneWidth, phoneHeight); return; }
        if (current == null || mc.player == null || mc.level == null || mc.options.hideGui) return;
        long now = System.nanoTime();
        if (lastFrame != 0) visibleNanos += now - lastFrame;
        lastFrame = now;
        boolean animate = HuhuTalkClientSettings.isUiAnimationEnabled();
        long animationNanos = animate ? 250_000_000L : 0;
        if (visibleNanos >= HOLD_NANOS + animationNanos) { reset(); return; }
        float visibility = 1f;
        if (animate && visibleNanos < animationNanos) {
            visibility = AnimEasing.easeOut((float) visibleNanos / animationNanos);
        } else if (animate && visibleNanos >= HOLD_NANOS) {
            visibility = 1f - AnimEasing.easeIn((float) (visibleNanos - HOLD_NANOS) / animationNanos);
        }
        int margin = PhoneText.px(5);
        int width = Math.max(1, phoneWidth - margin * 2);
        int height = PhoneText.px(34);
        int x = phoneX + margin;
        int y = phoneY + margin - Math.round((1f - visibility) * (height + margin));
        var colors = ThemeManager.getActive();
        int background = current.type() == NotificationManager.ContactType.MAID ? colors.maidBubble() : colors.playerBubble();
        int foreground = current.type() == NotificationManager.ContactType.MAID ? colors.maidText() : colors.playerText();
        g.enableScissor(phoneX, phoneY, phoneX + phoneWidth, phoneY + phoneHeight);
        PhoneStatusBanner.render(g, x, y, width, height, background);
        int inset = PhoneText.px(5), avatar = PhoneText.px(24);
        int avatarX = x + inset, avatarY = y + (height - avatar) / 2;
        if (current.type() == NotificationManager.ContactType.PLAYER) {
            PhoneImages.drawPlayerHead(g, UUID.fromString(current.contactId()), avatarX, avatarY, avatar);
        } else {
            var texture = MaidModPresence.isLoaded() ? MaidAvatarManager.getOrLoadTexture(current.contactId()) : null;
            if (texture != null) {
                int[] size = MaidAvatarManager.getTextureSize(current.contactId());
                PhoneImages.draw(g, texture, avatarX, avatarY, avatar, avatar,
                        size != null ? size[0] : avatar, size != null ? size[1] : avatar);
            } else {
                g.fill(avatarX, avatarY, avatarX + avatar, avatarY + avatar, 0xFFB0BEC5);
            }
        }
        float scale = PhoneText.scale(0.75f);
        int lineH = Math.max(1, PhoneText.height(mc.font, scale));
        int textX = avatarX + avatar + inset, textWidth = Math.max(1, x + width - inset - textX);
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, currentName, textWidth, scale), textX, y + PhoneText.px(5), foreground, scale);
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, PhoneText.tr("gui.huhutalk.notification.new_message"), textWidth, scale), textX, y + PhoneText.px(6) + lineH, foreground, scale);
        g.disableScissor();
    }

    private static String sourceName(NotificationManager.NewNotification notification, Minecraft mc) {
        if (notification.type() == NotificationManager.ContactType.MAID) {
            for (var maid : MaidListCache.getList()) {
                if (notification.contactId().equals(maid.stableId()) && maid.name() != null && !maid.name().isBlank()) return maid.name();
            }
        } else {
            for (var player : PlayerConversationClient.conversations()) {
                if (player.peer().toString().equals(notification.contactId()) && player.name() != null && !player.name().isBlank()) return player.name();
            }
            if (mc.getConnection() != null) {
                for (var player : mc.getConnection().getOnlinePlayers()) {
                    if (player.getProfile().getId().toString().equals(notification.contactId())
                            && !player.getProfile().getName().isBlank()) return player.getProfile().getName();
                }
            }
        }
        return PhoneText.tr("gui.huhutalk.call.unknown_name");
    }
}
