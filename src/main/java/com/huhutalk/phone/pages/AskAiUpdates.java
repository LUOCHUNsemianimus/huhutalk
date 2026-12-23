package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

/** Local release notes and per-account read marker. No conversation or server state is used. */
final class AskAiUpdates extends PhonePage {
    static final String REVISION = "1.2.4-ui-social-1";
    private static UUID cachedAccount;
    private static boolean cachedUnread = true;
    private boolean social;
    private int height;
    private final java.util.List<Button> buttons = new java.util.ArrayList<>();
    private record Button(int x, int y, int width, int height, Runnable action) {}
    private int contentLeft;
    private int contentOrigin;

    AskAiUpdates(boolean social) { this.social = social; }

    private static UUID account() {
        var player = Minecraft.getInstance().player;
        return player == null ? null : player.getUUID();
    }

    private static Path marker(UUID account) {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("huhutalk")
                .resolve("ask-ai-update-" + account + ".txt");
    }

    static boolean unread() {
        UUID account = account();
        if (account == null) return true;
        if (!account.equals(cachedAccount)) {
            cachedAccount = account;
            cachedUnread = true;
            try { cachedUnread = !REVISION.equals(Files.readString(marker(account), StandardCharsets.UTF_8).strip()); }
            catch (IOException | SecurityException ignored) { /* Missing or unreadable means unread. */ }
        }
        return cachedUnread;
    }

    @Override public void onOpen() {
        UUID account = account();
        if (account == null) return;
        unread();
        try {
            Path path = marker(account);
            Files.createDirectories(path.getParent());
            Files.writeString(path, REVISION, StandardCharsets.UTF_8);
            cachedUnread = false;
        } catch (IOException | SecurityException ignored) {
            cachedUnread = true;
        }
        PhoneOverlay.requestRedraw();
    }

    static boolean socialIntent(String question) {
        String q = question.strip().toLowerCase(Locale.ROOT);
        return intent(q) && (q.contains("互动") || q.contains("interaction") || q.contains("social"));
    }

    static boolean intent(String question) {
        String q = question.strip().toLowerCase(Locale.ROOT);
        q = q.replaceAll("[？?！!。.]$", "").strip();
        return q.matches("(?:本次更新|这次更新|此次更新|新版|新版本)(?:互动)?(?:了什么|有什么变化|有哪些变化|有什么更新|更新了什么)")
                || q.matches("(?:更新说明|本次更新说明|这次更新说明|互动变化|互动调整)")
                || q.matches("(?:请问|请看|查看)?(?:本次|这次|此次)?更新说明")
                || q.matches("(?:what's new|what is new)(?: in (?:this|the) update)?")
                || q.matches("(?:show|show me|explain)? ?(?:the )?(?:release notes|update notes|interaction changes|social changes)")
                || q.matches("what (?:changed|has changed) in (?:this|the) update");
    }

