package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

abstract class SpaceSettingsLayout extends SpacePhonePage {
    private record Row(String label, String control, Runnable action, String alternate, Runnable otherAction) {}

    private final List<Row> rows = new ArrayList<>();
    private CompletableFuture<?> pending;
    private Runnable retry;
    private boolean load = true;

    abstract void read();
    abstract void controls();
    abstract void reset();

    @Override void update(long now) {
        if (load) {
            load = false;
            read();
        }
    }

    @Override void clear() {
        var request = pending;
        pending = null;
        if (request != null) request.cancel(false);
        retry = null;
        load = true;
        reset();
    }

    final <T> void submit(CompletableFuture<T> request, Runnable retryAction, Consumer<T> receipt) {
        retry = null;
        pending = request;
        request.whenComplete((result, error) -> {
            if (pending != request) return;
            pending = null;
            if (current()) {
                retry = retryAction;
                if (error == null) receipt.accept(result);
                dirty();
            }
        });
    }

    final void success() { retry = null; }

    final void button(String label, String control, Runnable action) {
        rows.add(new Row(label, control, action, "", null));
    }

    final void number(String label, int value, int max, IntConsumer set) {
        rows.add(new Row(label + "  " + value, "+", value < max ? () -> set.accept(value + 1) : null,
                "−", value > 0 ? () -> set.accept(value - 1) : null));
    }

    private List<Row> layout() {
        rows.clear();
        controls();
        if (pending != null || load) button(tr("loading"), "", null);
        if (retry != null) button(tr("failed"), tr("activity.retry"), retry);
        return rows;
    }

    private int rowHeight() { return controlHeight() + pad(); }

    @Override protected int contentHeight() { return pad() + layout().size() * rowHeight(); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        int top = scrollY(pad());
        for (Row row : layout()) {
            if (top + controlHeight() > 0 && top < h) {
                int control = (w - 3 * pad()) / 2;
                int small = controlHeight();
                boolean numeric = !row.alternate().isEmpty();
                int labelWidth = w - (numeric ? 2 * small + 4 * pad() : control + 3 * pad());
                float scale = topBarTextScale();
                PhoneText.draw(g, font(), PhoneText.truncate(font(), row.label(), Math.max(0, labelWidth), scale),
                        x + pad(), y + top + (controlHeight() - topBarLineHeight()) / 2,
                        colors().textPrimary(), scale);
                if (!row.control().isEmpty()) {
                    int size = numeric ? small : control;
                    pill(g, row.control(), x + w - pad() - size, y + top, size, controlHeight(),
                            pending == null && available() && row.action() != null);
                }
                if (numeric) {
                    pill(g, row.alternate(), x + w - 2 * pad() - 2 * small, y + top, small, controlHeight(),
                            pending == null && available() && row.otherAction() != null);
                }
            }
            top += rowHeight();
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || !available() || pending != null
                || y < 0 || y >= contentViewHeight()) return false;
        int top = scrollY(pad());
        for (Row row : layout()) {
            boolean numeric = !row.alternate().isEmpty();
            int size = numeric ? controlHeight() : (width() - 3 * pad()) / 2;
            Runnable run = null;
            if (hit(width() - pad() - size, top, size, controlHeight(), x, y)) run = row.action();
            if (numeric && hit(width() - 2 * pad() - 2 * size, top, size, controlHeight(), x, y)) {
                run = row.otherAction();
            }
            if (run != null) {
                run.run();
                dirty();
                return true;
            }
            top += rowHeight();
        }
        return false;
    }
}
