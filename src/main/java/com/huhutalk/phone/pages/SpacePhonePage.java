package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.space.SpaceSubject;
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
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
import net.minecraftforge.event.TickEvent;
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
    final DemoSpacePages demo;
    private long demoRevision = -1;
    private Screen editor;
    private PhoneTextArea editedArea;

    protected SpacePhonePage() { this(null); }

    SpacePhonePage(DemoSpacePages demo) { this.demo = demo; }

    public final boolean belongsTo(DemoSpacePages session) { return demo == session; }

    final String displayName(SpaceSubject subject) {
        return demo == null ? SpaceDisplay.name(subject) : demo.name(subject);
    }

    final boolean available() { return demo != null || SpaceClient.available(); }

    @SubscribeEvent
    public static void clientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        com.huhutalk.api.phone.demo.DemoPhoneHost.checkContext();
        var current = PhoneOverlay.getCurrentPage();
        SpacePhonePage page = PhoneOverlay.isVisible() && current instanceof SpacePhonePage space ? space : null;
        if (activePage != page) {
            if (activePage != null) activePage.onClose();
            if (page != null) page.onOpen();
        }
        if (page != null && page.current() && page.available()) {
            if (page.demo == null) {
                page.update(System.nanoTime());
            } else if (page.demoRevision != page.demo.source.revision()) {
                page.refreshDemo();
                page.demoRevision = page.demo.source.revision();
                dirty();
            }
            if (page.editedArea != null && page.editedArea.focused()) dirty();
        }
    }

    @Override
    public final void onOpen() {
        if (!PhoneOverlay.isVisible()) return;
        if (demo != null) {
            if (activePage != null && activePage != this) activePage.onClose();
            activePage = this;
            demoRevision = -1;
            dirty();
            return;
        }
        if (subscription != null) {
            activePage = this;
            dirty();
            return;
        }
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
        likers.clear();
        if (activePage == this) activePage = null;
        if (subscription == null) return;
        subscription.close();
        subscription = null;
        cancelRequests();
        closeEditor();
        clear();
        dirty();
    }

    void notice(SpaceClient.Update update) {
        switch (update) {
            case CHANGED -> changed();
            case INVALIDATED -> {
                likers.clear();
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
        likers.clear();
        expired = !survivesSessionChange();
        cancelRequests();
        sessionChanged();
        dirty();
    }

    final SpaceLikers likers = new SpaceLikers(this);

    final void cancelRequests() {
        var requests = List.copyOf(pending);
        pending.clear();
        requests.forEach(request -> request.cancel(false));
    }

    final boolean current() {
        if (demo != null) return PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() == this;
        var mc = Minecraft.getInstance();
        return !expired && subscription != null && PhoneOverlay.isVisible()
                && PhoneOverlay.getCurrentPage() == this && mc.getConnection() == connection && mc.level == level;
    }

    final void request(CompletableFuture<Result> future, Consumer<Result> receipt) {
        if (demo != null || !current()) {
            future.cancel(false);
            return;
        }
        pending.add(future);
        future.whenComplete((result, error) -> {
            if (!pending.remove(future) || future.isCancelled()) return;
            if (!current()) return;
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
    final float topBarTextScale() { return PhoneText.scale(0.9f); }

    private boolean darkSpaceContent() {
        int bg = colors().pageBgList();
        int luminance = 54 * ((bg >> 16) & 255) + 183 * ((bg >> 8) & 255) + 19 * (bg & 255);
        return luminance < 128 * 256;
    }

    final int spaceContentColor() {
        if (ChatPage.modern() && (this instanceof SpaceTimelinePage || this instanceof SpacePostPage || this instanceof ComposePostPage)) {
            return darkSpaceContent() ? 0xFF202124 : com.huhutalk.client.theme.ThemeManager.modern(0xFFF4EFF2);
        }
        return darkSpaceContent() ? 0xFF202124 : 0xFFFCFCFC;
    }

    final int spaceCardColor() { return darkSpaceContent() ? 0xFF2C2D31 : com.huhutalk.client.theme.ThemeManager.modern(0xFFFFFCFD); }
    final int spacePreviewColor() { return darkSpaceContent() ? 0xFF393B3F : com.huhutalk.client.theme.ThemeManager.modern(0xFFF5EDF1); }
    final int spaceComposerColor() { return darkSpaceContent() ? 0xFF2C2D31 : 0xFFF5F5F5; }
    final int spaceDividerColor() { return darkSpaceContent() ? 0xFF393B3F : 0xFFE3E3E3; }
    final int spaceNameColor() { return darkSpaceContent() ? 0xFFADC1E3 : 0xFF405478; }

    void refreshDemo() {}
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
