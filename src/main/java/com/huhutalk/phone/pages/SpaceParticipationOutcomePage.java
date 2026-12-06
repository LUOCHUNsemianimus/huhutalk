package com.huhutalk.phone.pages;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.network.S2CSpacePacket.ReminderRow;
import com.huhutalk.network.SpaceParticipationOutcomePayloads.Result;
import com.huhutalk.network.SpaceParticipationOutcomePayloads.Status;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

final class SpaceParticipationOutcomePage extends SpacePhonePage {
    private final UUID postId;
    private final List<ReminderRow> rows = new ArrayList<>();
    private CompletableFuture<Result> pending;
    private boolean read = true;
    private int nextCursor;
    private String feedback = "";

    SpaceParticipationOutcomePage(UUID postId) { this.postId = postId; }

    @Override protected String title() { return tr("participation_results.title"); }

    @Override protected int pageBackground() { return spaceContentColor(); }

    @Override void clear() {
        var request = pending;
        pending = null;
        if (request != null) request.cancel(false);
        rows.clear();
        nextCursor = 0;
        feedback = "";
        read = true;
        setScrollOffset(0);
    }

    @Override void update(long now) {
        if (!read || pending != null) return;
        read = false;
        var request = SpaceClient.participationOutcomes(postId, nextCursor);
        pending = request;
        request.whenComplete((result, failure) -> {
            if (pending != request || !current()) return;
            pending = null;
            if (failure != null || result.status() != Status.OK) {
                rows.clear();
                nextCursor = 0;
                setScrollOffset(0);
                feedback = tr(failure == null && result.status() == Status.UNAVAILABLE ? "unavailable" : "failed");
            } else {
                rows.addAll(result.rows());
                nextCursor = result.nextCursor();
            }
            dirty();
        });
    }

    private int rowHeight() { return 2 * lineHeight() + 2 * pad(); }
    private int rowsTop() { return 2 * pad() + controlHeight(); }
    private int rowsEnd() { return rowsTop() + rows.size() * rowHeight(); }

    @Override protected int contentHeight() {
        return rowsEnd() + (nextCursor != 0 || rows.isEmpty() ? controlHeight() + pad() : pad());
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        g.enableScissor(x, y, x + w, y + h);
        try {
            boolean loading = read || pending != null;
            pill(g, tr("participation_results.refresh"), x + pad(), y + scrollY(pad()),
                    w - 2 * pad(), controlHeight(), !loading);
            for (int i = 0; i < rows.size(); i++) {
                int top = scrollY(rowsTop() + i * rowHeight());
                if (top >= h) break;
                if (top + rowHeight() <= 0) continue;
                var row = rows.get(i);
                String name = row.name().isEmpty() ? tr("reminder_maid", i + 1) : row.name();
                String status = tr("reminder_" + row.outcome().name().toLowerCase(Locale.ROOT));
                SpaceMaidListPage.drawMaid(this, g, row.maid(), name, status,
                        x, y + top, w, rowHeight(), topBarTextScale());
            }
            if (nextCursor != 0) {
                pill(g, tr(loading ? "loading" : "more"), x + pad(), y + scrollY(rowsEnd()),
                        w - 2 * pad(), controlHeight(), !loading);
            } else if (rows.isEmpty()) {
                String label = loading ? tr("loading") : feedback.isEmpty()
                        ? tr("participation_results.empty") : feedback;
                message(g, label, x, y + scrollY(rowsTop()), w, controlHeight());
            }
        } finally {
            g.disableScissor();
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || y < 0 || y >= contentViewHeight()
                || read || pending != null) return false;
        int logical = logicalY(y);
        int w = width() - 2 * pad();
        if (hit(pad(), pad(), w, controlHeight(), x, logical)) {
            clear();
        } else if (nextCursor != 0 && hit(pad(), rowsEnd(), w, controlHeight(), x, logical)) {
            read = true;
        } else {
            return false;
        }
        dirty();
        return true;
    }
}
