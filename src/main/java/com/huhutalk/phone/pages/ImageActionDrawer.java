package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.anim.AnimEasing;
import com.huhutalk.phone.anim.AnimTween;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.io.IOException;
import java.nio.file.Files;

final class ImageActionDrawer {
    private static final String PREFIX = "gui.huhutalk.space.profile.";
    private final String kind;
    private boolean open;
    private boolean viewing;
    private AnimTween tween;
    private float start;
    private float drawnProgress;

    ImageActionDrawer(String kind) { this.kind = kind; }

    void open() { moveTo(true); }

    void reset() {
        open = viewing = false;
        tween = null;
        drawnProgress = 0f;
    }

    boolean active() { return open || tween != null; }
    boolean viewing() { return viewing; }
    boolean back() {
        if (!active()) return false;
        if (viewing) {
            viewing = false;
            PhoneScreenTarget.markDirty();
        } else moveTo(false);
        return true;
    }

    private void moveTo(boolean target) {
        if (open == target) return;
        start = drawnProgress;
        open = target;
        tween = HuhuTalkClientSettings.isUiAnimationEnabled() && start != (open ? 1f : 0f)
                ? new AnimTween() : null;
        if (tween == null) drawnProgress = open ? 1f : 0f;
        PhoneScreenTarget.markDirty();
    }

    private float progress() {
        float target = open ? 1f : 0f;
        if (tween == null || !HuhuTalkClientSettings.isUiAnimationEnabled()) return target;
        float raw = tween.raw();
        return start + (target - start) * (open ? AnimEasing.easeOut(raw) : AnimEasing.easeIn(raw));
    }

    private static int panelHeight(int h, int row) { return Math.min(h, 3 * row); }

    private static int top(int h, int row, float progress) {
        return h - Math.round(panelHeight(h, row) * progress);
    }

    void render(GuiGraphics g, Font font, ColorScheme colors, int x, int y, int w, int h, int row,
                boolean editable, boolean viewable, boolean downloadable, Picture picture) {
        if (w <= 0 || h <= 0) return;
        drawnProgress = progress();
        if (tween != null) {
            if (tween.finished() || !HuhuTalkClientSettings.isUiAnimationEnabled()) {
                tween = null;
                drawnProgress = open ? 1f : 0f;
            } else {
                PhoneScreenTarget.markDirty();
            }
        }
        float visibleProgress = viewing ? 1f : drawnProgress;
        if (visibleProgress <= 0f) return;
        int alpha = Math.round(0x82 * visibleProgress);
        if (alpha > 0) g.fill(x, y, x + w, y + h, alpha << 24);
        if (viewing) {
            picture.draw(x, y, w, h - row);
            PhoneText.drawCenteredIn(g, font, PhoneText.tr(PREFIX + "close_image"), x, y + h - row,
                    w, row, colors.topBarText(), PhoneText.scale(0.9f));
            return;
        }
        // PhonePage clips renderContent to the same viewport used for content input.
        int top = top(h, row, drawnProgress);
        if (top >= h) return;
        PhoneShapes.fillRoundedRect(g, x, y + top, w, panelHeight(h, row), PhoneText.px(8), colors.cardBg());
        for (int i = 0; i < 3; i++) {
            boolean enabled = i == 0 ? editable : i == 1 ? viewable : downloadable;
            String action = switch (i) {
                case 0 -> "change_";
                case 1 -> "view_";
                default -> "download_";
            };
            PhoneText.drawCenteredIn(g, font, PhoneText.tr(PREFIX + action + kind), x, y + top + i * row,
                    w, row, enabled ? colors.textPrimary() : colors.textMuted(), PhoneText.scale(0.9f));
        }
    }

    void click(double y, int h, int row, boolean onTrigger, boolean editable, boolean viewable, boolean downloadable,
               Runnable change, Runnable save) {
        if (y < 0 || y >= h || row <= 0) return;
        if (!open) {
            if (onTrigger && y < top(h, row, drawnProgress)) open();
            return;
        }
        if (viewing) {
            if (y >= h - row) viewing = false;
            return;
        }
        int top = top(h, row, drawnProgress);
        if (y < top) {
            moveTo(false);
            return;
        }
        switch ((int) (y - top) / row) {
            case 0 -> { if (editable) { reset(); change.run(); } }
            case 1 -> {
                if (viewable) {
                    viewing = true;
                    tween = null;
                    drawnProgress = 1f;
                }
            }
            case 2 -> { if (downloadable) save.run(); }
        }
    }

    static void download(byte[] png) {
        var game = Minecraft.getInstance().gameDirectory.toPath().toAbsolutePath().normalize();
        var gallery = PhotoLibrary.photoDir().toAbsolutePath().normalize();
        boolean saved = false;
        try {
            if (gallery.startsWith(game)) {
                Files.createDirectories(gallery);
                if (gallery.toRealPath().startsWith(game.toRealPath())) {
                    saved = PhotoLibrary.saveToGallery(png) != null;
                }
            }
        } catch (IOException inaccessible) {
            com.huhutalk.HuhuTalk.LOGGER.warn("Could not access the photo gallery", inaccessible);
        }
        PhoneOverlay.showBubble(PhoneText.tr(PREFIX + (saved ? "download_saved" : "download_failed")));
    }

    @FunctionalInterface
    interface Picture {
        void draw(int x, int y, int w, int h);
    }
}
