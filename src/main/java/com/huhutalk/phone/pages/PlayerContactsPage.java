package com.huhutalk.phone.pages;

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
            String label = PhoneText.truncate(font(), row.name(), w - padding * 5, scale);
            int textY = y + (h - topBarLineHeight()) / 2;
            PhoneText.draw(g, font(), label, x + padding, textY, colors().textPrimary(), scale);
            if (tab != Tab.RECENT) {
                PhoneText.draw(g, font(), tab == Tab.SAVED ? "−" : "+", x + w - padding * 3,
                        textY, colors().accent(), scale);
            }
        }

        @Override protected void onItemClick(int index, Row row) {
            if (tab != Tab.RECENT && hitColumn >= width() * 0.82) {
                if (pending == null) {
                    pending = tab == Tab.SAVED ? PlayerContactClient.remove(row.id()) : PlayerContactClient.add(row.id());
                    requestAt = System.nanoTime();
                }
                return;
            }
            PhoneOverlay.pushPage(new ChatPage(row.id(), row.name()));
        }
    };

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

    @Override protected void renderTopBarExtras(net.minecraft.client.gui.GuiGraphics g, int x, int y,
                                               int w, int h, int textY) {
        PhoneText.draw(g, font(), groupLabel(), x + groupsLeft(w), textY,
                colors().topBarText(), PhoneText.scale(0.85f));
    }

    @Override protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || x < groupsLeft(width())) {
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
        if (tab != Tab.RECENT && pending != null) PlayerContactClient.cancel(pending);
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
            for (var response : PlayerTextMessageClient.drainConversationEvents()) {
                if (!response.requestId().equals(pending)) continue;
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
            if (tab != Tab.RECENT) PlayerContactClient.cancel(pending);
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
            PhoneText.drawCenteredIn(g, font(), text(item.name().toLowerCase(java.util.Locale.ROOT)), x + left, y,
                    right - left, bar, item == tab ? colors().accent() : colors().textPrimary(), PhoneText.scale(0.9f));
        }
        list.setViewport(0, bar, w, Math.max(0, h - 2 * bar));
        list.render(g, x, y);
        String footer = pending != null ? text("loading") : !status.isEmpty() ? status
                : more ? text("more") : rows.isEmpty() ? text("empty") : "";
        PhoneText.drawCenteredIn(g, font(), footer, x, y + h - bar, w, bar,
                colors().textSecondary(), PhoneText.scale(0.9f));
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        int bar = PhoneText.px(24);
        if (y < bar && x >= 0 && x < width()) {
            Tab chosen = Tab.values()[(int) (x * 3 / width())];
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
        if (y >= contentViewHeight() - bar && (more || status.equals(text("retry")))) {
            requestPage();
            return true;
        }
        hitColumn = (int) x;
        return list.mouseClicked(x, y, button, action);
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        return y >= contentTop() && list.mouseScrolled(delta);
    }
}
