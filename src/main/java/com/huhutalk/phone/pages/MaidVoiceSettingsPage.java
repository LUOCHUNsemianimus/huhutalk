package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.client.voice.VoiceSettingsClient;
import com.huhutalk.common.voice.VoiceIds;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/**
 * 联系人 → 音色设置：显示当前有效/全局音色，保存该女仆的独立 voice ID、恢复默认
 * 或用当前输入试听。权限由服务端 snapshot 的 canEditMaid 控制，服务端最终再鉴权。
 */
public class MaidVoiceSettingsPage extends VoiceSettingsPageBase {

    private final String maidId;
    private final String maidName;

    private boolean initialized;
    private Layout layout = new Layout();

    private final PhoneTextInput voiceInput = new PhoneTextInput().maxLength(256);
    private final PhoneTextArea instructionInput = new PhoneTextArea()
            .maxLength(500).visibleLines(3);
    private final PhoneTextInput previewText = new PhoneTextInput().maxLength(500);

    public MaidVoiceSettingsPage(String maidId, String maidName) {
        super(maidId);
        this.maidId = maidId;
        this.maidName = maidName == null ? "" : maidName;
    }

    @Override
    protected String snapshotMaidId() {
        return maidId;
    }

    @Override
    public void onOpen() {
        initialized = false;
        voiceInput.value("");
        instructionInput.value("");
        previewText.value(PhoneText.tr("gui.huhutalk.voice_settings.preview.sample"));
        styleInput(voiceInput, "gui.huhutalk.voice_settings.placeholder.maid_voice");
        instructionInput.placeholder(PhoneText.tr(
                "gui.huhutalk.voice_settings.placeholder.maid_instruction"));
        styleInput(previewText, "gui.huhutalk.voice_settings.placeholder.preview_tags");
        super.onOpen();
    }

    @Override
    protected void onSnapshotLoaded() {
        if (snapshot != null && !initialized) {
            voiceInput.value(snapshot.maidVoiceId());
            instructionInput.value(snapshot.maidInstruction());
            initialized = true;
        }
    }

    @Override
    protected String title() {
        return PhoneText.tr("gui.huhutalk.voice_settings.maid.title", maidName);
    }

    @Override
    protected int pageBackground() {
        return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList();
    }

    @Override
    protected int topBarBackground() {
        return BRAND_TOPBAR_BG;
    }

    private static final class Layout {
        int summaryTop;
        int summaryH;
        int summaryTitleY;
        int effectiveY;
        int effectiveModelLabelY;
        int effectiveModelY;
        int globalY;
        int effectiveInstructionY;
        int globalInstructionY;
        int modelHintY;
        int modelHint2Y;
        int permissionY = -1;
        int voiceLabelY;
        int voiceY;
        int instructionLabelY;
        int instructionY;
        int instructionH;
        int instructionHelpY;
        int previewLabelY;
        int previewY;
        int saveY;
        int restoreY;
        int playY;
        int totalH;
    }

    private Layout layout() {
        Font font = font();
        int lineH = PhoneText.height(font, PhoneText.scale(1.0f));
        int w = width();
        int cardX = PhoneText.px(OUTER);
        int cardW = w - PhoneText.px(OUTER) * 2;
        int innerX = cardX + PhoneText.px(INNER);
        int innerW = cardW - PhoneText.px(INNER) * 2;
        Layout L = new Layout();
        int y = PhoneText.px(10);
        L.summaryTop = y;
        L.summaryTitleY = y + PhoneText.px(9);
        y = L.summaryTitleY + lineH + PhoneText.px(4);
        L.effectiveY = y;
        y += lineH + PhoneText.px(2);
        L.effectiveModelLabelY = y;
        y += lineH + PhoneText.px(2);
        L.effectiveModelY = y;
        y += lineH + PhoneText.px(2);
        L.globalY = y;
        y += lineH + PhoneText.px(2);
        L.effectiveInstructionY = y;
        y += lineH + PhoneText.px(2);
        L.globalInstructionY = y;
        y += lineH + PhoneText.px(2);
        L.modelHintY = y;
        y += lineH + PhoneText.px(2);
        L.modelHint2Y = y;
        y += lineH + PhoneText.px(2);
        if (!canEditMaid()) {
            L.permissionY = y;
            y += lineH + PhoneText.px(2);
        }
        L.summaryH = y + PhoneText.px(9) - L.summaryTop;
        y = ChatPage.modern() ? L.summaryTop + L.summaryH + PhoneText.px(18) : y + PhoneText.px(GAP);

        L.voiceLabelY = y;
        y += PhoneText.px(LABEL_H);
        L.voiceY = y;
        voiceInput.bounds(innerX, scrollY(y), innerW, PhoneText.px(BOX_H));
        y += PhoneText.px(BOX_H) + PhoneText.px(GAP);
        L.instructionLabelY = y;
        y += PhoneText.px(LABEL_H);
        L.instructionY = y;
        L.instructionH = instructionInput.preferredHeight(font);
        instructionInput.bounds(innerX, scrollY(y), innerW, L.instructionH);
        y += L.instructionH + PhoneText.px(2);
        L.instructionHelpY = y;
        y += lineH + PhoneText.px(GAP);
        L.previewLabelY = y;
        y += PhoneText.px(LABEL_H);
        L.previewY = y;
        previewText.bounds(innerX, scrollY(y), innerW, PhoneText.px(BOX_H));
        y += PhoneText.px(BOX_H) + PhoneText.px(8);
        L.saveY = y;
        y += PhoneText.px(BTN_H) + PhoneText.px(GAP);
        L.restoreY = y;
        y += PhoneText.px(BTN_H) + PhoneText.px(GAP);
        L.playY = y;
        y += PhoneText.px(BTN_H) + PhoneText.px(10);
        L.totalH = y;
        return L;
    }

