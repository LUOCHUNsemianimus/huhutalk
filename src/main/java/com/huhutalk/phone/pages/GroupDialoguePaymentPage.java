package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.CredentialStatus;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextSource;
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
    private SecretEditor editor;
    private String notice = "";
    static final long READ_RETRY_DELAY = 150_000_000L;
    private long deadline;
    private long readRetryAt;
    private boolean retryGroupRead;
    private static final int UNLIMITED = -1;
    private Integer pendingLimit;
    private boolean open;

    private record Row(String text, Runnable select) {}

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

    @Override protected String title() { return tr(group == null ? "personal" : "sponsor"); }
    @Override protected boolean showBackButton() { return true; }

    @Override public void onOpen() {
        open = true;
        retryGroupRead = group != null;
        if (deadline == 0) send(Action.READ, 0, 0, null);
    }

    @Override public void onClose() {
        open = false;
        readRetryAt = 0;
        retryGroupRead = false;
        reset();
    }

    private void reset() {
        GroupDialoguePaymentClient.cancel(receiver);
        deadline = 0;
        state = null;
        pendingLimit = null;
        secret.value("");
        limit.value("");
        if (editor != null && Minecraft.getInstance().screen == editor) {
            Minecraft.getInstance().setScreen(null);
        }
    }

    private void send(Action action, long version, int cap, String value) {
        if (!open || deadline != 0) return;
        if (!GroupDialoguePaymentClient.available(connection)) {
            notice = tr("unavailable");
            return;
        }
        if (!GroupDialoguePaymentClient.secure(connection)) {
            notice = tr("untrusted");
            return;
        }
        if (action != Action.READ) retryGroupRead = false;
        var request = new Request(UUID.randomUUID(), state == null ? null : state.token(),
                GroupDialoguePaymentClient.nextOperation(), group, action, version, cap, value);
        if (GroupDialoguePaymentClient.send(connection, request, state == null || state.llm() == null ? 0 : state.llm().version(), receiver)) {
            deadline = System.nanoTime() + 8_000_000_000L;
            notice = tr("loading");
        } else notice = tr("unavailable");
    }

    private void receive(Receipt receipt) {
        deadline = 0;
        pendingLimit = null;
        secret.value("");
        state = receipt.result() == Result.OK ? receipt : null;
        notice = receipt.result() == Result.OK ? "" : resultText(receipt.result());
        if (retryGroupRead && receipt.result() == Result.SLOW_DOWN) {
            readRetryAt = System.nanoTime() + READ_RETRY_DELAY;
        }
        retryGroupRead = false;
    }

    void tickReadRetry() {
        if (readRetryAt == 0 || System.nanoTime() - readRetryAt < 0) return;
        readRetryAt = 0;
        send(Action.READ, 0, 0, null);
    }

    static String resultText(Result result) {
        return tr(result.name().toLowerCase(Locale.ROOT));
    }

    private List<Row> rows() {
        var rows = new ArrayList<Row>();
        if (connection != Minecraft.getInstance().getConnection() || !GroupDialoguePaymentClient.secure(connection)) {
            reset();
            rows.add(new Row(tr("untrusted"), null));
            return rows;
        }
        if (deadline != 0 && System.nanoTime() - deadline >= 0) {
            reset();
            notice = tr("unavailable");
        }
        if (!notice.isEmpty()) rows.add(new Row(notice, null));
        if (deadline != 0) return rows;
        if (state != null) {
            if (group == null) {
                addTextSource(rows, "text_personal", state.textSource());
                addCredential(rows, "llm", state.llm(), Action.SET_LLM, Action.CLEAR_LLM);
                addCredential(rows, "tts", state.tts(), Action.SET_TTS, Action.CLEAR_TTS);
                var recognition = state.recognition();
                if (recognition != null) {
                    rows.add(new Row(tr(recognition.enabled() ? "stt_on" : "stt_off"), null));
                    if (recognition.destination() != null) {
                        rows.add(new Row(tr("stt_cost", recognition.destination()), null));
                    }
                    if (recognition.enabled()) {
                        rows.add(new Row(tr("stt_disable"), () -> send(Action.DISABLE_RECOGNITION,
                                recognition.version(), 0, null)));
                    } else if (recognition.mayEnable()) {
                        rows.add(new Row(tr("stt_enable"), () -> send(Action.ENABLE_RECOGNITION,
                                recognition.version(), 0, null)));
                    }
                }
            } else {
                var sponsor = state.sponsor();
                boolean budget = GroupDialoguePaymentClient.budgetAvailable(connection);
                addTextSource(rows, "text_sponsor", sponsor.textSource());
                rows.add(new Row(tr(sponsor.paused() ? "paused" : sponsor.enabled() ? "enabled" : "disabled"), null));
                if (sponsor.enabled() || sponsor.paused() || sponsor.unlimited() || sponsor.dailyLimit() > 0)
                    rows.add(new Row(tr("budget", sponsor.unlimited() ? tr("unlimited") : sponsor.dailyLimit()), null));
                if (budget) {
                    rows.add(new Row(tr("confirmed", sponsor.confirmed()), null));
                    rows.add(new Row(tr("unknown", sponsor.unknown()), null));
                    rows.add(new Row(tr("reserved", sponsor.reserved()), null));
                    rows.add(new Row(tr("other_limits"), null));
                } else if (sponsor.dailyLimit() > 0) {
                    rows.add(new Row(tr("used", sponsor.used(), sponsor.dailyLimit()), null));
                }
                if (sponsor.own() && (sponsor.enabled() || sponsor.paused())) rows.add(new Row(tr("own"), null));
                rows.add(new Row(tr(sponsor.mayEnable() ? "can_enable" : "cannot_enable"), null));
                if (sponsor.mayEnable()) {
                    rows.add(new Row(tr("enter_limit"), limit::startEditing));
                    if (budget) rows.add(new Row(tr("select_unlimited"), () -> {
                        pendingLimit = UNLIMITED;
                        notice = "";
                    }));
                    if (pendingLimit != null) {
                        rows.add(new Row(tr("confirm_payer"), null));
                        rows.add(new Row(tr("confirm", pendingLimit == UNLIMITED ? tr("unlimited") : pendingLimit),
                                () -> send(Action.ENABLE, sponsor.version(), pendingLimit, null)));
                    }
                }
                if (sponsor.mayDisable()) rows.add(new Row(tr(budget ? "pause" : "disable"),
                        () -> send(Action.DISABLE, sponsor.version(), 0, null)));
                if (sponsor.mayResume()) rows.add(new Row(tr("resume"),
                        () -> send(Action.RESUME, sponsor.version(), 0, null)));
            }
        }
        rows.add(new Row(tr("refresh"), () -> send(Action.READ, 0, 0, null)));
        return rows;
    }

    private void addTextSource(List<Row> rows, String scope,
                               TextSource source) {
        if (source == null) return;
        rows.add(new Row(tr(scope), null));
        rows.add(new Row(textSourceState(source), null));
        if (source.model() != null) rows.add(new Row(textSourceModel(source), null));
    }

    static String textSourceState(TextSource source) {
        return Component.translatable(
                "huhutalk.group.dialogue.source." + source.state().name().toLowerCase(Locale.ROOT)).getString();
    }

    static String textSourceModel(TextSource source) {
        return tr("text_model", source.provider(), source.model());
    }

    private void addCredential(List<Row> rows, String slot, CredentialStatus status, Action save, Action clear) {
        rows.add(new Row(tr(slot, status.present() ? status.provider() : tr("unset")), null));
        rows.add(new Row(tr(slot + "_save"), () -> editSecret(save, status.version())));
        if (status.present()) rows.add(new Row(tr(slot + "_clear"),
                () -> send(clear, status.version(), 0, null)));
    }

    private void editSecret(Action action, long version) {
        secret.value("").onCommit(value -> {
            secret.value("");
            if (value.isEmpty()) notice = tr("invalid");
            else send(action, version, 0, value);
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

    @Override protected int contentHeight() { return rows().size() * rowHeight(); }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        int top = scrollY(0);
        int pad = PhoneText.px(6);
        for (Row row : rows()) {
            float scale = PhoneText.scale(.8f);
            var lines = font().split(Component.literal(row.text()), Math.max(1, (int) ((w - 2 * pad) / scale)));
            var pose = graphics.pose();
            pose.pushPose();
            pose.translate(x + pad, y + top + Math.max(0, (rowHeight() - lines.size() * font().lineHeight * scale) / 2), 0);
            pose.scale(scale, scale, 1);
            int color = row.select() != null ? colors().accent() : colors().textPrimary();
            for (int line = 0; line < lines.size(); line++) {
                graphics.drawString(font(), lines.get(line), 0, line * font().lineHeight, color, false);
            }
            pose.popPose();
            top += rowHeight();
        }
        if (secret.focused() || limit.focused()) {
            var field = secret.focused() ? secret : limit;
            int height = field.preferredHeight(font());
            field.bounds(pad, h - height, w - 2 * pad, height);
            field.render(graphics, x, y);
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        int index = logicalY(y) / rowHeight();
        var rows = rows();
        if (index < 0 || index >= rows.size() || rows.get(index).select() == null) return false;
        rows.get(index).select().run();
        return true;
    }
}
