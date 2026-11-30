package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.NotificationManager.ContactType;
import com.huhutalk.client.settings.HuhuTalkClientSettings.ContactPreferences;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.ContactPrivacy;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

final class ContactSettingsPage extends SpacePhonePage {
    private record Row(List<FormattedCharSequence> lines, int top, int height, Boolean checked, Runnable action) {}

    private final SpaceSubject contact;
    private final String name;
    private final ContactType type;
    private final PhoneSwitch toggle = new PhoneSwitch();
    private ContactPrivacy privacy;
    private boolean pending;
    private boolean needsRead = true;
    private String status = "";

    ContactSettingsPage(SpaceSubject contact, String name) {
        this.contact = contact;
        this.name = name;
        type = contact.kind() == SpaceSubject.Kind.PLAYER ? ContactType.PLAYER : ContactType.MAID;
    }

    @Override protected String title() { return ContactInfoPage.label("settings"); }
    @Override protected int pageBackground() { return colors().pageBgList(); }

    @Override void notice(SpaceClient.Update update) {
        // A successful privacy write can invalidate the feed before returning its receipt.
        if (update == SpaceClient.Update.SESSION_CHANGED) super.notice(update);
    }

    @Override void clear() {
        privacy = null;
        pending = false;
        needsRead = true;
        status = "";
    }

    @Override void update(long now) {
        if (type == ContactType.PLAYER && needsRead) load();
    }

    private void load() {
        needsRead = false;
        send(SpaceClient.contactPrivacy(UUID.fromString(contact.id())));
    }

    private void save(ContactPrivacy change) {
        send(SpaceClient.saveContactPrivacy(UUID.fromString(contact.id()), change));
    }

    private void send(CompletableFuture<S2CSpacePacket.Result> response) {
        pending = true;
        status = "";
        request(response, result -> {
            pending = false;
            if (result instanceof S2CSpacePacket.ContactPreferences settings) privacy = settings.rules();
            else status = error(result);
        });
    }

    private List<Row> layout() {
        var rows = new ArrayList<Row>();
        ContactPreferences local = NotificationManager.preferences(type, contact.id());
        add(rows, "mute", local.muted(), () -> NotificationManager.setPreferences(type, contact.id(),
                new ContactPreferences(!local.muted(), local.pinned())));
        add(rows, "pin", local.pinned(), () -> NotificationManager.setPreferences(type, contact.id(),
                new ContactPreferences(local.muted(), !local.pinned())));
        if (type == ContactType.MAID) {
            addText(rows, PhoneText.tr(SocialSettingsPage.TITLE_KEY), null,
                    () -> PhoneOverlay.pushPage(new SocialSettingsPage(contact.id(), name)));
            add(rows, "maid_manage", null, () -> PhoneOverlay.pushPage(new MaidInfoPage(contact.id(), name)));
            add(rows, "maid_space", null, () -> PhoneOverlay.pushPage(new AuthorSpacePage(contact)));
        } else if (privacy != null) {
            add(rows, "hide_feed", privacy.hideFromFeed(),
                    pending ? null : () -> save(new ContactPrivacy(!privacy.hideFromFeed(), privacy.denyAccess())));
            add(rows, "deny_access", privacy.denyAccess(),
                    pending ? null : () -> save(new ContactPrivacy(privacy.hideFromFeed(), !privacy.denyAccess())));
        }
        if (pending) {
            addText(rows, tr(privacy == null ? "loading" : "privacy.saving"), null, null);
        } else if (type == ContactType.PLAYER && privacy == null) {
            addText(rows, tr("retry", status.isEmpty() ? tr("unavailable") : status), null, this::load);
        } else if (!status.isEmpty()) {
            addText(rows, status, null, null);
        }
        return rows;
    }

    private void add(List<Row> rows, String key, Boolean checked, Runnable action) {
        addText(rows, ContactInfoPage.label(key), checked, action);
    }

    private void addText(List<Row> rows, String text, Boolean checked, Runnable action) {
        int available = width() - 4 * pad();
        if (checked != null) available -= toggle.preferredWidth(font()) + pad();
        var lines = font().split(Component.literal(text), Math.max(1, (int) (available / topBarTextScale())));
        int top = rows.isEmpty() ? pad() : rows.getLast().top() + rows.getLast().height() + pad();
        rows.add(new Row(lines, top, lines.size() * lineHeight() + 2 * pad(), checked, action));
    }

    @Override protected int contentHeight() {
        Row last = layout().getLast();
        return last.top() + last.height() + pad();
    }

    @Override
    protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        for (Row row : layout()) {
            int top = scrollY(row.top());
            if (top + row.height() <= 0 || top >= h) continue;
            if (row.action() != null || row.checked() != null) {
                PhoneShapes.fillRoundedRect(g, x + pad(), y + top, w - 2 * pad(), row.height(), pad(), colors().cardBg());
            }
            if (row.checked() != null) {
                int switchW = toggle.preferredWidth(font());
                int switchH = toggle.preferredHeight(font());
                toggle.setValue(row.checked());
                toggle.bounds(w - 2 * pad() - switchW, top + (row.height() - switchH) / 2, switchW, switchH);
                toggle.render(g, x, y);
            }
            int lineY = y + top + pad();
            int color = row.action() == null ? colors().textSecondary() : colors().textPrimary();
            for (var line : row.lines()) {
                PhoneText.draw(g, font(), line, x + 2 * pad(), lineY, color, topBarTextScale());
                lineY += lineHeight();
            }
        }
    }

    @Override
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || y < 0 || y >= contentViewHeight()) return false;
        for (Row row : layout()) {
            if (row.action() != null && hit(pad(), scrollY(row.top()), width() - 2 * pad(), row.height(), x, y)) {
                row.action().run();
                dirty();
                return true;
            }
        }
        return false;
    }
}
