package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.NotificationManager.ContactType;
import com.huhutalk.client.settings.HuhuTalkClientSettings.ContactPreferences;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.ProfileAlbum;
import com.huhutalk.common.space.SpaceModels.ContactPrivacy;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

// Adapted from HuhuTalk NeoForge 4d873f7 (Apache-2.0).
final class ContactSettingsPage extends SpacePhonePage {
    static final String TITLE_KEY = "gui.huhutalk.manual.contacts.settings.title";
    private final ContactType type;
    private record Row(List<FormattedCharSequence> lines, int top, int height, Boolean checked, Runnable action) {}

    private final PhoneTextArea nickname = new PhoneTextArea().visibleLines(1).maxLength(ProfileAlbum.MAX_NAME)
            .placeholder(tr("profile.nickname"));
    private boolean editingNickname;
    private final SpaceSubject contact;
    private final String name;
    private final Consumer<ConversationArchive.Quote> onQuote;
    private final PhoneSwitch toggle = new PhoneSwitch();
    private ContactPrivacy privacy;
    private boolean pending;
    private boolean needsRead = true;
    private String status = "";

    static void open(SpaceSubject contact, String name, Consumer<ConversationArchive.Quote> onQuote) {
        if (contact.kind() == SpaceSubject.Kind.MAID) {
            PhoneOverlay.pushPage(new MaidInfoPage(contact.id(), name, onQuote));
        } else if (contact.kind() == SpaceSubject.Kind.PLAYER) {
            PhoneOverlay.pushPage(new ContactSettingsPage(ContactType.PLAYER, contact.id(), name, onQuote));
        }
    }

