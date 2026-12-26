package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.CredentialStatus;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextSource;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.SponsorStatus;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Action;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Receipt;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Request;
import com.huhutalk.network.GroupDialoguePaymentPayloads.Result;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

final class GroupDialoguePaymentPage extends PhonePage {
    static final String PREFIX = "gui.huhutalk.group_payment.";
    private final UUID group;
    private final ClientPacketListener connection = Minecraft.getInstance().getConnection();
    private final PhoneTextInput secret = new PhoneTextInput().masked(true).maxLength(4096);
    private final PhoneTextInput limit = new PhoneTextInput().maxLength(10);
    private final Consumer<Receipt> receiver = this::receive;
    private Receipt state;
    private Receipt personalState;
    private Action pendingAction;
    private boolean pendingPersonal;
    private boolean nextReadPersonal;
    private boolean refreshPersonal;
    private boolean readRetried;
    private SecretEditor editor;
    private String notice = "";
    static final long READ_RETRY_DELAY = 150_000_000L;
    private long deadline;
    private long readRetryAt;
    private static final int UNLIMITED = -1;
    private Integer pendingLimit;
    private boolean open;
    private Panel panel = Panel.NONE;

    private enum Panel { NONE, BUDGET, PAUSE, RESUME }

    private final PhoneSwitch toggle = new PhoneSwitch();

    private record Row(String text, Runnable select, Boolean checked) {
        private Row(String text, Runnable select) {
            this(text, select, null);
        }
    }

    GroupDialoguePaymentPage(UUID group) {
        this.group = group;
        limit.onCommit(text -> {
            pendingLimit = null;
            limit.value("");
            try {
                pendingLimit = Integer.parseInt(text);
            } catch (NumberFormatException invalid) {
                notice = tr("invalid");
            }
            if (pendingLimit == null || pendingLimit < (GroupDialoguePaymentClient.budgetAvailable(connection) ? 0 : 1)) {
                pendingLimit = null;
                notice = tr("invalid");
            } else notice = "";
        });
    }

    static void open(UUID group) {
        PhoneOverlay.pushPage(new GroupDialoguePaymentPage(group));
    }

    static String tr(String key, Object... args) {
        return PhoneText.tr(PREFIX + key, args);
    }