    @Override
    protected int contentHeight() {
        layout = layout();
        return layout.totalH + (ChatPage.modern() ? PhoneText.px(10) : 0);
    }

    private boolean canEditMaid() {
        return snapshot != null && snapshot.canEditMaid();
    }

    @Override
    protected void renderContent(GuiGraphics g, int originX, int originY, int w, int h,
                                 float partialTick) {
        Layout L = layout();
        layout = L;
        Font font = font();
        ColorScheme c = colors();
        float ts = PhoneText.scale(1.0f);
        int cardX = originX + PhoneText.px(OUTER);
        int cardW = w - PhoneText.px(OUTER) * 2;
        int innerX = cardX + PhoneText.px(INNER);
        int innerW = cardW - PhoneText.px(INNER) * 2;

        voiceCard(g, cardX, originY + scrollY(L.summaryTop), cardW, L.summaryH);
        if (ChatPage.modern()) {
            int top = L.voiceLabelY - PhoneText.px(9);
            voiceCard(g, cardX, originY + scrollY(top), cardW, L.totalH - top);
        }
        PhoneText.draw(g, font, PhoneText.tr("gui.huhutalk.voice_settings.maid.summary"),
                innerX, originY + scrollY(L.summaryTitleY), ChatPage.modern() ? ModernInbox.rose() : c.textPrimary(), ts);
        String effective = snapshot == null ? "…"
                : PhoneText.tr("gui.huhutalk.voice_settings.maid.effective",
                snapshot.effectiveVoiceId());
        drawWrapped(g, effective, innerX, originY + scrollY(L.effectiveY), innerW,
                c.textSecondary(), PhoneText.scale(0.82f));
        String effectiveModelLabel = PhoneText.tr(
                "gui.huhutalk.voice_settings.maid.effective_model_label");
        drawWrapped(g, effectiveModelLabel, innerX,
                originY + scrollY(L.effectiveModelLabelY), innerW,
                c.textMuted(), PhoneText.scale(0.68f));
        String effectiveModel = snapshot == null ? "…"
                : PhoneText.tr("gui.huhutalk.voice_settings.maid.effective_model",
                VoiceIds.modelForVoice(snapshot.effectiveVoiceId()));
        drawWrapped(g, effectiveModel, innerX,
                originY + scrollY(L.effectiveModelY), innerW,
                c.textSecondary(), PhoneText.scale(0.68f));
        String global = snapshot == null ? ""
                : PhoneText.tr("gui.huhutalk.voice_settings.maid.global",
                snapshot.defaultVoiceId());
        drawWrapped(g, global, innerX, originY + scrollY(L.globalY), innerW,
                c.textMuted(), PhoneText.scale(0.78f));
        String effectiveInstruction = snapshot == null ? "…"
                : PhoneText.tr("gui.huhutalk.voice_settings.maid.effective_instruction",
                instructionDisplay(snapshot.effectiveInstruction()));
        drawWrapped(g, effectiveInstruction, innerX,
                originY + scrollY(L.effectiveInstructionY), innerW,
                c.textSecondary(), PhoneText.scale(0.82f));
        String globalInstruction = snapshot == null ? ""
                : PhoneText.tr("gui.huhutalk.voice_settings.maid.global_instruction",
                instructionDisplay(snapshot.defaultInstruction()));
        drawWrapped(g, globalInstruction, innerX,
                originY + scrollY(L.globalInstructionY), innerW,
                c.textMuted(), PhoneText.scale(0.78f));
        drawWrapped(g, PhoneText.tr("gui.huhutalk.voice_settings.maid.model_hint.1"),
                innerX, originY + scrollY(L.modelHintY), innerW,
                c.textMuted(), PhoneText.scale(0.68f));
        drawWrapped(g, PhoneText.tr("gui.huhutalk.voice_settings.maid.model_hint.2"),
                innerX, originY + scrollY(L.modelHint2Y), innerW,
                c.textMuted(), PhoneText.scale(0.68f));
        if (L.permissionY >= 0) {
            drawWrapped(g, PhoneText.tr("gui.huhutalk.voice_settings.permission.owner_required"),
                    innerX, originY + scrollY(L.permissionY), innerW, c.dangerBg(),
                    PhoneText.scale(0.78f));
        }

        drawLabel(g, innerX, originY + scrollY(L.voiceLabelY),
                "gui.huhutalk.voice_settings.maid.voice_label", c.textSecondary());
        drawLabel(g, innerX, originY + scrollY(L.instructionLabelY),
                "gui.huhutalk.voice_settings.maid.instruction_label", c.textSecondary());
        drawWrapped(g, PhoneText.tr("gui.huhutalk.voice_settings.instruction.maid_help"),
                innerX, originY + scrollY(L.instructionHelpY), innerW,
                c.textMuted(), PhoneText.scale(0.72f));
        drawLabel(g, innerX, originY + scrollY(L.previewLabelY),
                "gui.huhutalk.voice_settings.field.preview_text", c.textSecondary());
        drawButton(g, innerX, originY + scrollY(L.saveY), innerW, PhoneText.px(BTN_H),
                PhoneText.tr("gui.huhutalk.voice_settings.button.save"),
                canEditMaid() && !busy, true);
        drawButton(g, innerX, originY + scrollY(L.restoreY), innerW, PhoneText.px(BTN_H),
                PhoneText.tr("gui.huhutalk.voice_settings.button.restore_default"),
                canEditMaid() && !busy, false);
        drawButton(g, innerX, originY + scrollY(L.playY), innerW, PhoneText.px(BTN_H),
                PhoneText.tr("gui.huhutalk.voice_settings.button.preview"),
                !busy, false);

        voiceInput.render(g, originX, originY);
        instructionInput.render(g, originX, originY);
        previewText.render(g, originX, originY);
        renderStatus(g, originX, originY, w);
    }