    private ContactSettingsPage(ContactType type, String id, String name, Consumer<ConversationArchive.Quote> onQuote) {
        this.type = type;
        this.contact = new SpaceSubject(type == ContactType.PLAYER ? SpaceSubject.Kind.PLAYER : SpaceSubject.Kind.MAID, id);
        this.name = name;
        this.onQuote = onQuote;
        this.needsRead = type == ContactType.PLAYER;
    }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), "", 0, 0);
        else super.renderTopBar(g, x, y, w);
    }

    @Override protected int pageBackground() {
        return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList();
    }

    @Override protected String title() { return PhoneText.tr(TITLE_KEY); }

    @Override void clear() {
        super.clear();
        privacy = null;
        pending = false;
        needsRead = type == ContactType.PLAYER;
        status = "";
        closeEditor();
        editingNickname = false;
    }

    @Override void update(long now) {
        if (needsRead && !pending) load();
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
        if (type == ContactType.PLAYER) rows.add(nicknameRow());
        else rows.add(textRow(PhoneText.tr("gui.huhutalk.contact.mute"), pad(),
                NotificationManager.preferences(type, contact.id()).muted(), () -> {
                    ContactPreferences local = NotificationManager.preferences(type, contact.id());
                    NotificationManager.setPreferences(type, contact.id(), new ContactPreferences(!local.muted(), local.pinned()));
                }));
        if (type == ContactType.PLAYER && ConversationArchivePage.available()) {
            var scope = new ConversationArchive.Scope(ConversationArchive.Kind.PLAYER, contact.id());
            Consumer<ConversationArchive.Quote> quoteAction = onQuote == null ? null : quote -> {
                PhoneOverlay.popPage();
                PhoneOverlay.popPage();
                onQuote.accept(quote);
            };
            addText(rows, ConversationArchivePage.tr("title"), null,
                    () -> PhoneOverlay.pushPage(new ConversationArchivePage(scope, name, quoteAction)));
        }
        ContactPreferences local = NotificationManager.preferences(type, contact.id());
        if (type == ContactType.PLAYER) add(rows, "mute", local.muted(), () -> NotificationManager.setPreferences(type, contact.id(),
                new ContactPreferences(!local.muted(), local.pinned())));
        add(rows, "pin", local.pinned(), () -> NotificationManager.setPreferences(type, contact.id(),
                new ContactPreferences(local.muted(), !local.pinned())));
        if (type == ContactType.PLAYER && privacy != null) {
            add(rows, "hide_feed", privacy.hideFromFeed(),
                    pending ? null : () -> save(new ContactPrivacy(!privacy.hideFromFeed(), privacy.denyAccess())));
            add(rows, "deny_access", privacy.denyAccess(),
                    pending ? null : () -> save(new ContactPrivacy(privacy.hideFromFeed(), !privacy.denyAccess())));
        }
        if (type != ContactType.PLAYER) return rows;
        if (pending) {
            addText(rows, tr(privacy == null ? "loading" : "privacy.saving"), null, null);
        } else if (privacy == null) {
            addText(rows, tr("retry", status.isEmpty() ? tr("unavailable") : status), null, this::load);
        } else if (!status.isEmpty()) {
            addText(rows, status, null, null);
        }
        return rows;
    }

    private void add(List<Row> rows, String key, Boolean checked, Runnable action) {
        addText(rows, PhoneText.tr("gui.huhutalk.contact." + key), checked, action);
    }

    private void addText(List<Row> rows, String text, Boolean checked, Runnable action) {
        int top = rows.get(rows.size() - 1).top() + rows.get(rows.size() - 1).height() + pad();
        rows.add(textRow(text, top, checked, action));
    }

    private int openWidth() {
        return Math.max(PhoneText.px(24), PhoneText.width(font(), PhoneText.tr("gui.huhutalk.contact.open"), PhoneText.scale(0.9f)) + pad() + 1);
    }

    private Row nicknameRow() {
        String alias = NotificationManager.playerNickname(contact.id());
        String label = tr("profile.nickname") + (alias.isBlank() ? "" : " · " + alias);
        return textRow(label, pad(), null, this::editNickname);
    }

    private Row textRow(String text, int top, Boolean checked, Runnable action) {
        int available = width() - 4 * pad();
        if (checked != null) available -= toggle.preferredWidth(font()) + pad();
        else if (action != null) available -= ChatPage.modern() ? 2 * pad() : openWidth() + pad();
        var lines = font().split(Component.literal(text), Math.max(1, (int) (available / topBarTextScale())));
        return new Row(lines, top, lines.size() * lineHeight() + 2 * pad(), checked, action);
    }

    @Override protected int contentHeight() {
        if (editingNickname) return nicknameActionsTop() + 2 * (controlHeight() + pad());
        var rows = layout();
        Row last = rows.get(rows.size() - 1);
        return last.top() + last.height() + pad();
    }

    @Override
    protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        if (editingNickname) {
            int inner = w - 2 * pad();
            nickname.bounds(pad(), scrollY(pad()), inner, nickname.preferredHeight(font()));
            nickname.render(g, x, y);
            pill(g, tr("profile.save"), x + pad(), y + scrollY(nicknameActionsTop()), inner, controlHeight(), true);
            pill(g, tr("profile.clear_nickname"), x + pad(),
                    y + scrollY(nicknameActionsTop() + controlHeight() + pad()), inner, controlHeight(), true);
            return;
        }
        for (Row row : layout()) {
            int top = scrollY(row.top());
            if (top + row.height() <= 0 || top >= h) continue;
            if (row.action() != null || row.checked() != null) {
                if (ChatPage.modern()) {
                    ModernProfile.card(g, x+pad(), y+top, w-2*pad(), row.height());
                    if (row.checked() == null) ModernInbox.icon(g, 15, x+w-3*pad(), y+top+row.height()/2,
                            PhoneText.px(10), ModernInbox.rose(), "›");
                } else PhoneShapes.fillRoundedRect(g, x + pad(), y + top, w - 2 * pad(), row.height(), pad(), colors().cardBg());
            }
            if (!ChatPage.modern() && row.checked() == null && row.action() != null) {
                int bw = openWidth();
                pill(g, PhoneText.tr("gui.huhutalk.contact.open"), x + w - 2 * pad() - bw,
                        y + top + (row.height() - controlHeight()) / 2, bw, controlHeight(), true);
            }
            if (row.checked() != null) {
                int switchW = toggle.preferredWidth(font());
                int switchH = toggle.preferredHeight(font());
                toggle.setEnabled(row.action() != null);
                toggle.setValue(row.checked());
                toggle.bounds(w - 2 * pad() - switchW, top + (row.height() - switchH) / 2, switchW, switchH);
                toggle.render(g, x, y);
            }
            int lineY = y + top + pad();
            int color = row.action() == null ? colors().textSecondary() : colors().textPrimary();
            for (var line : row.lines()) {
                if (ChatPage.modern()) ModernInk.draw(g, font(), line, x+2*pad(), lineY,
                        row.action() == null ? ModernInbox.muted() : ModernInbox.ink(), topBarTextScale());
                else PhoneText.draw(g, font(), line, x + 2 * pad(), lineY, color, topBarTextScale());
                lineY += lineHeight();
            }
        }
    }

    @Override
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || y < 0 || y >= contentViewHeight()) return false;
        if (editingNickname) {
            if (edit(nickname, x, y, button)) return true;
            int top = nicknameActionsTop();
            if (hit(pad(), scrollY(top), width() - 2 * pad(), controlHeight(), x, y)) {
                closeEditor(true);
                saveNickname(nickname.value().strip());
                return true;
            }
            if (hit(pad(), scrollY(top + controlHeight() + pad()), width() - 2 * pad(), controlHeight(), x, y)) {
                saveNickname("");
                return true;
            }
            return false;
        }
        for (Row row : layout()) {
            if (row.action() != null && hit(pad(), scrollY(row.top()), width() - 2 * pad(), row.height(), x, y)) {
                row.action().run();
                dirty();
                return true;
            }
        }
        return false;
    }
    private int nicknameActionsTop() { return 2 * pad() + nickname.preferredHeight(font()); }

    private void editNickname() {
        nickname.value(NotificationManager.playerNickname(contact.id()));
        editingNickname = true;
        setScrollOffset(0);
    }

    private void saveNickname(String value) {
        NotificationManager.setPlayerNickname(contact.id(), value);
        onBack();
    }

    @Override public boolean onBackPressed() {
        if (!(editingNickname)) return false;
        onBack();
        return true;
    }

    @Override protected void onBack() {
        if (editingNickname) {
            closeEditor();
            editingNickname = false;
            setScrollOffset(0);
            dirty();
        } else {
            super.onBack();
        }
    }

}
