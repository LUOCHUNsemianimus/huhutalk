package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.contact.PlayerContactClient;
import com.huhutalk.common.contact.PlayerContactProtocol.Entry;
import com.huhutalk.common.contact.PlayerContactProtocol.Kind;
import com.huhutalk.common.contact.PlayerContactProtocol.Status;
import com.huhutalk.phone.PhoneOverlay;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Saved contacts are scoped to the local player; entries use their UUID for chat. */
public final class PlayerContactsPage extends PhonePage {
    private List<Entry> rows = List.of();
    private int page;
    private boolean hasMore, initialized;
    private UUID savedRequest, removeRequest;
    private Entry confirm;
    private String error = "";
    private int viewHeight;
    private long refreshAt;

    private final PhoneList<Entry> list = new PhoneList<>() {
        protected List<Entry> items() { return rows; }
        protected int itemHeight() { return PhoneText.px(32); }
        protected void renderItem(GuiGraphics g, int i, Entry entry, int x, int y, int w, int h, boolean hovered) {
            float s = PhoneText.scale(1.0f);
            int deleteWidth = PhoneText.px(55);
            String name = PhoneText.truncate(font(), entry.name(), Math.max(0, w - deleteWidth - PhoneText.px(16)), s);
            PhoneText.draw(g, font(), name, x + PhoneText.px(8), y + (h - PhoneText.height(font(), s)) / 2f, colors().textPrimary(), s);
            drawButton(g, x + w - deleteWidth, y + PhoneText.px(4), deleteWidth - PhoneText.px(4), h - PhoneText.px(8), "gui.huhutalk.player_contacts.delete", true);
        }
        protected void onItemClick(int i, Entry entry) { PhoneOverlay.pushPage(new PlayerChatPage(entry.id(), entry.name())); }
    };

