package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.MaidFeedPreference;
import com.huhutalk.common.space.SpaceModels.MaidTopicVisibility;
import com.huhutalk.common.space.SpaceModels.PlayerFeedPreference;
import com.huhutalk.common.space.SpaceModels.PrivacySettings;
import com.huhutalk.network.C2SSpacePacket;
import com.huhutalk.network.C2SSpacePacket.WritePrivacy;
import com.huhutalk.network.S2CSpacePacket.Preferences;
import com.huhutalk.network.S2CSpacePacket.GroupSharing;
import com.huhutalk.core.social.GroupPrivateSharing.Audience;
import com.huhutalk.core.social.GroupPrivateSharing.Option;
import com.huhutalk.core.social.GroupPrivateSharing.Options;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;

/** Inline dropdowns use the page's scroll area so every wrapped option can be reached on short screens. */
final class SpacePrivacySettingsPage extends SpacePhonePage {
    static final String TITLE_KEY = "gui.huhutalk.space.privacy.title";

    private record Control<E extends Enum<E>>(String key, E[] values, Function<PrivacySettings, E> current,
                                              Function<E, WritePrivacy> write) {
        String label(E value) {
            return "privacy." + key + "." + value.name().toLowerCase(Locale.ROOT);
        }
    }

    private static final List<Control<?>> CONTROLS = List.of(
            new Control<>("maid_topics", MaidTopicVisibility.values(), PrivacySettings::maidTopics,
                    C2SSpacePacket.SetMaidTopics::new),
            new Control<>("maid_feed", MaidFeedPreference.values(), PrivacySettings::maidFeed,
                    C2SSpacePacket.SetMaidFeed::new),
            new Control<>("player_feed", PlayerFeedPreference.values(), PrivacySettings::playerFeed,
                    C2SSpacePacket.SetPlayerFeed::new));

    private record Row(List<FormattedCharSequence> lines, int top, int height, String marker, Runnable action) {}

    private PrivacySettings settings;
    private Control<?> expanded;
    private Control<?> saving;
    private boolean needsRead = true;
    private boolean pending;
    private String status = "";
    private Runnable retry;
    private Options sharing;
    private Option expandedShare;
    private UUID sharingCursor;
    private boolean showSharing;
    private String sharingStatus = "";

    static void open() {
        PhoneOverlay.pushPage(new SpacePrivacySettingsPage());
    }

    @Override protected String title() { return PhoneText.tr(TITLE_KEY); }

    @Override protected int pageBackground() { return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList(); }
    @Override boolean survivesSessionChange() { return true; }

    @Override void notice(SpaceClient.Update update) {
        // Timeline invalidation also accompanies a successful preference save.
        if (update == SpaceClient.Update.SESSION_CHANGED) super.notice(update);
    }

    @Override void clear() {
        settings = null;
        expanded = saving = null;
        needsRead = true;
        pending = false;
        status = "";
        retry = null;
        sharing = null;
        expandedShare = null;
        sharingCursor = null;
        showSharing = false;
        sharingStatus = "";
    }

    @Override void update(long now) {
        if (needsRead) load();
    }

    private void load() {
        needsRead = false;
        pending = true;
        status = "";
        retry = null;
        request(SpaceClient.privacySettings(), result -> {
            pending = false;
            if (result instanceof Preferences response) {
                settings = response.settings();
            } else {
                status = error(result);
                retry = this::load;
            }
        });
        dirty();
    }

    private void save(Control<?> control, WritePrivacy change) {
        saving = control;
        pending = true;
        status = "";
        retry = null;
        request(SpaceClient.savePrivacy(change), result -> {
            pending = false;
            if (result instanceof Preferences response) {
                settings = response.settings();
                expanded = saving = null;
            } else {
                status = error(result);
                retry = () -> save(control, change);
            }
        });
        dirty();
    }

    private List<Row> layout() {
        var rows = new ArrayList<Row>();
        add(rows, PhoneText.tr(SpaceParticipationSettingsPage.TITLE_KEY), "", SpaceParticipationSettingsPage::open);
        if (settings == null) {
            if (pending) add(rows, tr("loading"), "", null);
            else if (retry != null) add(rows, tr("retry", status), "", retry);
            else add(rows, tr("retry", tr("unavailable")), "", this::load);
        } else {
            for (var control : CONTROLS) addControl(rows, control);
            addSharing(rows);
        }
        return rows;
    }

