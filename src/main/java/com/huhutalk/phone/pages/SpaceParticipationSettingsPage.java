package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.Participation;
import com.huhutalk.common.space.SpaceModels.ParticipationContact;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.network.SpaceParticipationPayloads.Action;
import com.huhutalk.network.SpaceParticipationPayloads.Result;
import com.huhutalk.network.SpaceParticipationPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

final class SpaceParticipationSettingsPage extends SpacePhonePage {
    static final String TITLE_KEY = "gui.huhutalk.space.participation.title";
    private record Row(List<FormattedCharSequence> lines, ParticipationContact contact, String detail,
                       int top, int height, Runnable action) {}

    private Result snapshot;
    private Status failure;
    private CompletableFuture<Result> pending;
    private LinkedHashSet<String> selection;
    private boolean needsRead = true;

    static void open() {
        PhoneOverlay.pushPage(new SpaceParticipationSettingsPage());
    }

    @Override protected String title() { return PhoneText.tr(TITLE_KEY); }
    @Override protected int pageBackground() { return colors().pageBgList(); }
    @Override boolean survivesSessionChange() { return true; }

    @Override void notice(SpaceClient.Update update) {
        if (update == SpaceClient.Update.SESSION_CHANGED) super.notice(update);
    }

    @Override void clear() {
        var previous = pending;
        pending = null;
        if (previous != null) previous.cancel(false);
        snapshot = null;
        failure = null;
        selection = null;
        needsRead = true;
        setScrollOffset(0);
    }

    @Override void update(long now) {
        if (needsRead && SpaceClient.participationAvailable()) read();
    }

    private void read() {
        exchange(Action.READ, ParticipationMode.SMART, List.of());
    }

    private void exchange(Action action, ParticipationMode mode, List<String> selected) {
        if (!current() || pending != null || !SpaceClient.participationAvailable()) return;
        needsRead = false;
        setScrollOffset(0);
        failure = null;
        var request = SpaceClient.participation(action, mode, selected);
        pending = request;
        request.whenComplete((result, error) -> {
            if (pending != request || !current()) return;
            pending = null;
            if (error != null) {
                failure = Status.FAILED;
                snapshot = null;
                selection = null;
            } else {
                snapshot = result;
                if (result.status() != Status.OK) failure = result.status();
                selection = null;
            }
            dirty();
        });
        dirty();
    }

    private List<Row> layout() {
        var rows = participationRows();
        if (selection == null && SpaceClient.likeSettingsAvailable()) {
            add(rows, PhoneText.tr("gui.huhutalk.space.random_like.title"),
                    () -> PhoneOverlay.pushPage(new SpaceLikeSettingsPage()));
        }
        if (selection == null) add(rows, PhoneText.tr("gui.huhutalk.space.timing.title"),
                () -> PhoneOverlay.pushPage(new SpaceInteractionTimingPage()));
        return rows;
    }