    private static String instructionDisplay(String instruction) {
        return instruction == null || instruction.isBlank()
                ? PhoneText.tr("gui.huhutalk.voice_settings.maid.instruction_empty")
                : instruction;
    }

    @Override
    protected boolean onContentClick(double localX, double localY, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return false;
        }
        if (dispatchText(voiceInput, localX, localY, button, action)
                || dispatchText(instructionInput, localX, localY, button, action)
                || dispatchText(previewText, localX, localY, button, action)) {
            return true;
        }
        if (action != GLFW.GLFW_PRESS) {
            return false;
        }
        Layout L = layout();
        double logical = logicalY(localY);
        int innerX = PhoneText.px(OUTER) + PhoneText.px(INNER);
        int innerW = width() - PhoneText.px(OUTER) * 2 - PhoneText.px(INNER) * 2;
        if (canEditMaid() && !busy && hitButton(innerX, L.saveY, innerW,
                PhoneText.px(BTN_H), localX, logical, button, action)) {
            saveVoice();
            return true;
        }
        if (canEditMaid() && !busy && hitButton(innerX, L.restoreY, innerW,
                PhoneText.px(BTN_H), localX, logical, button, action)) {
            restoreDefault();
            return true;
        }
        if (!busy && hitButton(innerX, L.playY, innerW, PhoneText.px(BTN_H),
                localX, logical, button, action)) {
            previewVoice();
            return true;
        }
        return false;
    }

    private void saveVoice() {
        run("gui.huhutalk.voice_settings.status.saving",
                VoiceSettingsClient.setMaidVoice(maidId, voiceInput.value().trim(),
                        instructionInput.value().trim()),
                reply -> {
                    if (reply.snapshot() == null) {
                        fail(reply.error());
                        return;
                    }
                    snapshot = reply.snapshot();
                    onSnapshotLoaded();
                    voiceInput.value(snapshot.maidVoiceId());
                    instructionInput.value(snapshot.maidInstruction());
                    setStatus("gui.huhutalk.voice_settings.status.saved", false);
                });
    }

    private void restoreDefault() {
        run("gui.huhutalk.voice_settings.status.saving",
                VoiceSettingsClient.setMaidVoice(maidId, "", ""),
                reply -> {
                    if (reply.snapshot() == null) {
                        fail(reply.error());
                        return;
                    }
                    snapshot = reply.snapshot();
                    onSnapshotLoaded();
                    voiceInput.value("");
                    instructionInput.value("");
                    setStatus("gui.huhutalk.voice_settings.status.maid_restored_all", false);
                });
    }

    private void previewVoice() {
        String voice = voiceInput.value().trim();
        if (voice.isEmpty() && snapshot != null) {
            // 输入框空白时待保存试听采用当前全局默认，不使用可能过期的个人 override。
            voice = snapshot.defaultVoiceId();
        }
        if (voice.isEmpty()) {
            setStatus("gui.huhutalk.voice_settings.status.validation", true);
            return;
        }
        String instruction = instructionInput.value().trim();
        if (instruction.isEmpty() && snapshot != null) {
            // 空白表达表示继承全局默认；试听使用该全局场景。
            instruction = snapshot.defaultInstruction();
        }
        String text = previewText.value().trim();
        if (text.isEmpty()) {
            text = PhoneText.tr("gui.huhutalk.voice_settings.preview.sample");
        }
        requestPreview(maidId, voice, text, instruction);
    }
}