    @Override protected String title() { return tr(group == null ? (ChatPage.modern() ? "services" : "personal") : "sponsor"); }
    @Override protected boolean showBackButton() { return true; }
    @Override protected int pageBackground() { return ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F2F5) : colors().pageBgList(); }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    @Override public void onOpen() {
        open = true;
        refresh();
    }

    @Override public void onClose() {
        open = false;
        readRetryAt = 0;
        reset();
    }

    private void reset() {
        GroupDialoguePaymentClient.cancel(receiver);
        deadline = 0;
        pendingAction = null;
        state = null;
        personalState = null;
        pendingLimit = null;
        panel = Panel.NONE;
        if (secret.focused()) secret.endEdit(false);
        if (limit.focused()) limit.endEdit(false);
        secret.value("");
        limit.value("");
        if (editor != null && Minecraft.getInstance().screen == editor) {
            Minecraft.getInstance().setScreen(null);
        }
    }

    private boolean currentConnection() {
        return connection == Minecraft.getInstance().getConnection()
                && GroupDialoguePaymentClient.secure(connection);
    }

    private boolean ready() {
        return open && currentConnection() && pendingAction == null && readRetryAt == 0;
    }

    private void refresh() {
        readRetried = false;
        refreshPersonal = group != null;
        send(group == null, Action.READ, 0, 0, null);
    }

    private void send(Action action, long version, int cap, String value) {
        send(group == null, action, version, cap, value);
    }

    private void send(boolean personal, Action action, long version, int cap, String value) {
        if (!open || pendingAction != null || readRetryAt != 0) return;
        if (!GroupDialoguePaymentClient.available(connection)) {
            notice = tr("unavailable");
            return;
        }
        if (!currentConnection()) {
            notice = tr("untrusted");
            return;
        }
        Receipt previous = personal ? personalState : state;
        var request = new Request(UUID.randomUUID(), previous == null ? null : previous.token(),
                GroupDialoguePaymentClient.nextOperation(), personal ? null : group, action, version, cap, value);
        boolean sent = action == Action.SET_LLM
                ? GroupDialoguePaymentClient.sendDeepSeek(connection, request, receiver)
                : GroupDialoguePaymentClient.send(connection, request,
                        previous == null || previous.llm() == null ? 0 : previous.llm().version(), receiver);
        if (!sent) {
            notice = tr(action == Action.SET_LLM ? "deepseek_unavailable" : "unavailable");
            return;
        }
        pendingAction = action;
        pendingPersonal = personal;
        deadline = System.nanoTime() + 8_000_000_000L;
        notice = tr("loading");
    }

    private void queueRead(boolean personal, boolean retry) {
        nextReadPersonal = personal;
        readRetried = retry;
        readRetryAt = System.nanoTime() + READ_RETRY_DELAY;
    }

    private void receive(Receipt receipt) {
        if (!open || !currentConnection() || pendingAction == null
                || System.nanoTime() - deadline >= 0) return;
        Action action = pendingAction;
        boolean personal = pendingPersonal;
        deadline = 0;
        pendingAction = null;
        secret.value("");
        if (receipt.result() == Result.OK) {
            if (personal) {
                personalState = receipt;
                if (group == null) state = receipt;
            } else {
                state = receipt;
            }
            notice = "";
            if (action != Action.READ) {
                pendingLimit = null;
                panel = Panel.NONE;
            }
        } else {
            notice = resultText(receipt.result());
        }
        if (action == Action.READ && receipt.result() == Result.SLOW_DOWN && !readRetried) {
            queueRead(personal, true);
        } else if (group != null && action == Action.READ && !personal && refreshPersonal) {
            refreshPersonal = false;
            queueRead(true, false);
        } else if (group != null && personal && action != Action.READ && receipt.result() == Result.OK) {
            queueRead(false, false);
        } else if (group == null && action == Action.SET_LLM && receipt.result() == Result.OK) {
            queueRead(true, false);
        }
        PhoneOverlay.requestRedraw();
    }

    void tickReadRetry() {
        if (!currentConnection()) {
            if (deadline != 0 || readRetryAt != 0 || state != null || personalState != null || editor != null) {
                readRetryAt = 0;
                reset();
                PhoneOverlay.requestRedraw();
            }
            return;
        }
        long now = System.nanoTime();
        if (deadline != 0 && now - deadline >= 0) {
            reset();
            notice = tr("unavailable");
            PhoneOverlay.requestRedraw();
        }
        if (readRetryAt != 0 && now - readRetryAt >= 0) {
            readRetryAt = 0;
            send(nextReadPersonal, Action.READ, 0, 0, null);
        }
    }

    static String resultText(Result result) {
        return tr(result.name().toLowerCase(Locale.ROOT));
    }

    private List<Row> rows() {
        var rows = new ArrayList<Row>();
        if (!currentConnection()) {
            rows.add(new Row(tr("untrusted"), null));
            return rows;
        }
        if (!notice.isEmpty()) rows.add(new Row(notice, null));
        if (pendingAction != null) return rows;
        if (personalState != null) {
            var source = personalState.textSource();
            if (source != null) {
                rows.add(new Row(textSourceState(source), null));
                if (source.model() != null) rows.add(new Row(textSourceModel(source), null));
            }
            addCredential(rows, "llm", personalState.llm(), Action.SET_LLM, Action.CLEAR_LLM);
            addCredential(rows, "tts", personalState.tts(), Action.SET_TTS, Action.CLEAR_TTS);
            var recognition = personalState.recognition();
            if (recognition != null) {
                Runnable change = recognition.enabled()
                        ? () -> send(Action.DISABLE_RECOGNITION, recognition.version(), 0, null)
                        : recognition.mayEnable()
                        ? () -> send(Action.ENABLE_RECOGNITION, recognition.version(), 0, null) : null;
                rows.add(new Row(tr("stt_label"), change, recognition.enabled()));
                if (recognition.destination() != null) {
                    rows.add(new Row(tr("stt_cost", recognition.destination()), null));
                }
            }
        }
        rows.add(new Row(tr("refresh"), this::refresh));
        return rows;
    }

    private SpaceSettingsLayout.Layout sponsorLayout() {
        boolean canChange = ready();
        var sponsor = state == null ? null : state.sponsor();
        var globalRows = List.of(credentialRow("llm", personalState == null ? null : personalState.llm(), Action.SET_LLM),
                credentialRow("tts", personalState == null ? null : personalState.tts(), Action.SET_TTS));
        var groups = new ArrayList<SpaceSettingsLayout.Group>();
        boolean oldServer = currentConnection() && GroupDialoguePaymentClient.available(connection)
                && !GroupDialoguePaymentClient.deepSeekAvailable(connection);
        var credentials = SpaceSettingsLayout.group(tr(ChatPage.modern() ? "mine" : "global_setup"), globalRows,
                List.of(SpaceSettingsLayout.note(tr(oldServer ? "deepseek_unavailable" : "inherited_help"))));
        if (!ChatPage.modern()) groups.add(credentials);

        Runnable authorize = sponsor == null ? null : sponsor.enabled() && sponsor.mayDisable() ? () -> showPanel(Panel.PAUSE)
                : sponsor.paused() && sponsor.mayResume() ? () -> showPanel(Panel.RESUME)
                : sponsor.mayEnable() ? () -> showPanel(Panel.BUDGET) : null;
        Runnable chooseLimit = sponsor != null && sponsor.mayEnable() ? () -> showPanel(Panel.BUDGET) : null;
        String status = sponsor == null ? tr("not_read")
                : tr(sponsor.paused() ? "status_paused" : sponsor.enabled() ? "status_on" : "status_off");
        String cap = sponsor == null || !sponsor.enabled() && !sponsor.paused() && sponsor.dailyLimit() == 0
                ? tr(sponsor == null ? "not_read" : "unset")
                : sponsor.unlimited() ? tr("unlimited") : tr("count", sponsor.dailyLimit());
        var local = new ArrayList<SpaceSettingsLayout.Row>();
        if (ChatPage.modern() && sponsor != null && (sponsor.enabled() || sponsor.paused())) {
            local.add(SpaceSettingsLayout.control(tr("occupied"), sponsor.used() + " / " + cap, null)
                    .usage(sponsor.used(), sponsor.unlimited() ? -1 : sponsor.dailyLimit()));
            local.add(SpaceSettingsLayout.note(tr("units")));
        }
        local.add(setting(tr("this_group_sponsor"), status, canChange ? authorize : null));
        local.add(setting(tr("this_group_cap"), cap, canChange ? chooseLimit : null));
        if (panel != Panel.NONE && sponsor != null && canChange) addPanelRows(local, sponsor);

        var notes = new ArrayList<SpaceSettingsLayout.Row>();
        if (!currentConnection()) notes.add(SpaceSettingsLayout.note(tr("untrusted")));
        else if (sponsor != null && !sponsor.mayEnable() && authorize == null) {
            boolean hasText = personalState != null && personalState.llm() != null && personalState.llm().present();
            notes.add(SpaceSettingsLayout.note(tr(hasText ? "group_permission_help" : "group_key_help")));
        }
        if (!ChatPage.modern() && sponsor != null && (sponsor.enabled() || sponsor.paused()))
            notes.add(SpaceSettingsLayout.note(tr("used_short", sponsor.used())));
        if (currentConnection() && !notice.isEmpty()) {
            notes.add(SpaceSettingsLayout.note(notice));
            if (canChange) notes.add(SpaceSettingsLayout.action(tr("refresh"), this::refresh));
        }
        if (sponsor != null) {
            if (GroupDialoguePaymentClient.budgetAvailable(connection)) {
                notes.add(SpaceSettingsLayout.note(tr("confirmed", sponsor.confirmed())));
                notes.add(SpaceSettingsLayout.note(tr("unknown", sponsor.unknown())));
                notes.add(SpaceSettingsLayout.note(tr("reserved", sponsor.reserved())));
                notes.add(SpaceSettingsLayout.note(tr("other_limits")));
            }
            addSource(notes, sponsor.textSource());
        }
        String heading = ChatPage.modern() && sponsor != null && (sponsor.enabled() || sponsor.paused())
                ? tr(sponsor.own() ? "own" : "shared") : tr("this_group_setup");
        groups.add(SpaceSettingsLayout.group(heading, local, notes));
        if (ChatPage.modern()) groups.add(credentials);
        groups.add(SpaceSettingsLayout.group("", List.of(SpaceSettingsLayout.nav(tr("personal"),
                () -> open(null))), List.of()));
        if (ChatPage.modern()) {
            return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groups);
        }
        return SpaceSettingsLayout.layout(font(), width(), scrollOffset(), groups);
    }

    private SpaceSettingsLayout.Row credentialRow(String slot, CredentialStatus status, Action action) {
        boolean editable = ready() && status != null
                && (action != Action.SET_LLM || GroupDialoguePaymentClient.deepSeekAvailable(connection));
        Runnable edit = editable ? () -> editSecret(action, status.version()) : null;
        return setting(tr(slot + "_label"), credentialValue(status), edit);
    }

    private String credentialValue(CredentialStatus status) {
        return tr(status == null ? "not_read" : status.inherited() ? "credential_inherited" : status.present() ? "credential_configured"
                : "unset");
    }

    private static SpaceSettingsLayout.Row setting(String label, String value, Runnable action) {
        return action == null ? SpaceSettingsLayout.control(label, value, null).enabled(false)
                : SpaceSettingsLayout.nav(label, () -> value, action);
    }

    private void showPanel(Panel next) {
        panel = next;
        pendingLimit = null;
        notice = "";
    }

    private void addPanelRows(List<SpaceSettingsLayout.Row> rows, SponsorStatus sponsor) {
        switch (panel) {
            case PAUSE -> rows.add(SpaceSettingsLayout.action(tr("pause"),
                    () -> send(Action.DISABLE, sponsor.version(), 0, null)));
            case RESUME -> rows.add(SpaceSettingsLayout.action(tr("resume"),
                    () -> send(Action.RESUME, sponsor.version(), 0, null)));
            case BUDGET -> {
                rows.add(SpaceSettingsLayout.action(tr("enter_limit"), () -> {
                    limit.value(pendingLimit != null && pendingLimit >= 0 ? Integer.toString(pendingLimit)
                            : sponsor.dailyLimit() > 0 ? Integer.toString(sponsor.dailyLimit()) : "");
                    limit.startEditing();
                }));
                if (GroupDialoguePaymentClient.budgetAvailable(connection)) {
                    rows.add(SpaceSettingsLayout.action(tr("select_unlimited"), () -> {
                        pendingLimit = UNLIMITED;
                        notice = "";
                    }));
                }
                if (pendingLimit != null) {
                    rows.add(SpaceSettingsLayout.note(tr("confirm_payer")));
                    rows.add(SpaceSettingsLayout.action(tr("confirm_cap", pendingLimit == UNLIMITED
                            ? tr("unlimited") : tr("count", pendingLimit)),
                            () -> send(Action.ENABLE, sponsor.version(), pendingLimit, null)));
                }
            }
            case NONE -> { }
        }
        rows.add(SpaceSettingsLayout.action(tr("cancel_action"), () -> showPanel(Panel.NONE)));
    }

    private static void addSource(List<SpaceSettingsLayout.Row> rows, TextSource source) {
        if (source == null) return;
        rows.add(SpaceSettingsLayout.note(textSourceState(source)));
        if (source.model() != null) rows.add(SpaceSettingsLayout.note(textSourceModel(source)));
    }

    static String textSourceState(TextSource source) {
        return Component.translatable(
                "huhutalk.group.dialogue.source." + source.state().name().toLowerCase(Locale.ROOT)).getString();
    }

    static String textSourceModel(TextSource source) {
        return tr("text_model", source.provider(), source.model());
    }

    private SpaceSettingsLayout.Layout personalLayout() {
        var groups = new ArrayList<SpaceSettingsLayout.Group>();
        if (!currentConnection() || !notice.isEmpty()) {
            groups.add(SpaceSettingsLayout.group("", List.of(SpaceSettingsLayout.note(
                    currentConnection() ? notice : tr("untrusted"))), List.of()));
        }
        if (currentConnection() && pendingAction == null) {
            if (personalState != null) {
                var source = new ArrayList<SpaceSettingsLayout.Row>();
                addSource(source, personalState.textSource());
                if (!source.isEmpty()) groups.add(SpaceSettingsLayout.group(tr("text_personal"), source, List.of()));
                addService(groups, "llm", personalState.llm(), Action.SET_LLM, Action.CLEAR_LLM);
                addService(groups, "tts", personalState.tts(), Action.SET_TTS, Action.CLEAR_TTS);
                var recognition = personalState.recognition();
                if (recognition != null) {
                    Runnable change = recognition.enabled()
                            ? () -> send(Action.DISABLE_RECOGNITION, recognition.version(), 0, null)
                            : recognition.mayEnable()
                            ? () -> send(Action.ENABLE_RECOGNITION, recognition.version(), 0, null) : null;
                    toggle.setEnabled(change != null);
                    toggle.setValue(recognition.enabled());
                    var info = new ArrayList<SpaceSettingsLayout.Row>();
                    if (recognition.destination() != null)
                        info.add(SpaceSettingsLayout.note(tr("stt_cost", recognition.destination())));
                    if (change == null) info.add(SpaceSettingsLayout.note(tr("stt_locked")));
                    groups.add(SpaceSettingsLayout.group(tr("stt"), List.of(
                            SpaceSettingsLayout.control(tr("stt_label"), toggle, change).enabled(change != null)), info));
                }
            }
            groups.add(SpaceSettingsLayout.group("", List.of(
                    SpaceSettingsLayout.formButton(tr("refresh"), this::refresh, false)), List.of()));
        }
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groups);
    }

    private void addService(List<SpaceSettingsLayout.Group> groups, String slot, CredentialStatus status,
                            Action save, Action clear) {
        if (status == null) return;
        var actions = new ArrayList<SpaceSettingsLayout.Row>();
        actions.add(credentialRow(slot, status, save));
        if (save == Action.SET_LLM && !GroupDialoguePaymentClient.deepSeekAvailable(connection))
            actions.add(SpaceSettingsLayout.note(tr("deepseek_unavailable")));
        else if (status.present() && !status.inherited())
            actions.add(SpaceSettingsLayout.formButton(tr(slot + "_clear"),
                    () -> send(clear, status.version(), 0, null), false));
        groups.add(SpaceSettingsLayout.group(tr(slot + "_service"), actions, List.of()));
    }

    private void addCredential(List<Row> rows, String slot, CredentialStatus status, Action save, Action clear) {
        if (status == null) return;
        rows.add(new Row(tr(slot + "_label") + " · " + credentialValue(status), null));
        if (save == Action.SET_LLM && !GroupDialoguePaymentClient.deepSeekAvailable(connection)) {
            rows.add(new Row(tr("deepseek_unavailable"), null));
            return;
        }
        rows.add(new Row(tr(slot + "_save"), () -> editSecret(save, status.version())));
        if (status.present() && !status.inherited()) rows.add(new Row(tr(slot + "_clear"),
                () -> send(clear, status.version(), 0, null)));
    }

    private void editSecret(Action action, long version) {
        secret.value("").onCommit(value -> {
            secret.value("");
            if (value.isEmpty()) notice = tr("invalid");
            else send(true, action, version, 0, value.strip());
        });
        editor = new SecretEditor();
        Minecraft.getInstance().setScreen(editor);
    }

    private final class SecretEditor extends PhoneTextCaptureScreen {
        private EditBox input;

        SecretEditor() { super(secret); }

        @Override protected EditBox createEditBox() {
            input = new EditBox(font, 0, 0, 1, 1, Component.empty()) {
                @Override public void updateWidgetNarration(NarrationElementOutput output) {}
            };
            return input;
        }

        @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            return isCopy(keyCode) || isCut(keyCode) || super.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override public void tick() {
            if (!open || connection != Minecraft.getInstance().getConnection()
                    || !GroupDialoguePaymentClient.secure(connection)) Minecraft.getInstance().setScreen(null);
        }

        @Override public void onClose() {
            if (secret.focused()) secret.endEdit(false);
            super.onClose();
        }

        @Override public void removed() {
            if (secret.focused()) secret.endEdit(false);
            if (input != null) input.setValue("");
            secret.value("");
            secret.onCommit(null);
            editor = null;
        }
    }

    private static int rowHeight() { return PhoneText.px(30); }

    @Override protected int contentHeight() { return group != null ? sponsorLayout().totalHeight()
            : ChatPage.modern() ? personalLayout().totalHeight() : rows().size() * rowHeight(); }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        int pad = PhoneText.px(6);
        if (group != null) {
            SpaceSettingsLayout.render(graphics, font(), sponsorLayout(), x, y, colors());
        } else if (ChatPage.modern()) {
            SpaceSettingsLayout.render(graphics, font(), personalLayout(), x, y, colors());
        } else {
            renderPersonalRows(graphics, x, y, w, pad);
        }
        if (secret.focused() || limit.focused()) {
            var field = secret.focused() ? secret : limit;
            int height = field.preferredHeight(font());
            field.bounds(pad, h - height, w - 2 * pad, height);
            field.render(graphics, x, y);
        }
    }

    private void renderPersonalRows(GuiGraphics graphics, int x, int y, int w, int pad) {
        int top = scrollY(0);
        for (Row row : rows()) {
            float scale = PhoneText.scale(.8f);
            boolean isSwitch = row.checked() != null;
            int inset = row.select() != null && !isSwitch ? 2 * pad : pad;
            int reserve = isSwitch ? toggle.preferredWidth(font()) + 2 * pad : 0;
            if (row.select() != null && !isSwitch) {
                PhoneShapes.fillRoundedRect(graphics, x + pad, y + top + 2, w - 2 * pad, rowHeight() - 4,
                        pad, colors().accentSoft());
            }
            var lines = font().split(Component.literal(row.text()),
                    Math.max(1, (int) ((w - 2 * inset - reserve) / scale)));
            var pose = graphics.pose();
            pose.pushPose();
            pose.translate(x + inset, y + top + Math.max(0, (rowHeight() - lines.size() * font().lineHeight * scale) / 2), 0);
            pose.scale(scale, scale, 1);
            int color = isSwitch && row.select() == null ? colors().textMuted() : colors().textPrimary();
            for (int line = 0; line < lines.size(); line++) {
                graphics.drawString(font(), lines.get(line), 0, line * font().lineHeight, color, false);
            }
            pose.popPose();
            if (isSwitch) {
                placeSwitch(row, top);
                toggle.render(graphics, x, y);
            }
            top += rowHeight();
        }
    }

    private void placeSwitch(Row row, int top) {
        int pad = PhoneText.px(6);
        int w = toggle.preferredWidth(font());
        int h = toggle.preferredHeight(font());
        toggle.setEnabled(row.select() != null);
        toggle.colors(toggle.enabled() ? colors().accent() : colors().textMuted(), colors().neutralBg());
        toggle.setValue(row.checked()).onChange(ignored -> row.select().run());
        toggle.bounds(width() - w - 2 * pad, top + (rowHeight() - h) / 2, w, h);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || y < 0 || y >= contentViewHeight()) {
            return false;
        }
        if (group != null || ChatPage.modern()) {
            var layout = group != null ? sponsorLayout() : personalLayout();
            for (var row : layout.rows()) {
                if (row.widget() != null && row.action() != null && row.widget().hit(x, y)) {
                    row.action().run();
                    PhoneOverlay.requestRedraw();
                    return true;
                }
                if (row.widget() == null && row.action() != null && row.hit(x, y)) {
                    row.action().run();
                    PhoneOverlay.requestRedraw();
                    return true;
                }
            }
            return false;
        }
        int index = logicalY(y) / rowHeight();
        var rows = rows();
        if (index < 0 || index >= rows.size() || rows.get(index).select() == null) return false;
        Row row = rows.get(index);
        int top = scrollY(index * rowHeight());
        if (row.checked() != null) {
            placeSwitch(row, top);
            return toggle.mousePressed(x, y, button);
        }
        int pad = PhoneText.px(6);
        if (!hit(pad, top + 2, width() - 2 * pad, rowHeight() - 4, x, y)) return false;
        row.select().run();
        PhoneOverlay.requestRedraw();
        return true;
    }
}
