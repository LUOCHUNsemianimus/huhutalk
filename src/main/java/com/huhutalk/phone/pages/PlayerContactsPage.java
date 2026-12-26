package com.huhutalk.phone.pages;

import com.huhutalk.client.theme.ThemeManager;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.PlayerTextMessageClient;
import com.huhutalk.client.contact.PlayerContactClient;
import com.huhutalk.common.contact.PlayerContactProtocol;
import com.huhutalk.phone.PhoneOverlay;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class PlayerContactsPage extends PhonePage {
    private enum Tab { ONLINE, SAVED, RECENT }
    private record Row(UUID id, String name) {}
    private final List<Row> rows = new ArrayList<>();
    private Tab tab = Tab.ONLINE;
    private UUID pending;
    private int page;
    private boolean more;
    private String cursor = "";
    private long requestAt;
    private String status = "";
    private int hitColumn;

    private final PhoneList<Row> list = new PhoneList<>() {
        @Override protected List<Row> items() { return rows; }
        @Override protected int itemHeight() { return PhoneText.px(24); }

        @Override protected void renderItem(net.minecraft.client.gui.GuiGraphics g, int index, Row row,
                int x, int y, int w, int h, boolean hovered) {
            float scale = PhoneText.scale(1.0f);
            int padding = PhoneText.px(6);
            String name = com.huhutalk.client.NotificationManager.playerDisplayName(row.id(), row.name());
            if (ChatPage.modern()) {
                int end = tab == Tab.RECENT ? w : actionLeft(w);
                ModernInbox.line(g, name, x + padding, y + h / 2, end - 2 * padding, 1.04f, ModernInbox.ink());
                if (tab != Tab.RECENT) {
                    int size = Math.min(w - end, h) - 4;
                    int left = x + end + (w - end - size) / 2;
                    int top = y + (h - size) / 2;
                    int ink = pending == null ? ModernInbox.rose() : ModernInbox.muted();
                    int fill = ThemeManager.modern(pending == null ? 0xFFF5E2EB : 0xFFEFE7ED);
                    PhoneShapes.fillRoundedRect(g, left, top, size, size, size / 2, fill);
                    int cx = left + size / 2, cy = top + size / 2, arm = Math.max(1, size / 4);
                    g.fill(cx - arm, cy, cx + arm + 1, cy + 1, ink);
                    if (tab == Tab.ONLINE) g.fill(cx, cy - arm, cx + 1, cy + arm + 1, ink);
                }
                g.fill(x + padding, y + h - 1, x + w - padding, y + h, ThemeManager.modern(0xFFEDE5EA));
                return;
            }
            String label = PhoneText.truncate(font(), name, w - padding * 5, scale);
            int textY = y + (h - topBarLineHeight()) / 2;
            PhoneText.draw(g, font(), label, x + padding, textY, colors().textPrimary(), scale);
            if (tab != Tab.RECENT) {
                PhoneText.draw(g, font(), tab == Tab.SAVED ? "−" : "+", x + w - padding * 3,
                        textY, colors().accent(), scale);
            }
        }

        @Override protected void onItemClick(int index, Row row) {
            if (tab != Tab.RECENT && hitColumn >= actionLeft(width())) {
                if (pending == null) {
                    pending = tab == Tab.SAVED ? PlayerContactClient.remove(row.id()) : PlayerContactClient.add(row.id());
                    requestAt = System.nanoTime();
                }
                return;
            }
            PhoneOverlay.pushPage(new ChatPage(row.id(), row.name()));
        }
    };

    private static int actionLeft(int width) {
        return (int) Math.ceil(width * .82);
    }

    private void drawLabel(GuiGraphics g, String label, int x, int y, int w, int h, int color) {
        float scale = PhoneText.scale(.9f);
        if (!ChatPage.modern()) {
            PhoneText.drawCenteredIn(g, font(), label, x, y, w, h, color, scale);
            return;
        }
        String shown = PhoneText.truncate(font(), label, Math.max(0, w - 4), scale);
        ModernInk.draw(g, font(), shown, x + (w - PhoneText.width(font(), shown, scale)) / 2f,
                y + (h - PhoneText.height(font(), scale)) / 2f, color, scale);
    }

    public static PlayerContactsPage recent() {
        var page = new PlayerContactsPage();
        page.tab = Tab.RECENT;
        return page;
    }

    private String groupLabel() {
        return PhoneText.tr("gui.huhutalk.forge_groups.title");
    }

    private float groupsLeft(int width) {
        return width - PhoneText.px(6) - font().width(groupLabel()) * PhoneText.scale(0.85f);
    }

    private ModernTopAction.Rect actionRect(Font font, int w, int h) {
        return ModernTopAction.textRect(font, groupLabel(), w, h, BACK_HIT_WIDTH);
    }

    @Override
    protected int modernTopBarExtrasWidth(Font font, int w, int h) {
        return actionRect(font, w, h).reservedWidth(w);
    }

    @Override protected void renderTopBarExtras(net.minecraft.client.gui.GuiGraphics g, int x, int y,
                                               int w, int h, int textY) {
        if (usesModernTopBar()) {
            ModernTopAction.drawText(g, font(), x, y, actionRect(font(), w, h),
                    groupLabel(), ThemeManager.modern(ModernTopAction.ACCENT));
            return;
        }
        PhoneText.draw(g, font(), groupLabel(), x + groupsLeft(w), textY,
                colors().topBarText(), PhoneText.scale(0.85f));
    }

    @Override protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || (usesModernTopBar() ? !actionRect(font(), width(), topBarHeight()).contains(x, y)
                : x < groupsLeft(width()))) {
            return false;
        }
        PhoneOverlay.pushPage(GroupChatPage.inbox());
        return true;
    }

    @Override protected String title() { return text("title"); }

    private static String text(String key) { return PhoneText.tr("gui.huhutalk.forge_players." + key); }

    @Override public void onOpen() {
        if (rows.isEmpty() && pending == null) requestPage();
    }

    @Override public void onClose() {
        if (pending != null) {
            if (tab == Tab.RECENT) PlayerTextMessageClient.cancelDiscovery(pending);
            else PlayerContactClient.cancel(pending);
        }
        pending = null;
    }

    private void requestPage() {
        if (pending != null) return;
        requestAt = System.nanoTime();
        status = "";
        switch (tab) {
            case ONLINE -> pending = PlayerContactClient.online("", page);
            case SAVED -> pending = PlayerContactClient.saved(page);
            case RECENT -> {
                UUID request = UUID.randomUUID();
                if (PlayerTextMessageClient.discover(request, cursor, 20)) pending = request;
            }
        }
        if (pending == null) status = text("retry");
    }

    private void poll() {
        if (pending == null) return;
        if (tab == Tab.RECENT) {
            var response = PlayerTextMessageClient.takeConversationEvent(pending);
            if (response != null) {
                pending = null;
                if (!response.success()) { status = text("retry"); return; }
                for (var entry : response.entries()) {
                    rows.add(new Row(entry.peer(), entry.name().isBlank() ? entry.peer().toString() : entry.name()));
                    cursor = entry.peer().toString();
                }
                more = response.entries().size() == 20;
                return;
            }
        } else {
            var response = PlayerContactClient.take(pending);
            if (response != null) {
                pending = null;
                if (response.status() != PlayerContactProtocol.Status.OK) { status = text("retry"); return; }
                if (response.kind() == PlayerContactProtocol.Kind.ADD) status = text("saved");
                else if (response.kind() == PlayerContactProtocol.Kind.REMOVE) {
                    rows.removeIf(row -> row.id().equals(response.target()));
                    status = text("removed");
                } else {
                    response.entries().forEach(entry -> rows.add(new Row(entry.id(), entry.name())));
                    more = response.hasMore();
                    page++;
                }
                return;
            }
        }
        if (System.nanoTime() - requestAt >= 5_000_000_000L) {
            if (tab == Tab.RECENT) PlayerTextMessageClient.cancelDiscovery(pending);
            else PlayerContactClient.cancel(pending);
            pending = null;
            status = text("retry");
        }
    }

    @Override protected void renderContent(net.minecraft.client.gui.GuiGraphics g, int x, int y, int w, int h,
            float partialTick) {
        poll();
        int bar = PhoneText.px(24);
        for (Tab item : Tab.values()) {
            int left = item.ordinal() * w / 3;
            int right = (item.ordinal() + 1) * w / 3;
            int color = item == tab ? colors().accent() : colors().textPrimary();
            if (ChatPage.modern()) {
                color = item == tab ? ModernInbox.rose() : ModernInbox.muted();
                if (item == tab) PhoneShapes.fillRoundedRect(g, x + left + 1, y + 2, right - left - 2,
                        bar - 4, (bar - 4) / 2, ThemeManager.modern(0xFFF3CFDD));
            }
            drawLabel(g, text(item.name().toLowerCase(java.util.Locale.ROOT)), x + left, y, right - left, bar, color);
        }
        list.setViewport(0, bar, w, Math.max(0, h - 2 * bar));
        list.render(g, x, y);
        int actionWidth = footerActionWidth(w);
        int statusWidth = w - actionWidth;
        if (statusWidth > 0) {
            String footer = pending != null ? text("loading") : !status.isEmpty() ? status
                    : rows.isEmpty() ? text("empty") : "";
            drawLabel(g, footer, x, y + h - bar, statusWidth, bar,
                    ChatPage.modern() ? ModernInbox.muted() : colors().textSecondary());
        }
        if (actionWidth > 0) {
            int left = x + statusWidth;
            PhoneShapes.fillRoundedRect(g, left + 2, y + h - bar + 2, actionWidth - 4, bar - 4,
                    (bar - 4) / 2, ChatPage.modern() ? ThemeManager.modern(0xFFF5E2EB) : colors().cardBg());
            drawLabel(g, status.equals(text("retry")) ? text("retry") : text("more"),
                    left, y + h - bar, actionWidth, bar, ChatPage.modern() ? ModernInbox.rose() : colors().accent());
        }
    }

    private int footerActionWidth(int width) {
        if (pending != null) return 0;
        if (status.equals(text("retry"))) return width;
        return more ? (status.isEmpty() ? width : width / 2) : 0;
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        if (x < 0 || x >= width() || y < 0 || y >= contentViewHeight()) return false;
        int bar = PhoneText.px(24);
        if (y < bar) {
            Tab chosen = x < width() / 3 ? Tab.ONLINE : x < 2 * width() / 3 ? Tab.SAVED : Tab.RECENT;
            if (chosen != tab) {
                onClose();
                tab = chosen;
                rows.clear();
                list.setScrollOffset(0);
                page = 0;
                cursor = "";
                more = false;
                requestPage();
            }
            return true;
        }
        if (y >= contentViewHeight() - bar) {
            if (x >= width() - footerActionWidth(width())) requestPage();
            return true;
        }
        hitColumn = (int) x;
        return list.mouseClicked(x, y, button, action);
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        return y >= contentTop() && list.mouseScrolled(delta);
    }
}
