package com.huhutalk.phone.pages;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.network.S2CSpacePacket.ReminderRow;
import com.huhutalk.network.SpaceParticipationOutcomePayloads;
import net.minecraft.client.gui.GuiGraphics;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

final class SpaceParticipationOutcomePage extends SpacePhonePage {
    @Override protected int pageBackground() { return spaceContentColor(); }

    private final UUID postId;
    private final Map<String, ReminderRow> rows = new LinkedHashMap<>();
    private CompletableFuture<SpaceParticipationOutcomePayloads.Result> pending;
    private boolean read = true;
    private int nextCursor;
    private String error = "";

    SpaceParticipationOutcomePage(UUID postId) {
        this.postId = postId;
    }

    @Override protected String title() { return tr("reminder_results"); }

    @Override void update(long now) {
        if (!read || pending != null) return;
        read = false;
        int cursor = nextCursor;
        var request = SpaceClient.participationOutcomes(postId, cursor);
        pending = request;
        request.whenComplete((result, failure) -> {
            if (pending != request || !current()) return;
            pending = null;
            if (failure != null || !postId.equals(result.postId()) || cursor != result.cursor()) {
                error = tr("failed");
            } else if (result.status() != SpaceParticipationOutcomePayloads.Status.OK) {
                error = tr(result.status() == SpaceParticipationOutcomePayloads.Status.UNAVAILABLE
                        ? "unavailable" : "failed");
            } else if (result.nextCursor() != 0 && (result.rows().size() != SpaceParticipationOutcomePayloads.PAGE_SIZE
                    || (long) result.nextCursor() != (long) cursor + result.rows().size())) {
                error = tr("failed");
            } else {
                result.rows().forEach(row -> rows.put(row.maid(), row));
                nextCursor = result.nextCursor();
                error = "";
            }
            dirty();
        });
    }

    @Override void clear() {
        var request = pending;
        pending = null;
        if (request != null) request.cancel(false);
        rows.clear();
        nextCursor = 0;
        error = "";
        read = true;
        setScrollOffset(0);
    }

    private int rowHeight() { return controlHeight() + pad(); }
    private int rowsTop() { return pad() + rowHeight(); }
    private int rowsEnd() { return rowsTop() + rows.size() * rowHeight(); }

    @Override protected int contentHeight() {
        return rowsEnd() + ((!error.isEmpty() || nextCursor != 0 || rows.isEmpty()) ? rowHeight() : 0);
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        boolean loading = read || pending != null;
        g.enableScissor(x, y, x + w, y + h);
        try {
            pill(g, tr("participation_results.refresh"), x + pad(), y + scrollY(pad()),
                    w - 2 * pad(), controlHeight(), current() && !loading);
            renderRows(g, x, y, w, h);
            int top = y + scrollY(rowsEnd());
            if (!current() || rows.isEmpty() && error.isEmpty()) {
                message(g, tr(!current() ? "unavailable" : loading ? "loading" : "reminder_empty"),
                        x, top, w, controlHeight());
            } else if (!error.isEmpty() || nextCursor != 0) {
                String label = loading ? tr("loading") : error.isEmpty() ? tr("more") : tr("retry", error);
                pill(g, label, x + pad(), top, w - 2 * pad(), controlHeight(), !loading);
            }
        } finally {
            g.disableScissor();
        }
    }

    private void renderRows(GuiGraphics g, int x, int y, int w, int h) {
        int index = 0;
        for (var row : rows.values()) {
            int top = scrollY(rowsTop() + index * rowHeight());
            index++;
            if (top >= h) break;
            if (top + controlHeight() <= 0) continue;
            String name = row.name().isBlank() ? tr("reminder_maid", index) : row.name();
            String outcome = tr("reminder_" + row.outcome().name().toLowerCase(Locale.ROOT));
            SpaceMaidListPage.drawMaid(this, g, row.maid(), name, outcome, x, y + top, w,
                    controlHeight(), topBarTextScale());
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || y < 0 || y >= contentViewHeight()
                || read || pending != null) return false;
        int logical = logicalY(y);
        int w = width() - 2 * pad();
        if (hit(pad(), pad(), w, controlHeight(), x, logical)) {
            clear();
        } else if ((!error.isEmpty() || nextCursor != 0)
                && hit(pad(), rowsEnd(), w, controlHeight(), x, logical)) {
            read = true;
        } else {
            return false;
        }
        dirty();
        return true;
    }
}