    protected String title() { return PhoneText.tr("gui.huhutalk.player_contacts.title"); }
    protected int topBarBackground() { return BRAND_TOPBAR_BG; }
    public void onOpen() {
        if (!initialized) { initialized = true; requestPage(0); }
    }
    void refreshAfterChange() { refreshAt = System.nanoTime() + 150_000_000L; error = ""; }
    private void requestPage(int target) {
        refreshAt = 0;
        page = target;
        savedRequest = PlayerContactClient.saved(page);
        error = savedRequest == null ? "gui.huhutalk.player_contacts.unavailable" : "";
    }
    private void receive() {
        for (var event : PlayerContactClient.drainEvents()) {
            if (event.kind() == Kind.SAVED && event.requestId().equals(savedRequest)) {
                savedRequest = null;
                if (event.status() == Status.OK) {
                    rows = event.entries(); hasMore = event.hasMore(); error = ""; refreshAt = 0;
                    list.invalidateLayout(); list.setScrollOffset(0);
                    if (rows.isEmpty() && page > 0) requestPage(page - 1);
                } else if (event.status() == Status.RATE_LIMITED && refreshAt != 0) {
                    refreshAt = System.nanoTime() + 150_000_000L;
                } else error = event.status() == Status.RATE_LIMITED ? "gui.huhutalk.player_contacts.rate_limited" : "gui.huhutalk.player_contacts.failed";
            } else if (event.kind() == Kind.REMOVE && event.requestId().equals(removeRequest)) {
                removeRequest = null;
                if (event.status() == Status.OK) { confirm = null; refreshAfterChange(); }
                else error = event.status() == Status.RATE_LIMITED ? "gui.huhutalk.player_contacts.rate_limited" : "gui.huhutalk.player_contacts.failed";
            }
        }
    }
    private void drawButton(GuiGraphics g, int x, int y, int w, int h, String key, boolean enabled) {
        g.fill(x, y, x + w, y + h, enabled ? colors().cardBg() : 0x44888888);
        float s = PhoneText.scale(0.8f);
        String label = PhoneText.truncate(font(), PhoneText.tr(key), Math.max(0, w - 4), s);
        PhoneText.drawCenteredIn(g, font(), label, x, y, w, h, colors().textPrimary(), s);
    }
    protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        receive(); viewHeight = h;
        if (refreshAt != 0 && savedRequest == null && System.nanoTime() >= refreshAt) {
            if (PlayerContactClient.available()) { savedRequest = PlayerContactClient.saved(page); }
            else { refreshAt = 0; error = "gui.huhutalk.player_contacts.unavailable"; }
        }
        int controls = PhoneText.px(26), listHeight = Math.max(0, h - 2 * controls);
        list.setViewport(0, 0, w, listHeight);
        list.render(g, x, y);
        if (rows.isEmpty() || savedRequest != null || !error.isEmpty()) {
            String key = savedRequest != null || removeRequest != null ? "gui.huhutalk.player_contacts.loading" : !error.isEmpty() ? error : "gui.huhutalk.player_contacts.empty";
            float s = PhoneText.scale(0.8f);
            PhoneText.drawCenteredIn(g, font(), PhoneText.truncate(font(), PhoneText.tr(key), Math.max(0, w - 8), s), x, y, w, listHeight, colors().textSecondary(), s);
        }
        int third = w / 3;
        drawButton(g, x, y + listHeight, third, controls, "gui.huhutalk.player_contacts.previous", page > 0 && savedRequest == null);
        if (!error.isEmpty()) drawButton(g, x + third, y + listHeight, w - 2 * third, controls, "gui.huhutalk.player_contacts.retry", true);
        if (error.isEmpty()) PhoneText.drawCenteredIn(g, font(), Integer.toString(page + 1), x + third, y + listHeight, w - 2 * third, controls, colors().textPrimary(), PhoneText.scale(0.8f));
        drawButton(g, x + w - third, y + listHeight, third, controls, "gui.huhutalk.player_contacts.next", hasMore && savedRequest == null);
        drawButton(g, x, y + listHeight + controls, w, controls, "gui.huhutalk.player_contacts.add_entry", true);
        if (confirm != null) {
            g.fill(x, y, x + w, y + h, 0xAA000000);
            int boxY = y + h / 2 - PhoneText.px(30), boxH = PhoneText.px(60);
            g.fill(x + 4, boxY, x + w - 4, boxY + boxH, colors().cardBg());
            float s = PhoneText.scale(0.8f);
            String label = error.isEmpty() ? PhoneText.tr("gui.huhutalk.player_contacts.confirm", confirm.name()) : PhoneText.tr(error);
            PhoneText.drawCenteredIn(g, font(), PhoneText.truncate(font(), label, Math.max(0, w - 12), s), x + 4, boxY, w - 8, boxH / 2, colors().textPrimary(), s);
            drawButton(g, x + 6, boxY + boxH / 2, w / 2 - 8, boxH / 2 - 3, "gui.huhutalk.maid_info.confirm.cancel", true);
            drawButton(g, x + w / 2 + 2, boxY + boxH / 2, w / 2 - 8, boxH / 2 - 3, "gui.huhutalk.maid_info.confirm.confirm", removeRequest == null);
        }
    }
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        int w = width(), h = viewHeight, controls = PhoneText.px(26), listHeight = Math.max(0, h - 2 * controls);
        if (confirm != null) {
            int boxY = h / 2 - PhoneText.px(30), boxH = PhoneText.px(60);
            if (removeRequest == null && hit(6, boxY + boxH / 2, w / 2 - 8, boxH / 2 - 3, x, y)) { confirm = null; error = ""; }
            else if (removeRequest == null && hit(w / 2 + 2, boxY + boxH / 2, w / 2 - 8, boxH / 2 - 3, x, y)) { removeRequest = PlayerContactClient.remove(confirm.id()); error = removeRequest == null ? "gui.huhutalk.player_contacts.unavailable" : ""; }
            return true;
        }
        if (y >= listHeight + controls && y < h && x >= 0 && x < w) {
            if (savedRequest == null && removeRequest == null && refreshAt == 0) PhoneOverlay.pushPage(new PlayerContactPickerPage(this));
            return true;
        }
        if (y >= listHeight && y < listHeight + controls) {
            if (x < w / 3 && page > 0 && savedRequest == null && removeRequest == null) requestPage(page - 1);
            else if (x >= w - w / 3 && hasMore && savedRequest == null && removeRequest == null) requestPage(page + 1);
            else if (x >= w / 3 && x < w - w / 3 && !error.isEmpty()) requestPage(page);
            return true;
        }
        if (savedRequest != null || removeRequest != null || refreshAt != 0 || !error.isEmpty()) return true;
        if (x >= w - PhoneText.px(55)) {
            int index = list.indexAt(x, y);
            if (index >= 0 && index < rows.size()) { confirm = rows.get(index); return true; }
        }
        return list.mouseClicked(x, y, button, action);
    }
    public boolean mouseScrolled(double x, double y, double delta) { return confirm == null && y >= contentTop() && list.mouseScrolled(delta); }
}
