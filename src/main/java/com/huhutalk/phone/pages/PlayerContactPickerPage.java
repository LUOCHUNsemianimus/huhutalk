package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.contact.PlayerContactClient;
import com.huhutalk.common.contact.PlayerContactProtocol;
import com.huhutalk.common.contact.PlayerContactProtocol.Entry;
import com.huhutalk.common.contact.PlayerContactProtocol.Kind;
import com.huhutalk.common.contact.PlayerContactProtocol.Status;
import com.huhutalk.phone.PhoneOverlay;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Online candidates are resolved by the server and added by UUID. */
public final class PlayerContactPickerPage extends PhonePage {
    private static final int MAX_ADD_ATTEMPTS = 3;
    private final Runnable onAdded;
    private final PhoneTextInput search = new PhoneTextInput().maxLength(PlayerContactProtocol.MAX_PREFIX);
    private final Object connection = Minecraft.getInstance().getConnection();
    private List<Entry> rows = List.of();
    private String prefix = "", error = "";
    private int page, viewHeight;
    private boolean hasMore;
    private UUID onlineRequest, addRequest, addTarget;
    private int addAttempts;
    private long searchAt, addRetryAt;
    private final PhoneList<Entry> list = new PhoneList<>() {
        protected List<Entry> items() { return rows; }
        protected int itemHeight() { return PhoneText.px(32); }
        protected void renderItem(GuiGraphics g, int i, Entry entry, int x, int y, int w, int h, boolean hovered) {
            int bw = PhoneText.px(55);
            float s = PhoneText.scale(1.0f);
            PhoneText.draw(g, font(), PhoneText.truncate(font(), entry.name(), Math.max(0, w - bw - PhoneText.px(12)), s), x + PhoneText.px(6), y + (h - PhoneText.height(font(), s)) / 2f, colors().textPrimary(), s);
            button(g, x + w - bw, y + PhoneText.px(4), bw - PhoneText.px(4), h - PhoneText.px(8), "gui.huhutalk.player_contacts.add", addRequest == null && addRetryAt == 0);
        }
        protected void onItemClick(int i, Entry entry) { }
    };
    public PlayerContactPickerPage(PlayerContactsPage parent) { this(parent::refreshAfterChange); }
    public PlayerContactPickerPage(Runnable onAdded) { this.onAdded = onAdded; }
    protected String title() { return PhoneText.tr("gui.huhutalk.player_contacts.picker_title"); }
    protected int topBarBackground() { return BRAND_TOPBAR_BG; }
    public void onOpen() { scheduleSearch(); }
    public void onClose() { clearAdd(); }
    private void clearAdd() { addRequest = null; addTarget = null; addAttempts = 0; addRetryAt = 0; }
    private void sendAdd() {
        addRetryAt = 0;
        addRequest = connected() ? PlayerContactClient.add(addTarget) : null;
        if (addRequest == null) { clearAdd(); error = "gui.huhutalk.player_contacts.unavailable"; }
        else addAttempts++;
    }
    private void scheduleSearch() {
        clearAdd();
        onlineRequest = null; rows = List.of(); hasMore = false; error = "";
        list.invalidateLayout(); list.setScrollOffset(0);
        searchAt = System.nanoTime() + 150_000_000L;
    }
    private boolean connected() { return connection != null && connection == Minecraft.getInstance().getConnection() && PlayerContactClient.available(); }
    private void requestPage(int target) {
        page = target; searchAt = 0;
        onlineRequest = connected() ? PlayerContactClient.online(prefix, page) : null;
        if (onlineRequest == null) error = "gui.huhutalk.player_contacts.unavailable";
    }
    private void receive() {
        for (var event : PlayerContactClient.drainEvents()) {
            if (event.kind() == Kind.ONLINE && event.requestId().equals(onlineRequest)) {
                onlineRequest = null;
                if (event.status() == Status.OK) {
                    rows = event.entries(); hasMore = event.hasMore(); error = "";
                    list.invalidateLayout(); list.setScrollOffset(0);
                } else if (event.status() == Status.RATE_LIMITED) searchAt = System.nanoTime() + 150_000_000L;
                else error = "gui.huhutalk.player_contacts.failed";
            } else if (event.kind() == Kind.ADD && event.requestId().equals(addRequest)) {
                addRequest = null;
                if (event.status() == Status.OK) { clearAdd(); onAdded.run(); PhoneOverlay.popPage(); return; }
                if (event.status() == Status.RATE_LIMITED && addAttempts < MAX_ADD_ATTEMPTS) {
                    addRetryAt = System.nanoTime() + 150_000_000L;
                } else {
                    error = event.status() == Status.RATE_LIMITED ? "gui.huhutalk.player_contacts.rate_limited" : "gui.huhutalk.player_contacts.failed";
                }
            }
        }
    }
    private void button(GuiGraphics g, int x, int y, int w, int h, String key, boolean enabled) {
        g.fill(x, y, x + w, y + h, enabled ? colors().cardBg() : 0x44888888);
        float s = PhoneText.scale(0.8f);
        PhoneText.drawCenteredIn(g, font(), PhoneText.truncate(font(), PhoneText.tr(key), Math.max(0, w - 4), s), x, y, w, h, colors().textPrimary(), s);
    }
    protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        viewHeight = h;
        if (!search.value().equals(prefix)) { prefix = search.value(); page = 0; scheduleSearch(); }
        if (!connected()) { onlineRequest = null; clearAdd(); searchAt = 0; error = "gui.huhutalk.player_contacts.unavailable"; }
        receive();
        if (addRetryAt != 0 && System.nanoTime() >= addRetryAt && connected()) sendAdd();
        if (searchAt != 0 && System.nanoTime() >= searchAt && addRequest == null && addRetryAt == 0) requestPage(page);
        int bar = PhoneText.px(26), clear = PhoneText.px(48), listHeight = Math.max(0, h - 2 * bar);
        search.placeholder(PhoneText.tr("gui.huhutalk.player_contacts.search"));
        search.bounds(0, 0, Math.max(0, w - clear), bar); search.render(g, x, y);
        button(g, x + w - clear, y, clear, bar, "gui.huhutalk.player_contacts.clear", true);
        list.setViewport(0, bar, w, listHeight); list.render(g, x, y);
        if (rows.isEmpty() || onlineRequest != null || addRequest != null || addRetryAt != 0 || searchAt != 0 || !error.isEmpty()) {
            String key = onlineRequest != null || addRequest != null || addRetryAt != 0 || searchAt != 0 ? "gui.huhutalk.player_contacts.loading" : !error.isEmpty() ? error : "gui.huhutalk.player_contacts.online_empty";
            float s = PhoneText.scale(0.8f);
            PhoneText.drawCenteredIn(g, font(), PhoneText.truncate(font(), PhoneText.tr(key), Math.max(0, w - 8), s), x, y + bar, w, listHeight, colors().textSecondary(), s);
        }
        int third = w / 3, bottom = y + bar + listHeight;
        button(g, x, bottom, third, bar, "gui.huhutalk.player_contacts.previous", page > 0 && onlineRequest == null);
        if (error.isEmpty()) PhoneText.drawCenteredIn(g, font(), Integer.toString(page + 1), x + third, bottom, w - 2 * third, bar, colors().textPrimary(), PhoneText.scale(0.8f));
        else button(g, x + third, bottom, w - 2 * third, bar, "gui.huhutalk.player_contacts.retry", true);
        button(g, x + w - third, bottom, third, bar, "gui.huhutalk.player_contacts.next", hasMore && onlineRequest == null);
    }
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        int w = width(), bar = PhoneText.px(26), clear = PhoneText.px(48), bottom = bar + Math.max(0, viewHeight - 2 * bar);
        if (addRequest != null || addRetryAt != 0) return true;
        if (hit(0, 0, w - clear, bar, x, y)) { search.startEditing(); return true; }
        if (hit(w - clear, 0, clear, bar, x, y)) { search.value(""); prefix = ""; page = 0; scheduleSearch(); return true; }
        if (y >= bottom && y < bottom + bar && x >= 0 && x < w) {
            if (onlineRequest == null && searchAt == 0) {
                if (x < w / 3 && page > 0) requestPage(page - 1);
                else if (x >= w - w / 3 && hasMore) requestPage(page + 1);
                else if (x >= w / 3 && x < w - w / 3 && !error.isEmpty()) {
                    if (addTarget != null) { addAttempts = 0; error = ""; sendAdd(); }
                    else requestPage(page);
                }
            }
            return true;
        }
        if (onlineRequest != null || searchAt != 0 || !error.isEmpty()) return true;
        if (x >= w - PhoneText.px(55) && x < w) {
            int index = list.indexAt(x, y);
            if (index >= 0 && index < rows.size()) {
                addTarget = rows.get(index).id(); addAttempts = 0; error = ""; sendAdd();
                return true;
            }
        }
        return true;
    }
    public boolean mouseScrolled(double x, double y, double delta) { return y >= contentTop() && list.mouseScrolled(delta); }
}
