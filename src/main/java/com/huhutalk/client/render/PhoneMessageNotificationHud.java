package com.huhutalk.client.render;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.theme.ThemeManager;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.anim.AnimEasing;
import com.huhutalk.phone.anim.AnimTween;
import com.huhutalk.phone.pages.ChatPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/** A single, display-only notification, independent of the phone's visibility. */
public final class PhoneMessageNotificationHud {
    private static NotificationManager.NewNotification current;
    private static AnimTween transition;
    private static String currentName;
    private static long shownAt;
    private static boolean leaving;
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
        shownAt = System.nanoTime();
        leaving = false;
        transition = new AnimTween();
    }

    private static boolean isOpen(NotificationManager.NewNotification notification) {
        if (notification.type() == NotificationManager.ContactType.PLAYER) {
            var peer = PlayerConversationClient.activePeer();
            return peer != null && peer.toString().equals(notification.contactId());
        }
        return PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() instanceof ChatPage page
                && page.getStableId().equals(notification.contactId());
    }

    public static void reset() {
        current = null;
        currentName = null;
        transition = null;
        leaving = false;
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || HuhuTalkClientSettings.isDndEnabled()) {
            reset();
        } else if (current != null && isOpen(current)) {
            reset();
        }
    }

    public static void render(GuiGraphics g) {
        Minecraft mc = Minecraft.getInstance();
        if (current == null || mc.player == null || mc.level == null || mc.options.hideGui) return;
        boolean animate = HuhuTalkClientSettings.isUiAnimationEnabled();
        if (!leaving && System.nanoTime() - shownAt >= HOLD_NANOS) {
            leaving = true;
            transition = new AnimTween();
        }
        if (leaving && (!animate || transition.finished())) { reset(); return; }
        float visibility = !animate ? 1f : leaving ? 1f - AnimEasing.easeIn(transition.raw()) : AnimEasing.easeOut(transition.raw());
        int screenW = mc.getWindow().getGuiScaledWidth();
        int screenH = mc.getWindow().getGuiScaledHeight();
        int margin = PhoneText.px(8);
        int width = Math.min(PhoneText.px(180), Math.max(1, screenW - margin * 2));
        int height = PhoneText.px(30);
        int x = Math.max(margin, screenW - margin - width);
        int y = PhoneText.px(46); // Leave the call HUD's top-left reservation free.
        if (PhoneOverlay.isFloatingScreen()) {
            x = Math.max(margin, Math.min(screenW - margin - width, PhoneOverlay.getPhoneX()));
            y = Math.max(y, PhoneOverlay.getPhoneY() - height - margin);
        }
        y = Math.min(y, Math.max(margin, screenH - height - margin));
        x += Math.round((1f - visibility) * (width + margin));
        var colors = ThemeManager.getActive();
        int background = current.type() == NotificationManager.ContactType.MAID ? colors.maidBubble() : colors.playerBubble();
        int foreground = current.type() == NotificationManager.ContactType.MAID ? colors.maidText() : colors.playerText();
        PhoneShapes.fillRoundedRect(g, x, y, width, height, PhoneText.px(6), background);
        float scale = PhoneText.scale(0.75f);
        int inset = PhoneText.px(6), lineH = Math.max(1, PhoneText.height(mc.font, scale));
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, currentName, width - inset * 2, scale), x + inset, y + PhoneText.px(4), foreground, scale);
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, PhoneText.tr("gui.huhutalk.notification.new_message"), width - inset * 2, scale), x + inset, y + PhoneText.px(5) + lineH, foreground, scale);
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