    private boolean modern() { return AskAiPage.modernAssistant(); }
    private String tr(String key) { return PhoneText.tr("gui.huhutalk.ask_ai." + key); }
    @Override protected String title() { return tr("updates"); }
    @Override protected int pageBackground() { return modern() ? ModernProfile.background() : super.pageBackground(); }
    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (modern()) ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), "", 0, 0);
        else super.renderTopBar(g, x, y, w);
    }
    @Override protected int contentHeight() { return height; }

    private int text(GuiGraphics g, String value, int x, int y, int w, float scale, int color) {
        int line = PhoneText.height(font(), scale) + PhoneText.px(3);
        for (var part : font().split(Component.literal(value), Math.max(1, (int)(w / scale)))) {
            if (g != null) PhoneText.draw(g, font(), part, x, y + scrollY(0), color, scale);
            y += line;
        }
        return y;
    }

    private int button(GuiGraphics g, int x, int y, int w, String label, String disabled, Runnable action) {
        int pad = PhoneText.px(5), bh = Math.max(PhoneText.px(22), PhoneText.height(font(), PhoneText.scale(.88f)) + pad * 2);
        if (g != null) {
            int bg = modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF2EBEF) : colors().cardBg();
            PhoneShapes.fillRoundedRect(g, x, y + scrollY(0), w, bh, PhoneText.px(5), bg);
            float scale = PhoneText.scale(.88f);
            scale = Math.min(scale, Math.max(.1f, (w - 2f * pad) / Math.max(1, font().width(label))));
            PhoneText.drawCenteredIn(g, font(), label, x, y + scrollY(0), w, bh,
                    modern() ? (disabled.isEmpty() ? ModernInbox.rose() : ModernInbox.muted()) : colors().textPrimary(), scale);
            buttons.add(new Button(x - contentLeft, y - contentOrigin, w, bh, disabled.isEmpty() ? action : null));
        }
        y += bh + pad;
        if (!disabled.isEmpty()) y = text(g, disabled, x, y, w, PhoneText.scale(.8f),
                modern() ? ModernInbox.muted() : colors().textSecondary()) + pad;
        return y;
    }

    private int guide(GuiGraphics g, int x, int y, int w, SettingsGuide item, String label) {
        return button(g, x, y, w, tr(label), SettingsGuidePage.reason(item), () -> SettingsGuidePage.open(item, null));
    }

    private int app(GuiGraphics g, int x, int y, int w, String id, String label) {
        var app = com.huhutalk.api.phone.PhoneAppRegistry.byId(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("huhutalk", id));
        boolean available = app != null && app.pageFactory() != null;
        return button(g, x, y, w, tr(label), available ? "" : tr("updates_unavailable"),
                () -> PhoneOverlay.pushPage(app.pageFactory().get()));
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        buttons.clear();
        contentOrigin = y;
        contentLeft = x;
        int pad = PhoneText.px(8), inner = Math.max(1, w - 2 * pad), top = pad;
        int count = social ? 1 : 3;
        for (int i = 0; i < count; i++) {
            String section = social ? "social" : new String[]{"style", "chat", "media"}[i];
            int start = top, left = x + pad, content = left + pad, cw = Math.max(1, inner - 2 * pad);
            int end = section(null, content, y, cw, top + pad, section);
            if (modern()) PhoneShapes.fillRoundedRect(g, left, y + scrollY(start), inner, end - start + pad,
                    PhoneText.px(7), ModernInbox.paper());
            top = section(g, content, y, cw, top + pad, section) + 2 * pad;
        }
        top = button(g, x + pad, y + top, inner, tr(social ? "updates_show_ui" : "updates_show_social"), "", () -> {
            social = !social;
            setScrollOffset(0);
            PhoneOverlay.requestRedraw();
        }) - y;
        height = top + pad;
    }

    private int section(GuiGraphics g, int x, int originY, int w, int top, String section) {
        int y = originY + top;
        int color = modern() ? ModernInbox.ink() : colors().textPrimary();
        if (g != null && modern()) ModernInbox.icon(g, switch (section) { case "style" -> 6; case "chat" -> 10; case "media" -> 3; default -> 19; },
                x + PhoneText.px(6), y + PhoneText.px(6) + scrollY(0), PhoneText.px(12), ModernInbox.rose(), "");
        int indent = modern() ? PhoneText.px(17) : 0;
        y = text(g, tr("updates_" + section + "_title"), x + indent, y, Math.max(1, w - indent), PhoneText.scale(1.05f), color) + PhoneText.px(3);
        y = text(g, tr(section.equals("social") ? "updates_social_body" : "updates_section_" + section + "_body"), x, y, w, PhoneText.scale(.9f),
                modern() ? ModernInbox.muted() : colors().textPrimary()) + PhoneText.px(5);
        switch (section) {
            case "style" -> {
                y = guide(g, x, y, w, SettingsGuide.STYLE, "updates_open_style");
                y = button(g, x, y, w, tr("updates_open_palette"), modern() ? "" : tr("updates_palette_requires_modern"), () -> PhoneOverlay.pushPage(new ModernPalettePage()));
            }
            case "chat" -> y = guide(g, x, y, w, SettingsGuide.GROUP, "updates_open_group");
            case "media" -> {
                y = app(g, x, y, w, "camera", "updates_open_camera");
                y = app(g, x, y, w, "gallery", "updates_open_gallery");
                y = button(g, x, y, w, tr("updates_open_feed"), "", () -> {
                    var demo = com.huhutalk.api.phone.demo.DemoPhoneHost.spaceFeedPage();
                    PhoneOverlay.pushPage(demo == null ? new FeedPage() : demo);
                });
            }
            default -> {
                y = guide(g, x, y, w, SettingsGuide.MAID, "updates_open_maid");
                y = guide(g, x, y, w, SettingsGuide.WORLD, "updates_open_frequency");
            }
        }
        return y - originY;
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || y < 0 || y >= contentViewHeight()) return false;
        for (var entry : buttons) if (entry.action() != null && hit(entry.x(), scrollY(entry.y()), entry.width(), entry.height(), x, y)) {
            entry.action().run();
            return true;
        }
        return false;
    }
}
