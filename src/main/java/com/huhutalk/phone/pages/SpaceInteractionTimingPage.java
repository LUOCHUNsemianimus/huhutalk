package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneStepper;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneWidget;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.network.SpaceInteractionTimingPayloads.Result;
import com.huhutalk.network.SpaceInteractionTimingPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * 「互动节奏」子页。
 *
 * <p>只承载布局与草稿：读取/保存仍走 {@link SpaceClient#interactionTiming(boolean, int, int)}
 * 的现有独立边界。草稿仅由成功读取或成功保存回执初始化，只有底部「保存」会触发写入；
 * 取消与顶栏返回都丢弃未提交草稿并回到原页面。
 */
final class SpaceInteractionTimingPage extends SpacePhonePage {
    private static final int MAX_SECONDS = 60;
    private static final double[] SECONDS = seconds();

    private static double[] seconds() {
        double[] out = new double[MAX_SECONDS + 1];
        for (int i = 0; i <= MAX_SECONDS; i++) {
            out[i] = i;
        }
        return out;
    }

    private CompletableFuture<Result> pending;
    private boolean loaded;
    private boolean attempted;
    /** 读取失败提示键；null 表示无读取错误。 */
    private String readError;
    /** 保存过程/结果提示键；null 表示没有可显示的保存状态。 */
    private String status;
    private int first;
    private int interval;

    private final PhoneStepper firstStepper = new PhoneStepper()
            .steps(SECONDS)
            .onChange(value -> {
                first = value.intValue();
                edited();
            });
    private final PhoneStepper intervalStepper = new PhoneStepper()
            .steps(SECONDS)
            .onChange(value -> {
                interval = value.intValue();
                edited();
            });
    /** 复用上面两个 PhoneStepper 的档位/边界交互，只把箭头换成带方向禁用色的渲染。 */
    private final TimingStepper firstControl = new TimingStepper(firstStepper,
            () -> first < MAX_SECONDS, () -> first > 0, this::colors);
    private final TimingStepper intervalControl = new TimingStepper(intervalStepper,
            () -> interval < MAX_SECONDS, () -> interval > 0, this::colors);

    @Override protected String title() { return label("title"); }
    @Override protected int pageBackground() { return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList(); }
    @Override boolean survivesSessionChange() { return true; }

    @Override void clear() {
        var previous = pending;
        pending = null;
        if (previous != null) previous.cancel(false);
        loaded = false;
        attempted = false;
        readError = null;
        status = null;
        first = 0;
        interval = 0;
        firstStepper.setValue(0);
        intervalStepper.setValue(0);
        setScrollOffset(0);
    }

    @Override void update(long now) {
        if (!attempted && !loaded && SpaceClient.timingAvailable()) read();
    }

    /** 参数只在加载成功后可见、可改；保存成功回执同样以服务器读回值刷新草稿。 */
    private boolean editable() {
        return loaded && pending == null;
    }

    private void read() {
        if (!current() || pending != null || !SpaceClient.timingAvailable()) return;
        attempted = true;
        readError = null;
        // 读取请求总是带合法占位参数；保存标记为 false，服务端不会写入。
        var request = SpaceClient.interactionTiming(false, 0, 0);
        pending = request;
        request.whenComplete((result, error) -> {
            if (pending != request || !current()) return;
            pending = null;
            if (error != null) {
                readError = "read_failed";
            } else if (result.status() == Status.OK) {
                loaded = true;
                first = result.firstSeconds();
                interval = result.intervalSeconds();
                status = null;
            } else {
                readError = result.status() == Status.UNAVAILABLE ? "unavailable" : "read_failed";
            }
            dirty();
        });
        dirty();
    }

    private void save() {
        if (!loaded || pending != null || !current() || !SpaceClient.timingAvailable()) return;
        status = "saving";
        var request = SpaceClient.interactionTiming(true, first, interval);
        pending = request;
        request.whenComplete((result, error) -> {
            if (pending != request || !current()) return;
            pending = null;
            if (error != null) {
                status = "save_failed";
            } else if (result.status() == Status.OK) {
                loaded = true;
                first = result.firstSeconds();
                interval = result.intervalSeconds();
                status = "saved";
            } else {
                status = "save_failed";
            }
            dirty();
        });
        dirty();
    }

    /** 保存成功提示只在草稿未再修改时保留，避免把旧回执当成当前值已保存。 */
    private void edited() {
        if ("saved".equals(status)) status = null;
        dirty();
    }

    private void syncSteppers() {
        firstStepper.setValue(first);
        intervalStepper.setValue(interval);
        boolean editable = editable();
        firstStepper.setEnabled(editable);
        intervalStepper.setEnabled(editable);
        firstControl.setEnabled(editable);
        intervalControl.setEnabled(editable);
    }

    private List<SpaceSettingsLayout.Group> groups() {
        List<SpaceSettingsLayout.Row> rows = new ArrayList<>();
        if (!SpaceClient.timingAvailable()) {
            rows.add(SpaceSettingsLayout.note(label("unavailable")));
        } else if (!loaded) {
            rows.add(SpaceSettingsLayout.note(label(attempted && readError != null ? readError : "loading")));
            if (readError != null) {
                rows.add(SpaceSettingsLayout.action(label("retry"), this::read));
            }
        } else {
            syncSteppers();
            rows.add(SpaceSettingsLayout.control(label("first"), label("seconds", first), firstControl));
            rows.add(SpaceSettingsLayout.control(label("interval"), label("seconds", interval), intervalControl));
            if (status != null) {
                rows.add(SpaceSettingsLayout.note(label(status)));
            }
        }
        return List.of(SpaceSettingsLayout.group(label("section"), rows, List.of(
                SpaceSettingsLayout.note(label("help")))));
    }

    private SpaceSettingsLayout.Layout layout() {
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groups());
    }

    @Override protected int contentHeight() {
        return layout().totalHeight();
    }

    /** 固定动作条占用的底部高度；内容滚动区到这里为止，按钮热区独立。 */
    @Override protected int bottomInset() {
        return SpaceSettingsLayout.actionsHeight();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        var layout = layout();
        int view = contentViewHeight();
        g.enableScissor(x, y, x + w, y + view);
        try {
            SpaceSettingsLayout.render(g, font(), layout, x, y, colors());
        } finally {
            g.disableScissor();
        }
        SpaceSettingsLayout.renderGroupActions(g, font(), x, y, width(), view, colors(),
                label("cancel"), label("save"), pending == null,
                loaded && pending == null && SpaceClient.timingAvailable());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || y < 0) return false;

        int view = contentViewHeight();
        if (y >= view) {
            // 固定动作条与滚动内容分开判定：这里只认取消/保存，不再落到任何行。
            if (pending != null) return true;
            var actions = SpaceSettingsLayout.actions(width(), view);
            int hit = actions.hit(x, y);
            if (hit == SpaceSettingsLayout.ACTION_CANCEL) {
                PhoneOverlay.popPage();
                return true;
            }
            if (hit == SpaceSettingsLayout.ACTION_SAVE) {
                if (editable() && SpaceClient.timingAvailable()) save();
                return true;
            }
            return true;
        }

        var layout = layout();
        for (var row : layout.rows()) {
            if (row.widget() != null && row.widget().mousePressed(x, y, button)) {
                dirty();
                return true;
            }
            if (row.action() != null && row.hit(x, y)) {
                row.action().run();
                dirty();
                return true;
            }
        }
        return false;
    }

    /**
     * 与 {@link PhoneStepper} 同形态的双箭头控件。
     *
     * <p>档位吸附、边界消费和点击命中仍由内部的 {@link PhoneStepper} 完成，这里只接管绘制：
     * 不可用的方向（0/60 秒边界、读取未完成或保存中）改用主题弱化色，与可用的强调色可辨。
     * 保存中控件整体禁用，两个方向同时置灰。
     */
    private static final class TimingStepper extends PhoneWidget {
        /** 与 PhoneStepper 的箭头字号一致。 */
        private static final float ARROW_SCALE = 0.5f;

        private final PhoneStepper delegate;
        private final Supplier<Boolean> canIncrease;
        private final Supplier<Boolean> canDecrease;
        private final Supplier<ColorScheme> theme;

        TimingStepper(PhoneStepper delegate, Supplier<Boolean> canIncrease,
                      Supplier<Boolean> canDecrease, Supplier<ColorScheme> theme) {
            this.delegate = delegate;
            this.canIncrease = canIncrease;
            this.canDecrease = canDecrease;
            this.theme = theme;
        }

        @Override
        public int preferredWidth(Font font) {
            return delegate.preferredWidth(font);
        }

        @Override
        public int preferredHeight(Font font) {
            return delegate.preferredHeight(font);
        }

        @Override
        public void render(GuiGraphics g, int originX, int originY) {
            Font font = Minecraft.getInstance().font;
            int box = PhoneStepper.boxSize(font);
            if (box <= 0) {
                return;
            }
            // 箭头间距与 delegate 的 preferredHeight 同源，避免自定义间距又漂移。
            int gap = Math.max(0, delegate.preferredHeight(font) - 2 * box);
            ColorScheme colors = theme.get();
            boolean usable = enabled();
            int upColor = usable && canIncrease.get() ? colors.accent() : colors.textMuted();
            int downColor = usable && canDecrease.get() ? colors.accent() : colors.textMuted();
            int x = originX + x();
            int y = originY + y();
            if (ChatPage.modern()) {
                for (int i = 0; i < 2; i++) {
                    boolean active = usable && (i == 0 ? canIncrease.get() : canDecrease.get());
                    int top = y + i * (box + gap);
                    com.huhutalk.api.phone.ui.PhoneShapes.fillRoundedRect(g, x, top, box, box,
                            box / 3, active ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E3ED) : 0xFFEFE9ED);
                    int cx = x + box / 2, cy = top + box / 2, d = Math.max(1, box / 4);
                    int ink = active ? ModernInbox.rose() : ModernInbox.muted();
                    g.fill(cx - d, cy, cx + d + 1, cy + 1, ink);
                    if (i == 0) g.fill(cx, cy - d, cx + 1, cy + d + 1, ink);
                }
                return;
            }
            PhoneText.drawCenteredIn(g, font, "▲", x, y, box, box, upColor,
                    PhoneText.scale(ARROW_SCALE));
            PhoneText.drawCenteredIn(g, font, "▼", x, y + box + gap, box, box, downColor,
                    PhoneText.scale(ARROW_SCALE));
        }

        @Override
        public boolean mousePressed(double px, double py, int button) {
            if (!enabled()) {
                return false;
            }
            // 命中与档位边界交给 PhoneStepper：本层只替换视觉，不复制状态机。
            delegate.bounds(x(), y(), width(), height());
            delegate.setEnabled(true);
            return delegate.mousePressed(px, py, button);
        }
    }

    private static String label(String key, Object... args) {
        return tr("timing." + key, args);
    }
}
