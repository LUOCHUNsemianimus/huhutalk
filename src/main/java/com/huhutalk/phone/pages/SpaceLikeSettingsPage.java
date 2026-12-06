package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.network.SpaceLikeSettingsPayloads.Result;
import com.huhutalk.network.SpaceLikeSettingsPayloads.Status;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

final class SpaceLikeSettingsPage extends SpacePhonePage {
    private record Row(List<FormattedCharSequence> lines, int x, int y, int width, int height, Runnable action) {}

    private CompletableFuture<Result> pending;
    private boolean loaded;
    private boolean attempted;
    private String message;
    private boolean enabled;
    private int probability;
    private int delay;
    private int scope;

    @Override protected String title() { return label("title"); }
    @Override protected int pageBackground() { return colors().pageBgList(); }
    @Override boolean survivesSessionChange() { return true; }

    @Override void clear() {
        var previous = pending;
        pending = null;
        if (previous != null) previous.cancel(false);
        loaded = false;
        attempted = false;
        message = null;
        enabled = false;
        probability = 0;
        delay = 0;
        scope = SpaceLikeSettingsPayloads.ALL;
        setScrollOffset(0);
    }

    @Override void update(long now) {
        if (!attempted && SpaceClient.likeSettingsAvailable()) exchange(false);
    }

    private void exchange(boolean save) {
        if (!current() || pending != null || !SpaceClient.likeSettingsAvailable()) return;
        attempted = true;
        message = save ? "saving" : "loading";
        var request = SpaceClient.randomLikeSettings(save, enabled, probability, delay, scope);
        pending = request;
        request.whenComplete((result, error) -> {
            if (pending != request || !current()) return;
            pending = null;
            if (error != null) {
                message = "failed";
            } else if (result.status() == Status.OK) {
                loaded = true;
                enabled = result.enabled();
                probability = result.probability();
                delay = result.delaySeconds();
                scope = result.scope();
                message = save ? "saved" : null;
            } else {
                message = result.status() == Status.UNAVAILABLE ? "unavailable" : "failed";
            }
            dirty();
        });
        dirty();
    }

    private List<Row> layout() {
        var rows = new ArrayList<Row>();
        int x = pad();
        int w = width() - 2 * x;
        int y = add(rows, label("help"), x, x, w, null);
        if (!SpaceClient.likeSettingsAvailable()) {
            add(rows, label("unavailable"), x, y, w, null);
            return rows;
        }
        if (loaded) {
            y = add(rows, label(enabled ? "enabled" : "disabled"), x, y, w,
                    pending == null ? () -> enabled = !enabled : null);
            y = add(rows, label(scope == SpaceLikeSettingsPayloads.ALL ? "all" : "selected"), x, y, w,
                    pending == null ? this::toggleScope : null);
            y = add(rows, label("probability", probability), x, y, w, null);
            y = adjust(rows, y, probability, 100, () -> probability--, () -> probability++);
            y = add(rows, label("delay", delay), x, y, w, null);
            y = adjust(rows, y, delay, 60, () -> delay--, () -> delay++);
        }
        if (message != null) y = add(rows, label(message), x, y, w, null);
        if (pending == null && attempted) {
            String action = loaded ? ("failed".equals(message) ? "retry_save" : "save") : "retry";
            add(rows, label(action), x, y, w, () -> exchange(loaded));
        }
        return rows;
    }

    private void toggleScope() {
        scope = scope == SpaceLikeSettingsPayloads.ALL ? SpaceLikeSettingsPayloads.SELECTED : SpaceLikeSettingsPayloads.ALL;
    }

    private int adjust(List<Row> rows, int y, int value, int max, Runnable less, Runnable more) {
        int half = (width() - 3 * pad()) / 2;
        int left = add(rows, label("minus"), pad(), y, half, pending == null && value > 0 ? less : null);
        int right = add(rows, label("plus"), 2 * pad() + half, y, half, pending == null && value < max ? more : null);
        return Math.max(left, right);
    }

    private int add(List<Row> rows, String text, int x, int y, int w, Runnable action) {
        int wrapWidth = Math.max(1, (int) ((w - 2 * pad()) / topBarTextScale()));
        var lines = font().split(Component.literal(text), wrapWidth);
        int height = lines.size() * lineHeight() + 2 * pad();
        rows.add(new Row(lines, x, y, w, height, action));
        return y + height + pad();
    }

    @Override protected int contentHeight() {
        return layout().stream().mapToInt(row -> row.y() + row.height() + pad()).max().orElse(pad());
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        for (var row : layout()) {
            int top = scrollY(row.y());
            if (top + row.height() <= 0 || top >= h) continue;
            int left = x + row.x();
            if (row.action() != null) {
                PhoneShapes.fillRoundedRect(g, left, y + top, row.width(), row.height(), pad(), colors().cardBg());
            }
            int lineY = y + top + pad();
            for (var line : row.lines()) {
                PhoneText.draw(g, font(), line, left + pad(), lineY,
                        row.action() == null ? colors().textSecondary() : colors().textPrimary(), topBarTextScale());
                lineY += lineHeight();
            }
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || y < 0 || y >= contentViewHeight()) return false;
        for (var row : layout()) {
            if (row.action() != null && hit(row.x(), scrollY(row.y()), row.width(), row.height(), x, y)) {
                if ("saved".equals(message)) message = null;
                row.action().run();
                dirty();
                return true;
            }
        }
        return false;
    }

    private static String label(String key, Object... args) { return tr("random_like." + key, args); }
}