    private void addSharing(List<Row> rows) {
        add(rows, tr("privacy.group_sharing"), showSharing ? "▴" : "▾", pending ? null : () -> {
            showSharing = !showSharing;
            if (showSharing && sharing == null) changeSharing(new C2SSpacePacket.ReadGroupSharing(null));
        });
        if (!showSharing) return;
        add(rows, tr("privacy.group_sharing.help"), "", null);
        if (!sharingStatus.isEmpty()) add(rows, sharingStatus, "", null);
        if (sharing == null) {
            if (!pending) add(rows, tr("retry", sharingStatus), "",
                    () -> changeSharing(new C2SSpacePacket.ReadGroupSharing(sharingCursor)));
            return;
        }
        if (sharing.rows().isEmpty()) add(rows, tr("privacy.group_sharing.empty"), "", null);
        for (Option option : sharing.rows()) {
            boolean open = option.equals(expandedShare);
            add(rows, tr("privacy.group_sharing.scope", option.groupName(), option.maidName(),
                    sharingLabel(option.audience())), open ? "▴" : "▾",
                    pending ? null : () -> expandedShare = open ? null : option);
            if (!open) continue;
            for (Audience audience : Audience.values()) {
                add(rows, sharingLabel(audience), audience == option.audience() ? "✓" : "",
                        pending ? null : () -> changeSharing(new C2SSpacePacket.SetGroupSharing(
                                option.group(), option.maid(), audience, sharingCursor)));
            }
        }
        if (sharing.nextGroup() != null) {
            add(rows, tr("privacy.group_sharing.more"), "", pending ? null
                    : () -> changeSharing(new C2SSpacePacket.ReadGroupSharing(sharing.nextGroup())));
        }
        if (sharingCursor != null) {
            add(rows, tr("privacy.group_sharing.first"), "", pending ? null
                    : () -> changeSharing(new C2SSpacePacket.ReadGroupSharing(null)));
        }
    }

    private static String sharingLabel(Audience audience) {
        return tr("privacy.group_sharing." + audience.name().toLowerCase(Locale.ROOT));
    }

    private void changeSharing(C2SSpacePacket.PrivacyOperation operation) {
        pending = true;
        sharingStatus = tr("loading");
        request(SpaceClient.groupSharing(operation), result -> {
            pending = false;
            if (result instanceof GroupSharing response) {
                sharing = response.options();
                if (operation instanceof C2SSpacePacket.ReadGroupSharing read) sharingCursor = read.after();
                expandedShare = null;
                sharingStatus = "";
            } else {
                sharingStatus = error(result);
            }
        });
        dirty();
    }

    private <E extends Enum<E>> void addControl(List<Row> rows, Control<E> control) {
        E current = control.current().apply(settings);
        boolean open = expanded == control;
        add(rows, tr("privacy." + control.key()), "", null);
        add(rows, tr(control.label(current)), open ? "▴" : "▾", pending ? null : () -> {
            expanded = open ? null : control;
        });
        if (saving == control) {
            if (pending) add(rows, tr("privacy.saving"), "", null);
            else if (retry != null) add(rows, tr("retry", status), "", retry);
        }
        if (!open) return;
        for (E value : control.values()) {
            add(rows, tr(control.label(value)), value == current ? "✓" : "", pending ? null : () -> {
                if (value == current) expanded = null;
                else save(control, control.write().apply(value));
            });
        }
    }

    private void add(List<Row> rows, String text, String marker, Runnable action) {
        float scale = topBarTextScale();
        int markerWidth = marker.isEmpty() ? (ChatPage.modern() && action != null ? PhoneText.px(12) : 0)
                : PhoneText.width(font(), marker, scale) + pad();
        int wrapWidth = Math.max(1, (int) ((width() - 4 * pad() - markerWidth) / scale));
        var lines = font().split(Component.literal(text), wrapWidth);
        int top = rows.isEmpty() ? pad() : end(rows.get(rows.size() - 1)) + pad();
        rows.add(new Row(lines, top, lines.size() * topBarLineHeight() + 2 * pad(), marker, action));
    }

    private static int end(Row row) { return row.top() + row.height(); }

    @Override protected int contentHeight() {
        var rows = layout();
        return end(rows.get(rows.size() - 1)) + pad();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        for (Row row : layout()) {
            int top = scrollY(row.top());
            if (top + row.height() <= 0 || top >= h) continue;
            boolean modern = ChatPage.modern();
            int color = modern ? (row.action() == null ? ModernInbox.muted() : ModernInbox.ink())
                    : row.action() == null ? colors().textSecondary() : colors().textPrimary();
            if (row.action() != null || !row.marker().isEmpty()) {
                if (ChatPage.modern()) ModernProfile.card(g, x + pad(), y + top, w - 2 * pad(), row.height());
                else PhoneShapes.fillRoundedRect(g, x + pad(), y + top, w - 2 * pad(), row.height(), pad(), colors().cardBg());
            }
            float scale = topBarTextScale();
            int lineY = y + top + pad();
            if (!row.marker().isEmpty()) {
                int right = x + w - 2 * pad() - PhoneText.width(font(), row.marker(), scale);
                if (modern) ModernInk.draw(g, font(), row.marker(), right, lineY,
                        row.action() == null ? ModernInbox.muted() : ModernInbox.rose(), scale);
                else PhoneText.draw(g, font(), row.marker(), right, lineY, color, scale);
            }
            if (ChatPage.modern() && row.action() != null && row.marker().isEmpty())
                ModernInk.draw(g, font(), "›", x + w - 2 * pad() - PhoneText.px(4), lineY, ModernInbox.rose(), scale);
            for (var line : row.lines()) {
                if (modern) ModernInk.draw(g, font(), line, x + 2 * pad(), lineY, color, scale);
                else PhoneText.draw(g, font(), line, x + 2 * pad(), lineY, color, scale);
                lineY += topBarLineHeight();
            }
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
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
