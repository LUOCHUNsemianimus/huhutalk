package com.huhutalk.client.render;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.client.voice.VoiceCallHud;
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
        if (current != null && current.type() == NotificationManager.ContactType.MAID && PhoneOverlay.isVisible()) {
            PhoneStatusBanner.prepareMaidAvatar(current.contactId());
        }
    }

    public static boolean hasActiveAnimation() {
        return current != null && PhoneOverlay.isVisible();
    }

    public static void render(GuiGraphics g, int phoneX, int phoneY, int phoneWidth, int phoneHeight) {
        Minecraft mc = Minecraft.getInstance();
        VoiceCallHud.startBannerFrame();
        if (VoiceCallHud.hasIncomingCall()) { lastFrame = 0; VoiceCallHud.renderPhone(g, phoneX, phoneY, phoneWidth, phoneHeight); return; }
        if (mc.player == null || mc.level == null || mc.options.hideGui) return;
        if (current == null) {
            VoiceCallHud.renderSuspended(g, phoneX, phoneY, phoneWidth, phoneHeight);
            return;
        }
        long now = System.nanoTime();
        if (lastFrame != 0) visibleNanos += now - lastFrame;
        lastFrame = now;
        boolean animate = HuhuTalkClientSettings.isUiAnimationEnabled();
        long animationNanos = animate ? 250_000_000L : 0;
        if (visibleNanos >= HOLD_NANOS + animationNanos) {
            reset();
            VoiceCallHud.renderSuspended(g, phoneX, phoneY, phoneWidth, phoneHeight);
            return;
        }
        float visibility = 1f;
        if (animate && visibleNanos < animationNanos) {
            visibility = AnimEasing.easeOut((float) visibleNanos / animationNanos);
        } else if (animate && visibleNanos >= HOLD_NANOS) {
            visibility = 1f - AnimEasing.easeIn((float) (visibleNanos - HOLD_NANOS) / animationNanos);
        }
        int margin = PhoneStatusBanner.margin();
        int width = Math.max(1, phoneWidth - margin * 2);
        int height = PhoneStatusBanner.height();
        int x = phoneX + margin;
        int y = phoneY + margin - Math.round((1f - visibility) * (height + margin));
        var colors = ThemeManager.getActive();
        g.enableScissor(phoneX, phoneY, phoneX + phoneWidth, phoneY + phoneHeight);
        PhoneStatusBanner.render(g, x, y, width, height, colors);
        int inset = PhoneStatusBanner.margin(), avatar = PhoneStatusBanner.avatar();
        int avatarX = x + inset, avatarY = y + (height - avatar) / 2;
        if (current.type() == NotificationManager.ContactType.PLAYER) {
            PhoneImages.drawPlayerHead(g, UUID.fromString(current.contactId()), avatarX, avatarY, avatar);
        } else {
            PhoneStatusBanner.drawMaidAvatar(g, current.contactId(), currentName, avatarX, avatarY, avatar, colors);
        }
        float scale = PhoneStatusBanner.textScale(0.70f);
        int lineH = Math.max(1, PhoneText.height(mc.font, scale));
        int textX = avatarX + avatar + inset, textWidth = Math.max(1, x + width - inset - textX);
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, currentName, textWidth, scale), textX, y + PhoneStatusBanner.margin(), colors.textPrimary(), scale);
        String preview = current.preview() == null ? "" : current.preview().lines().filter(line -> !line.isBlank())
                .findFirst().orElse("").strip();
        if (preview.isEmpty()) preview = PhoneText.tr("gui.huhutalk.notification.new_message");
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, preview, textWidth, scale), textX, y + PhoneStatusBanner.px(5) + lineH, colors.textSecondary(), scale);
        g.disableScissor();
    }

    private static String sourceName(NotificationManager.NewNotification notification, Minecraft mc) {
        if (notification.type() == NotificationManager.ContactType.MAID) {
            for (var maid : MaidListCache.getList()) {
                if (notification.contactId().equals(maid.stableId()) && maid.name() != null && !maid.name().isBlank()) return maid.name();
            }
        } else {
            String nickname = NotificationManager.playerNickname(notification.contactId());
            if (!nickname.isBlank()) return nickname;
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