    private List<Row> participationRows() {
        var rows = new ArrayList<Row>();
        add(rows, label("scope"), null);
        add(rows, label("explicit"), null);
        if (pending != null) {
            add(rows, tr("loading"), null);
            return rows;
        }
        if (failure != null) {
            add(rows, label(failure.name().toLowerCase(Locale.ROOT)), null);
            add(rows, label("reload"), this::read);
        }
        if (snapshot == null) {
            if (failure == null) add(rows, label("unavailable"), null);
            return rows;
        }
        if (snapshot.status() == Status.UNAVAILABLE) return rows;
        if (selection != null) {
            add(rows, label("selected_help"), null);
            add(rows, label("save_selected"), () -> exchange(Action.SAVE, ParticipationMode.SELECTED,
                    List.copyOf(selection)));
            add(rows, label("cancel"), () -> {
                selection = null;
                setScrollOffset(0);
            });
            addUnavailable(rows, snapshot.settings());
            if (snapshot.contacts().isEmpty() && selection.isEmpty()) add(rows, label("empty"), null);
            for (var contact : snapshot.contacts()) {
                boolean checked = selection.contains(contact.id());
                rows.add(new Row(List.of(), contact, label(checked ? "checked" : "unchecked"),
                        nextTop(rows), 2 * lineHeight() + 2 * pad(), () -> {
                            if (!selection.remove(contact.id())) selection.add(contact.id());
                        }));
            }
            return rows;
        }
        var saved = snapshot.settings();
        if (snapshot.status() != Status.TOO_MANY_CONTACTS) addUnavailable(rows, saved);
        for (var mode : ParticipationMode.values()) {
            String text = label(mode.name().toLowerCase(Locale.ROOT));
            if (saved != null && saved.mode() == mode) text = label("current", text);
            if (mode == ParticipationMode.SELECTED) {
                add(rows, text, snapshot.status() == Status.TOO_MANY_CONTACTS ? null : () -> {
                    selection = new LinkedHashSet<>(saved == null ? List.of() : saved.selected());
                    setScrollOffset(0);
                });
            } else {
                add(rows, text, () -> exchange(Action.SAVE, mode, List.of()));
            }
        }
        if (failure == null) add(rows, label("reload"), this::read);
        add(rows, label("restore"), () -> exchange(Action.RESTORE, ParticipationMode.SMART, List.of()));
        return rows;
    }

    private void addUnavailable(List<Row> rows, Participation saved) {
        if (saved == null) return;
        for (String id : saved.selected()) {
            if (snapshot.contacts().stream().anyMatch(contact -> contact.id().equals(id))) continue;
            String name = MaidListCache.getList().stream()
                    .filter(contact -> contact.stableId().equals(id))
                    .map(contact -> contact.name()).findFirst().orElse(id);
            boolean checked = selection == null || selection.contains(id);
            add(rows, label(checked ? "unavailable_checked" : "unavailable_unchecked", name),
                    selection == null ? null : () -> {
                        if (!selection.remove(id)) selection.add(id);
                    });
        }
    }

    private static String label(String key, Object... args) { return tr("participation." + key, args); }

    private int nextTop(List<Row> rows) {
        return rows.isEmpty() ? pad() : rows.getLast().top() + rows.getLast().height() + pad();
    }

    private void add(List<Row> rows, String text, Runnable action) {
        int wrapWidth = Math.max(1, (int) ((width() - 4 * pad()) / topBarTextScale()));
        var lines = font().split(Component.literal(text), wrapWidth);
        rows.add(new Row(lines, null, "", nextTop(rows), lines.size() * lineHeight() + 2 * pad(), action));
    }

    @Override protected int contentHeight() { return nextTop(layout()); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        for (var row : layout()) {
            int top = scrollY(row.top());
            if (top + row.height() <= 0 || top >= h) continue;
            if (row.contact() != null) {
                SpaceMaidListPage.drawMaid(this, g, row.contact().id(), row.contact().name(), row.detail(),
                        x, y + top, w, row.height(), topBarTextScale());
                continue;
            }
            if (row.action() != null) {
                PhoneShapes.fillRoundedRect(g, x + pad(), y + top,
                        w - 2 * pad(), row.height(), pad(), colors().cardBg());
            }
            int lineY = y + top + pad();
            for (var line : row.lines()) {
                PhoneText.draw(g, font(), line, x + 2 * pad(), lineY,
                        row.action() == null ? colors().textSecondary() : colors().textPrimary(), topBarTextScale());
                lineY += lineHeight();
            }
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current()
                || y < 0 || y >= contentViewHeight()) return false;
        var rows = layout();
        boolean available = SpaceClient.participationAvailable();
        for (var row : rows) {
            if (!available && (selection != null || row != rows.getLast())) continue;
            if (row.action() != null && hit(pad(), scrollY(row.top()), width() - 2 * pad(), row.height(), x, y)) {
                row.action().run();
                dirty();
                return true;
            }
        }
        return false;
    }
}
