package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.network.S2CSpacePacket.Failure;
import com.huhutalk.network.S2CSpacePacket.Result;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.lwjgl.glfw.GLFW;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public abstract class SpacePhonePage extends PhonePage {
    static final long REQUEST_GAP = TimeUnit.MILLISECONDS.toNanos(300);
    private static SpacePhonePage activePage;
    private final Set<CompletableFuture<Result>> pending = new HashSet<>();
    private SpaceClient.Subscription subscription;
    private ClientPacketListener connection;
    private ClientLevel level;
    private boolean expired;
    private Screen editor;
    private PhoneTextArea editedArea;

    @SubscribeEvent
    public static void clientTick(ClientTickEvent.Post event) {
        var current = PhoneOverlay.getCurrentPage();
        SpacePhonePage page = PhoneOverlay.isVisible() && current instanceof SpacePhonePage space ? space : null;
        if (activePage != page) {
            if (activePage != null) activePage.onClose();
            if (page != null) page.onOpen();
        }
        if (page != null && page.current() && SpaceClient.available()) {
            page.update(System.nanoTime());
            if (page.editedArea != null && page.editedArea.focused()) dirty();
        }
    }

    @Override
    public final void onOpen() {
        if (subscription != null || !PhoneOverlay.isVisible()) return;
        var mc = Minecraft.getInstance();
        if (connection != null && (connection != mc.getConnection() || level != mc.level)) expire();
        connection = mc.getConnection();
        level = mc.level;
        if (activePage != null && activePage != this) activePage.onClose();
        activePage = this;
        subscription = SpaceClient.observe(this::notice);
        dirty();
    }

    @Override
    public final void onClose() {
        if (activePage == this) activePage = null;
        if (subscription == null) return;
        subscription.close();
        subscription = null;
        cancelRequests();
        clear();
        dirty();
    }

    void notice(SpaceClient.Update update) {
        switch (update) {
            case CHANGED -> changed();
            case INVALIDATED -> {
                cancelRequests();
                invalidate();
            }
            case SESSION_CHANGED -> {
                expire();
                var mc = Minecraft.getInstance();
                connection = mc.getConnection();
                level = mc.level;
            }
        }
        dirty();
    }

    private void expire() {
        expired = !survivesSessionChange();
        cancelRequests();
        sessionChanged();
        dirty();
    }

    final void cancelRequests() {
        var requests = List.copyOf(pending);
        pending.clear();
        requests.forEach(request -> request.cancel(false));
    }

    final boolean current() {
        var mc = Minecraft.getInstance();
        return !expired && subscription != null && PhoneOverlay.isVisible()
                && PhoneOverlay.getCurrentPage() == this && mc.getConnection() == connection && mc.level == level;
    }

    final void request(CompletableFuture<Result> future, Consumer<Result> receipt) {
        if (!current()) {
            future.cancel(false);
            return;
        }
        pending.add(future);
        future.whenComplete((result, error) -> {
            if (!pending.remove(future) || !current() || future.isCancelled()) return;
            receipt.accept(error == null ? result : new Failure(ErrorCode.INTERNAL));
            dirty();
        });
    }

    final boolean edit(PhoneTextArea area, double x, double y, int button) {
        if (!area.mousePressed(x, y, button)) return false;
        editor = Minecraft.getInstance().screen;
        editedArea = area;
        dirty();
        return true;
    }

    final void closeEditor() {
        closeEditor(false);
    }

    final void closeEditor(boolean commit) {
        if (editedArea == null) return;
        editedArea.endEdit(commit);
        var mc = Minecraft.getInstance();
        if (editor != null && mc.screen == editor) mc.setScreen(null);
        editor = null;
        editedArea = null;
    }

    final Font uiFont() { return font(); }
    final ColorScheme uiColors() { return colors(); }
    final int lineHeight() { return topBarLineHeight(); }

    private boolean darkSpaceContent() {
        int bg = colors().pageBgList();
        int luminance = 54 * ((bg >> 16) & 255) + 183 * ((bg >> 8) & 255) + 19 * (bg & 255);
        return luminance < 128 * 256;
    }

    final int spaceContentColor() { return darkSpaceContent() ? 0xFF202124 : 0xFFFCFCFC; }
    final int spaceComposerColor() { return darkSpaceContent() ? 0xFF2C2D31 : 0xFFF5F5F5; }
    final int spaceDividerColor() { return darkSpaceContent() ? 0xFF393B3F : 0xFFE3E3E3; }
    final int spaceNameColor() { return darkSpaceContent() ? 0xFFADC1E3 : 0xFF405478; }

    void update(long now) {}
    void changed() {}
    void clear() {}
    void invalidate() { clear(); }
    void sessionChanged() { clear(); }
    boolean survivesSessionChange() { return this instanceof FeedPage; }

    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    static void dirty() { PhoneScreenTarget.markDirty(); }
    static boolean primary(int button, int action) {
        return button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS;
    }

    static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.space." + key, args);
    }

    static boolean retryable(Result result) {
        return result instanceof Failure failure
                && (failure.code() == ErrorCode.RATE_LIMITED || failure.code() == ErrorCode.BUSY);
    }

    static String error(Result result) {
        if (result instanceof Failure failure) {
            return switch (failure.code()) {
                case NO_PERMISSION, NOT_FOUND -> tr("unavailable");
                case RATE_LIMITED, BUSY -> tr("busy");
                case IMAGE_TOO_LARGE -> tr("image_large");
                case IMAGE_INVALID -> tr("image_invalid");
                default -> tr("failed");
            };
        }
        return tr("failed");
    }

    final int pad() { return PhoneText.px(6); }
    final int controlHeight() { return topBarLineHeight() + 2 * pad(); }

    final void pill(GuiGraphics g, String label, int x, int y, int w, int h, boolean enabled) {
        PhoneShapes.fillRoundedRect(g, x, y, w, h, pad(), colors().cardBg());
        float scale = PhoneText.scale(0.9f);
        String shown = PhoneText.truncate(font(), label, Math.max(0, w - pad()), scale);
        PhoneText.drawCenteredIn(g, font(), shown, x, y, w, h,
                enabled ? colors().textPrimary() : colors().textSecondary(), scale);
    }

    final void message(GuiGraphics g, String label, int x, int y, int w, int h) {
        float scale = PhoneText.scale(0.85f);
        String shown = PhoneText.truncate(font(), label, Math.max(0, w - pad()), scale);
        PhoneText.drawCenteredIn(g, font(), shown, x, y, w, h, colors().textSecondary(), scale);
    }

    final void topAction(GuiGraphics g, String label, int x, int y, int w, boolean right, boolean enabled) {
        int available = w / 2 - 2 * pad();
        float scale = PhoneText.scale(0.9f);
        String shown = PhoneText.truncate(font(), label, Math.max(0, available), scale);
        int left = right ? x + w - pad() - PhoneText.width(font(), shown, scale) : x + pad();
        PhoneText.draw(g, font(), shown, left, y,
                enabled ? colors().topBarText() : colors().textMuted(), scale);
    }
}
