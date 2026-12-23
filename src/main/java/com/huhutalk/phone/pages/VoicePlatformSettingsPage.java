package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.client.voice.VoiceSettingsClient;
import com.huhutalk.common.voice.VoiceCloneSample;
import com.huhutalk.common.voice.VoiceIds;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import com.huhutalk.core.voice.VoiceException;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * 设置 App → AI → 语音平台：平台凭据/默认音色/设计/克隆/最近创建音色。
 *
 * <p>打开只取一次服务端安全 snapshot；普通展开、返回、复制、试听（显式点击）都不会
 * 触发收费的创建请求。创建云请求只由按钮显式触发，坏预览不会把已成功创建的 ID
 * 当成失败诱导重试。</p>
 */
public class VoicePlatformSettingsPage extends VoiceSettingsPageBase {

    private static final int HEADER_H = 28;
    private static final int TOGGLE_H = 22;
    private static final int LIB_BTN_H = 20;
    private static final String SAMPLE_TEXT = "gui.huhutalk.voice_settings.preview.sample";

    private boolean initialized;
    private boolean designOpen;
    private boolean cloneOpen;
    private boolean libraryOpen;
    private boolean cloneLocal;
    private VoiceSettingsProtocol.CredentialMode mode =
            VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN;

    private String lastCreatedId = "";
    private String lastCreatedKind = "";
    private byte[] lastCreatedPreview = new byte[0];
    private String creatingKind = "";

    private final PhoneTextInput workspaceInput = new PhoneTextInput().maxLength(64);
    private final PhoneTextInput defaultVoiceInput = new PhoneTextInput().maxLength(256);
    private final PhoneTextArea defaultInstructionInput = new PhoneTextArea()
            .maxLength(500).visibleLines(3);
    private final PhoneTextInput previewTextInput = new PhoneTextInput().maxLength(500);
    private final PhoneTextInput keyInput = new PhoneTextInput().masked(true).maxLength(4096);
    private final PhoneTextInput designPrefix = new PhoneTextInput().maxLength(10);
    private final PhoneTextInput designPreviewText = new PhoneTextInput().maxLength(200);
    private final PhoneTextArea designPrompt = new PhoneTextArea().maxLength(500).visibleLines(4);
    private final PhoneTextInput clonePrefix = new PhoneTextInput().maxLength(10);
    private final PhoneTextInput cloneUrl = new PhoneTextInput().maxLength(2048);
    private final PhoneTextInput clonePath = new PhoneTextInput().maxLength(4096);

    private Layout layout = new Layout();

    public VoicePlatformSettingsPage() {
        super("voice-settings");
    }

    @Override
    public void onOpen() {
        initialized = false;
        modelGuide = false;
        designOpen = false;
        cloneOpen = false;
        libraryOpen = false;
        cloneLocal = false;
        lastCreatedId = "";
        lastCreatedKind = "";
        lastCreatedPreview = new byte[0];
        creatingKind = "";
        keyInput.value("");
        workspaceInput.value("");
        defaultVoiceInput.value("");
        defaultInstructionInput.value("");
        previewTextInput.value(PhoneText.tr(SAMPLE_TEXT));
        designPrefix.value("");
        designPrompt.value("");
        designPreviewText.value("");
        clonePrefix.value("");
        cloneUrl.value("");
        clonePath.value("");
        styleInputs();
        super.onOpen();
    }

    @Override
    protected void onSnapshotLoaded() {
        if (snapshot == null) {
            return;
        }
        mode = snapshot.credentialMode();
        if (!initialized) {
            workspaceInput.value(snapshot.workspaceId());
            defaultVoiceInput.value(snapshot.defaultVoiceId());
            defaultInstructionInput.value(snapshot.defaultInstruction());
            initialized = true;
        }
    }

    /**
     * 本页展示的“有效默认音色”：已保存的全局默认，空白时回落平台出厂音色。
     * 不读取输入框的未保存草稿，避免模型展示与已保存通道不一致。
     */
    private String effectiveDefaultVoiceId() {
        if (snapshot != null && !snapshot.defaultVoiceId().isEmpty()) {
            return snapshot.defaultVoiceId();
        }
        return VoiceIds.DEFAULT_VOICE;
    }

    @Override
    public void onClose() {
        keyInput.value("");
        lastCreatedPreview = new byte[0];
        lastCreatedId = "";
        super.onClose();
    }

    @Override
    protected String title() {
        return PhoneText.tr("gui.huhutalk.voice_settings.title");
    }

    @Override
    protected int pageBackground() {
        return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList();
    }

    @Override
    protected int topBarBackground() {
        return BRAND_TOPBAR_BG;
    }

    private void styleInputs() {
        styleInput(workspaceInput, "gui.huhutalk.voice_settings.placeholder.workspace");
        styleInput(defaultVoiceInput, "gui.huhutalk.voice_settings.placeholder.default_voice");
        defaultInstructionInput.placeholder(PhoneText.tr(
                "gui.huhutalk.voice_settings.placeholder.default_instruction"));
        styleInput(previewTextInput, "gui.huhutalk.voice_settings.placeholder.preview_tags");
        styleInput(keyInput, "gui.huhutalk.voice_settings.placeholder.key");
        styleInput(designPrefix, "gui.huhutalk.voice_settings.placeholder.prefix");
        styleInput(designPreviewText, "gui.huhutalk.voice_settings.placeholder.preview_text");
        designPrompt.placeholder(PhoneText.tr("gui.huhutalk.voice_settings.placeholder.prompt"));
        styleInput(clonePrefix, "gui.huhutalk.voice_settings.placeholder.prefix");
        styleInput(cloneUrl, "gui.huhutalk.voice_settings.placeholder.clone_url");
        styleInput(clonePath, "gui.huhutalk.voice_settings.placeholder.clone_path");
    }

    // ==================== 布局 ====================

    private static final class EntryRow {
        int top;
        int height;
        int buttonsY;
        VoiceSettingsProtocol.Entry entry;
    }

    private boolean modelGuide;

    private static final class Layout {
        int soundTop;
        int guideY;
        int platformTop;
        int platformH;
        int platformTitleY;
        int modelLabelY;
        int modelValueY;
        int modelHelpY;
        int workspaceLabelY;
        int workspaceY;
        int modeLabelY;
        int modeRowY;
        int defaultLabelY;
        int defaultY;
        int defaultInstructionLabelY;
        int defaultInstructionY;
        int defaultInstructionH;
        int instructionHelpY;
        int previewTextLabelY;
        int previewTextY;
        int previewHelpY;
        int previewButtonY;
        int keyLabelY;
        int keyY;
        int keyHintY = -1;
        int clearKeyY;
        int saveY;
        int permissionY = -1;

        int designHeaderY;
        int designBottom;
        int designPrefixLabelY;
        int designPrefixY;
        int designPromptLabelY;
        int designPromptY;
        int designPromptH;
        int designPreviewLabelY;
        int designPreviewY;
        int designCreatedY = -1;
        int designCopyY = -1;
        int designCreateY;
        int designPlayY;

        int cloneHeaderY;
        int cloneBottom;
        int cloneModeRowY;
        int clonePrefixLabelY;
        int clonePrefixY;
        int cloneSourceLabelY;
        int cloneSourceY;
        int cloneHelpY;
        int cloneHelpH;
        int cloneSubmitY;

        int libraryHeaderY;
        int libraryBottom;
        int libraryEmptyY;
        List<EntryRow> entries = new ArrayList<>();
        int totalH;
    }

    private int placeKey(Layout L, int y, int lineH, int innerX, int innerW) {
        L.keyLabelY = y;
        y += PhoneText.px(LABEL_H);
        L.keyY = y;
        keyInput.bounds(innerX, scrollY(y), innerW, PhoneText.px(BOX_H));
        y += PhoneText.px(BOX_H) + PhoneText.px(3);
        if (mode == VoiceSettingsProtocol.CredentialMode.INDEPENDENT) {
            L.keyHintY = y;
            y += lineH + PhoneText.px(2);
        }
        L.clearKeyY = y;
        y += PhoneText.px(TOGGLE_H) + PhoneText.px(GAP);
        return y;
    }

    private int placeWorkspace(Layout L, int y, int innerX, int innerW) {
        L.workspaceLabelY = y;
        y += PhoneText.px(LABEL_H);
        L.workspaceY = y;
        workspaceInput.bounds(innerX, scrollY(y), innerW, PhoneText.px(BOX_H));
        y += PhoneText.px(BOX_H) + PhoneText.px(GAP);
        return y;
    }

    private Layout layout() {
        Font font = font();
        float ts = PhoneText.scale(1.0f);
        int lineH = PhoneText.height(font, ts);
        int w = width();
        int cardX = PhoneText.px(OUTER);
        int cardW = w - PhoneText.px(OUTER) * 2;
        int innerX = cardX + PhoneText.px(INNER);
        int innerW = cardW - PhoneText.px(INNER) * 2;
        Layout L = new Layout();

        int y = PhoneText.px(10);
        L.platformTop = y;
        L.platformTitleY = y + PhoneText.px(10);
        y = L.platformTitleY + lineH + PhoneText.px(4);
        boolean modern = ChatPage.modern();
        if (!modern) {
            L.modelLabelY = y;
            y += PhoneText.px(LABEL_H);
            L.modelValueY = y;
            y += lineH + PhoneText.px(2);
            L.modelHelpY = y;
            y += lineH * 10 + PhoneText.px(GAP);
            y = placeWorkspace(L, y, innerX, innerW);
        }
        L.modeLabelY = y;
        y += PhoneText.px(LABEL_H);
        L.modeRowY = y;
        y += PhoneText.px(TOGGLE_H) + PhoneText.px(GAP);
        if (modern) {
            y = placeKey(L, y, lineH, innerX, innerW);
            y = placeWorkspace(L, y, innerX, innerW);
            L.soundTop = y + PhoneText.px(12);
            y = L.soundTop + PhoneText.px(10);
        }
        L.defaultLabelY = y;
        y += PhoneText.px(LABEL_H);
        L.defaultY = y;
        defaultVoiceInput.bounds(innerX, scrollY(y), innerW, PhoneText.px(BOX_H));
        y += PhoneText.px(BOX_H) + PhoneText.px(GAP);
        if (modern) {
            L.modelLabelY = y;
            L.modelValueY = y + PhoneText.px(LABEL_H);
            L.guideY = L.modelValueY + lineH + PhoneText.px(3);
            L.modelHelpY = L.guideY + PhoneText.px(TOGGLE_H + 4);
            y = L.modelHelpY + (modelGuide ? 10 * lineH : 0) + PhoneText.px(4);
        }
        L.defaultInstructionLabelY = y;
        y += PhoneText.px(LABEL_H);
        L.defaultInstructionY = y;
        L.defaultInstructionH = defaultInstructionInput.preferredHeight(font);
        defaultInstructionInput.bounds(innerX, scrollY(y), innerW, L.defaultInstructionH);
        y += L.defaultInstructionH + PhoneText.px(2);
        L.instructionHelpY = y;
        y += lineH * 2 + PhoneText.px(4);
        L.previewTextLabelY = y;
        y += PhoneText.px(LABEL_H);
        L.previewTextY = y;
        previewTextInput.bounds(innerX, scrollY(y), innerW, PhoneText.px(BOX_H));
        y += PhoneText.px(BOX_H) + PhoneText.px(2);
        L.previewHelpY = y;
        y += lineH + PhoneText.px(4);
        L.previewButtonY = y;
        y += PhoneText.px(BTN_H) + PhoneText.px(GAP);
        if (!modern) y = placeKey(L, y, lineH, innerX, innerW);
        L.saveY = y;
        y += PhoneText.px(BTN_H) + PhoneText.px(8);
        if (!canEditPlatform()) {
            L.permissionY = y;
            y += lineH + PhoneText.px(4);
        }
        L.platformH = y - L.platformTop;
        y += PhoneText.px(GAP);

        // 设计折叠区
        L.designHeaderY = y;
        y += PhoneText.px(HEADER_H) + PhoneText.px(2);
        if (designOpen) {
            L.designPrefixLabelY = y;
            y += PhoneText.px(LABEL_H);
            L.designPrefixY = y;
            designPrefix.bounds(innerX, scrollY(y), innerW, PhoneText.px(BOX_H));
            y += PhoneText.px(BOX_H) + PhoneText.px(GAP);
            L.designPromptLabelY = y;
            y += PhoneText.px(LABEL_H);
            L.designPromptY = y;
            L.designPromptH = designPrompt.preferredHeight(font);
            designPrompt.bounds(innerX, scrollY(y), innerW, L.designPromptH);
            y += L.designPromptH + PhoneText.px(GAP);
            L.designPreviewLabelY = y;
            y += PhoneText.px(LABEL_H);
            L.designPreviewY = y;
            designPreviewText.bounds(innerX, scrollY(y), innerW, PhoneText.px(BOX_H));
            y += PhoneText.px(BOX_H) + PhoneText.px(GAP);
            if (!lastCreatedId.isEmpty()) {
                L.designCreatedY = y;
                y += lineH + PhoneText.px(3);
                L.designCopyY = y;
                y += PhoneText.px(BTN_H) + PhoneText.px(4);
            }
            L.designCreateY = y;
            y += PhoneText.px(BTN_H) + PhoneText.px(4);
            L.designPlayY = lastCreatedPreview.length > 0 ? y : -1;
            if (L.designPlayY >= 0) {
                y += PhoneText.px(BTN_H) + PhoneText.px(4);
            }
            y += PhoneText.px(8);
        } else {
            zero(designPrefix);
            zero(designPrompt);
            zero(designPreviewText);
        }
        L.designBottom = y;
        y += PhoneText.px(GAP);

        // 克隆折叠区
        L.cloneHeaderY = y;
        y += PhoneText.px(HEADER_H) + PhoneText.px(2);
        if (cloneOpen) {
            L.cloneModeRowY = y;
            y += PhoneText.px(TOGGLE_H) + PhoneText.px(GAP);
            L.clonePrefixLabelY = y;
            y += PhoneText.px(LABEL_H);
            L.clonePrefixY = y;
            clonePrefix.bounds(innerX, scrollY(y), innerW, PhoneText.px(BOX_H));
            y += PhoneText.px(BOX_H) + PhoneText.px(GAP);
            L.cloneSourceLabelY = y;
            y += PhoneText.px(LABEL_H);
            L.cloneSourceY = y;
            if (cloneLocal) {
                clonePath.bounds(innerX, scrollY(y), innerW, PhoneText.px(BOX_H));
                zero(cloneUrl);
            } else {
                cloneUrl.bounds(innerX, scrollY(y), innerW, PhoneText.px(BOX_H));
                zero(clonePath);
            }
            y += PhoneText.px(BOX_H) + PhoneText.px(GAP);
            L.cloneHelpY = y;
            L.cloneHelpH = lineH * 3 + PhoneText.px(4);
            y += L.cloneHelpH + PhoneText.px(4);
            L.cloneSubmitY = y;
            y += PhoneText.px(BTN_H) + PhoneText.px(8);
        } else {
            zero(clonePrefix);
            zero(cloneUrl);
            zero(clonePath);
        }
        L.cloneBottom = y;
        y += PhoneText.px(GAP);

        // 最近创建音色
        L.libraryHeaderY = y;
        y += PhoneText.px(HEADER_H) + PhoneText.px(2);
        if (libraryOpen) {
            if (snapshot == null || snapshot.library().isEmpty()) {
                L.libraryEmptyY = y + PhoneText.px(4);
                y += lineH + PhoneText.px(12);
            } else {
                y += PhoneText.px(4);
                for (VoiceSettingsProtocol.Entry entry : snapshot.library()) {
                    EntryRow row = new EntryRow();
                    row.entry = entry;
                    row.top = y;
                    row.height = PhoneText.px(8) + lineH * 2 + PhoneText.px(4)
                            + PhoneText.px(LIB_BTN_H) + PhoneText.px(8);
                    row.buttonsY = row.top + PhoneText.px(8) + lineH * 2 + PhoneText.px(4);
                    L.entries.add(row);
                    y += row.height + PhoneText.px(4);
                }
            }
            y += PhoneText.px(6);
        }
        L.libraryBottom = y;
        L.totalH = y + PhoneText.px(10);
        return L;
    }

    private static void zero(com.huhutalk.api.phone.ui.PhoneWidget widget) {
        widget.bounds(0, 0, 0, 0);
    }

    @Override
    protected int contentHeight() {
        layout = layout();
        return layout.totalH;
    }

    // ==================== 渲染 ====================

    @Override
    protected void renderContent(GuiGraphics g, int originX, int originY, int w, int h,
                                 float partialTick) {
        styleInputs();
        Layout L = layout();
        layout = L;
        Font font = font();
        ColorScheme c = colors();
        float ts = PhoneText.scale(1.0f);
        int lineH = PhoneText.height(font, ts);
        int cardX = originX + PhoneText.px(OUTER);
        int cardW = w - PhoneText.px(OUTER) * 2;
        int innerX = cardX + PhoneText.px(INNER);
        int innerW = cardW - PhoneText.px(INNER) * 2;

        // 平台配置卡
        if (ChatPage.modern()) {
            voiceCard(g, cardX, originY + scrollY(L.platformTop), cardW,
                    L.soundTop - L.platformTop - PhoneText.px(8));
            voiceCard(g, cardX, originY + scrollY(L.soundTop), cardW, L.platformTop + L.platformH - L.soundTop);
            drawButton(g, innerX, originY + scrollY(L.guideY), innerW, PhoneText.px(TOGGLE_H),
                    PhoneText.tr("gui.huhutalk.voice_settings." + (modelGuide ? "hide_models" : "show_models")), true, false);
        } else voiceCard(g, cardX, originY + scrollY(L.platformTop), cardW, L.platformH);
        PhoneText.draw(g, font, PhoneText.tr("gui.huhutalk.voice_settings.platform.title"),
                innerX, originY + scrollY(L.platformTitleY), ChatPage.modern() ? ModernInbox.rose() : c.textPrimary(),
                PhoneText.scale(1.0f));
        drawLabel(g, innerX, originY + scrollY(L.modelLabelY),
                "gui.huhutalk.voice_settings.platform.model", c.textSecondary());
        drawWrapped(g, VoiceIds.modelForVoice(effectiveDefaultVoiceId()), innerX,
                originY + scrollY(L.modelValueY), innerW, c.textPrimary(),
                PhoneText.scale(0.68f));
        for (int line = 1; line <= 10 && (!ChatPage.modern() || modelGuide); line++) {
            drawWrapped(g, PhoneText.tr(
                            "gui.huhutalk.voice_settings.platform.model.help." + line),
                    innerX, originY + scrollY(L.modelHelpY + (line - 1) * lineH),
                    innerW, c.textMuted(), PhoneText.scale(0.68f));
        }
        drawLabel(g, innerX, originY + scrollY(L.workspaceLabelY),
                "gui.huhutalk.voice_settings.platform.workspace", c.textSecondary());
        drawLabel(g, innerX, originY + scrollY(L.modeLabelY),
                "gui.huhutalk.voice_settings.platform.credentials", c.textSecondary());
        drawModeButtons(g, innerX, originY + scrollY(L.modeRowY), innerW);
        drawLabel(g, innerX, originY + scrollY(L.defaultLabelY),
                "gui.huhutalk.voice_settings.platform.default_voice", c.textSecondary());
        drawLabel(g, innerX, originY + scrollY(L.defaultInstructionLabelY),
                "gui.huhutalk.voice_settings.platform.default_instruction", c.textSecondary());
        drawWrapped(g, PhoneText.tr("gui.huhutalk.voice_settings.instruction.help.1"),
                innerX, originY + scrollY(L.instructionHelpY), innerW, c.textMuted(),
                PhoneText.scale(0.72f));
        drawWrapped(g, PhoneText.tr("gui.huhutalk.voice_settings.instruction.help.2"),
                innerX, originY + scrollY(L.instructionHelpY + lineH), innerW,
                c.textMuted(), PhoneText.scale(0.72f));
        drawLabel(g, innerX, originY + scrollY(L.previewTextLabelY),
                "gui.huhutalk.voice_settings.field.preview_text_tags", c.textSecondary());
        drawWrapped(g, PhoneText.tr("gui.huhutalk.voice_settings.preview.help"),
                innerX, originY + scrollY(L.previewHelpY), innerW, c.textMuted(),
                PhoneText.scale(0.72f));
        drawButton(g, innerX, originY + scrollY(L.previewButtonY), innerW,
                PhoneText.px(BTN_H),
                PhoneText.tr("gui.huhutalk.voice_settings.button.preview"),
                canEditPlatform() && !busy, false);
        String keyState = snapshot != null && snapshot.hasIndependentKey()
                ? PhoneText.tr("gui.huhutalk.voice_settings.key.configured")
                : PhoneText.tr("gui.huhutalk.voice_settings.key.not_configured");
        drawLabel(g, innerX, originY + scrollY(L.keyLabelY),
                "gui.huhutalk.voice_settings.platform.key", c.textSecondary());
        drawWrapped(g, keyState, innerX + innerW / 2, originY + scrollY(L.keyLabelY),
                innerW / 2, c.textMuted(), PhoneText.scale(0.75f));
        if (L.keyHintY >= 0) {
            drawWrapped(g, PhoneText.tr("gui.huhutalk.voice_settings.key.independent_hint"),
                    innerX, originY + scrollY(L.keyHintY), innerW, c.textMuted(),
                    PhoneText.scale(0.72f));
        }
        drawButton(g, innerX, originY + scrollY(L.clearKeyY), innerW, PhoneText.px(TOGGLE_H),
                PhoneText.tr("gui.huhutalk.voice_settings.button.clear_key"),
                canEditPlatform() && !busy, false);
        drawButton(g, innerX, originY + scrollY(L.saveY), innerW, PhoneText.px(BTN_H),
                PhoneText.tr("gui.huhutalk.voice_settings.button.save"),
                canEditPlatform() && !busy, true);
        if (L.permissionY >= 0) {
            drawWrapped(g, PhoneText.tr("gui.huhutalk.voice_settings.permission.admin_required"),
                    innerX, originY + scrollY(L.permissionY), innerW, c.dangerBg(),
                    PhoneText.scale(0.78f));
        }

        // 折叠区
        renderSection(g, font, c, L.designHeaderY,
                "gui.huhutalk.voice_settings.section.design", designOpen,
                L.designBottom, originX, originY, cardX, cardW);
        if (designOpen) {
            innerX = cardX + PhoneText.px(INNER);
            drawLabel(g, innerX, originY + scrollY(L.designPrefixLabelY),
                    "gui.huhutalk.voice_settings.field.prefix", c.textSecondary());
            drawLabel(g, innerX, originY + scrollY(L.designPromptLabelY),
                    "gui.huhutalk.voice_settings.field.prompt", c.textSecondary());
            drawLabel(g, innerX, originY + scrollY(L.designPreviewLabelY),
                    "gui.huhutalk.voice_settings.field.preview_text", c.textSecondary());
            if (L.designCreatedY >= 0) {
                String shown = PhoneText.tr("gui.huhutalk.voice_settings.created.prefix",
                        lastCreatedKind, lastCreatedId);
                drawWrapped(g, shown, innerX,
                        originY + scrollY(L.designCreatedY), innerW, c.textMuted(),
                        PhoneText.scale(0.75f));
            }
            if (L.designCopyY >= 0) {
                drawButton(g, innerX, originY + scrollY(L.designCopyY), innerW,
                        PhoneText.px(BTN_H),
                        PhoneText.tr("gui.huhutalk.voice_settings.button.copy_id"),
                        true, false);
            }
            drawButton(g, innerX, originY + scrollY(L.designCreateY), innerW,
                    PhoneText.px(BTN_H),
                    PhoneText.tr("gui.huhutalk.voice_settings.button.create"),
                    canEditPlatform() && !busy, true);
            if (L.designPlayY >= 0) {
                drawButton(g, innerX, originY + scrollY(L.designPlayY), innerW,
                        PhoneText.px(BTN_H),
                        PhoneText.tr("gui.huhutalk.voice_settings.button.play_created"),
                        !busy, false);
            }
        }

        renderSection(g, font, c, L.cloneHeaderY,
                "gui.huhutalk.voice_settings.section.clone", cloneOpen,
                L.cloneBottom, originX, originY, cardX, cardW);
        if (cloneOpen) {
            innerX = cardX + PhoneText.px(INNER);
            drawCloneModeButtons(g, innerX, originY + scrollY(L.cloneModeRowY), innerW);
            drawLabel(g, innerX, originY + scrollY(L.clonePrefixLabelY),
                    "gui.huhutalk.voice_settings.field.prefix", c.textSecondary());
            drawLabel(g, innerX, originY + scrollY(L.cloneSourceLabelY),
                    cloneLocal
                            ? "gui.huhutalk.voice_settings.field.local_path"
                            : "gui.huhutalk.voice_settings.field.url", c.textSecondary());
            String[] help = cloneLocal
                    ? new String[]{
                    "gui.huhutalk.voice_settings.clone.help_local.1",
                    "gui.huhutalk.voice_settings.clone.help_local.2",
                    "gui.huhutalk.voice_settings.clone.help_local.3"}
                    : new String[]{
                    "gui.huhutalk.voice_settings.clone.help_url.1",
                    "gui.huhutalk.voice_settings.clone.help_url.2"};
            for (int i = 0; i < help.length; i++) {
                drawWrapped(g, PhoneText.tr(help[i]), innerX,
                        originY + scrollY(L.cloneHelpY + i * lineH), innerW,
                        c.textMuted(), PhoneText.scale(0.72f));
            }
            drawButton(g, innerX, originY + scrollY(L.cloneSubmitY), innerW,
                    PhoneText.px(BTN_H),
                    PhoneText.tr("gui.huhutalk.voice_settings.button.clone"),
                    canEditPlatform() && !busy, true);
        }

        renderSection(g, font, c, L.libraryHeaderY,
                "gui.huhutalk.voice_settings.section.library", libraryOpen,
                L.libraryBottom, originX, originY, cardX, cardW);
        if (libraryOpen) {
            innerX = cardX + PhoneText.px(INNER);
            if (L.libraryEmptyY > 0) {
                drawWrapped(g, PhoneText.tr("gui.huhutalk.voice_settings.library.empty"),
                        innerX, originY + scrollY(L.libraryEmptyY), innerW,
                        c.textMuted(), ts);
            }
            for (EntryRow row : L.entries) {
                renderLibraryRow(g, font, c, row, originX, originY, cardX, cardW, innerX, innerW);
            }
        }

        // 控件最后画，保证输入框在卡片之上。
        workspaceInput.render(g, originX, originY);
        defaultVoiceInput.render(g, originX, originY);
        defaultInstructionInput.render(g, originX, originY);
        previewTextInput.render(g, originX, originY);
        keyInput.render(g, originX, originY);
        if (designOpen) {
            designPrefix.render(g, originX, originY);
            designPrompt.render(g, originX, originY);
            designPreviewText.render(g, originX, originY);
        }
        if (cloneOpen) {
            clonePrefix.render(g, originX, originY);
            if (cloneLocal) {
                clonePath.render(g, originX, originY);
            } else {
                cloneUrl.render(g, originX, originY);
            }
        }
        renderStatus(g, originX, originY, w);
    }

    private void renderSection(GuiGraphics g, Font font, ColorScheme c, int headerY,
                               String titleKey, boolean open, int bottomY,
                               int originX, int originY, int cardX, int cardW) {
        int top = originY + scrollY(headerY);
        int height = Math.max(PhoneText.px(HEADER_H), scrollY(bottomY) - scrollY(headerY));
        voiceCard(g, cardX, top, cardW, height);
        if (ChatPage.modern()) {
            int cy = top + PhoneText.px(HEADER_H) / 2;
            ModernInbox.line(g, PhoneText.tr(titleKey), cardX + PhoneText.px(INNER), cy,
                    cardW - PhoneText.px(INNER + 28), .92f, ModernInbox.ink());
            int cx = cardX + cardW - PhoneText.px(15);
            int d = PhoneText.px(4);
            g.fill(cx - d, cy - 1, cx + d, cy + 1, ModernInbox.rose());
            if (!open) g.fill(cx - 1, cy - d, cx + 1, cy + d, ModernInbox.rose());
            return;
        }
        PhoneText.draw(g, font, PhoneText.tr(titleKey), cardX + PhoneText.px(INNER),
                top + (PhoneText.px(HEADER_H) - PhoneText.height(font, PhoneText.scale(1.0f))) / 2f,
                c.textPrimary(), PhoneText.scale(0.92f));
        String arrow = open ? "▲" : "▼";
        PhoneText.draw(g, font, arrow, cardX + cardW - PhoneText.px(20),
                top + (PhoneText.px(HEADER_H) - PhoneText.height(font, PhoneText.scale(0.8f))) / 2f,
                c.textMuted(), PhoneText.scale(0.8f));
    }

    private void drawModeButtons(GuiGraphics g, int x, int y, int w) {
        int gap = PhoneText.px(6);
        int half = (w - gap) / 2;
        boolean independent = mode == VoiceSettingsProtocol.CredentialMode.INDEPENDENT;
        drawButton(g, x, y, half, PhoneText.px(TOGGLE_H),
                PhoneText.tr(ChatPage.modern() ? "gui.huhutalk.voice_settings.independent_short" : "gui.huhutalk.voice_settings.mode.independent"),
                canEditPlatform() && !busy, independent);
        drawButton(g, x + half + gap, y, w - half - gap, PhoneText.px(TOGGLE_H),
                PhoneText.tr(ChatPage.modern() ? "gui.huhutalk.voice_settings.legacy_short" : "gui.huhutalk.voice_settings.mode.legacy"),
                canEditPlatform() && !busy, !independent);
    }

    private void drawCloneModeButtons(GuiGraphics g, int x, int y, int w) {
        int gap = PhoneText.px(6);
        int half = (w - gap) / 2;
        drawButton(g, x, y, half, PhoneText.px(TOGGLE_H),
                PhoneText.tr("gui.huhutalk.voice_settings.clone.source_url"),
                canEditPlatform() && !busy, !cloneLocal);
        drawButton(g, x + half + gap, y, w - half - gap, PhoneText.px(TOGGLE_H),
                PhoneText.tr("gui.huhutalk.voice_settings.clone.source_local"),
                canEditPlatform() && !busy, cloneLocal);
    }

    private void renderLibraryRow(GuiGraphics g, Font font, ColorScheme c, EntryRow row,
                                  int originX, int originY, int cardX, int cardW,
                                  int innerX, int innerW) {
        int top = originY + scrollY(row.top);
        PhoneShapes.fillRoundedRect(g, cardX + PhoneText.px(INNER - 2), top,
                cardW - PhoneText.px(INNER - 2) * 2, row.height, PhoneText.px(6),
                c.pageBgList());
        float small = PhoneText.scale(0.72f);
        String kind = row.entry.kind() == VoiceSettingsProtocol.VoiceKind.DESIGNED
                ? PhoneText.tr("gui.huhutalk.voice_settings.kind.designed")
                : PhoneText.tr("gui.huhutalk.voice_settings.kind.cloned");
        String meta = kind + " · " + row.entry.prefix() + " · " + row.entry.targetModel();
        PhoneText.draw(g, font, PhoneText.truncate(font, meta, innerW, small), innerX,
                top + PhoneText.px(7), c.textSecondary(), small);
        String id = PhoneText.truncate(font, row.entry.voiceId(), innerW, PhoneText.scale(0.82f));
        PhoneText.draw(g, font, id, innerX, top + PhoneText.px(7) + PhoneText.height(font, small)
                + PhoneText.px(2), c.textPrimary(), PhoneText.scale(0.82f));
        int gap = PhoneText.px(4);
        int bw = (innerW - gap * 2) / 3;
        int y = originY + scrollY(row.buttonsY);
        drawButton(g, innerX, y, bw, PhoneText.px(LIB_BTN_H),
                PhoneText.tr("gui.huhutalk.voice_settings.button.copy_id"), true, false);
        drawButton(g, innerX + bw + gap, y, bw, PhoneText.px(LIB_BTN_H),
                PhoneText.tr("gui.huhutalk.voice_settings.button.set_default"),
                canEditPlatform() && !busy, false);
        drawButton(g, innerX + (bw + gap) * 2, y, bw, PhoneText.px(LIB_BTN_H),
                PhoneText.tr("gui.huhutalk.voice_settings.button.preview"),
                canEditPlatform() && !busy, false);
    }

    // ==================== 交互 ====================

    @Override
    protected boolean onContentClick(double localX, double localY, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return false;
        }
        Layout L = layout();
        // 输入控件先处理（视图坐标）。
        if (dispatchText(keyInput, localX, localY, button, action)
                || dispatchText(workspaceInput, localX, localY, button, action)
                || dispatchText(defaultVoiceInput, localX, localY, button, action)
                || dispatchText(defaultInstructionInput, localX, localY, button, action)
                || dispatchText(previewTextInput, localX, localY, button, action)
                || dispatchText(designPrefix, localX, localY, button, action)
                || dispatchText(designPrompt, localX, localY, button, action)
                || dispatchText(designPreviewText, localX, localY, button, action)
                || dispatchText(clonePrefix, localX, localY, button, action)
                || dispatchText(cloneUrl, localX, localY, button, action)
                || dispatchText(clonePath, localX, localY, button, action)) {
            return true;
        }
        if (action != GLFW.GLFW_PRESS) {
            return false;
        }
        double logical = logicalY(localY);
        int cardX = PhoneText.px(OUTER);
        int cardW = width() - PhoneText.px(OUTER) * 2;
        int innerX = cardX + PhoneText.px(INNER);
        int innerW = cardW - PhoneText.px(INNER) * 2;
        int gap = PhoneText.px(6);
        int half = (innerW - gap) / 2;

        if (ChatPage.modern() && hitButton(innerX, L.guideY, innerW, PhoneText.px(TOGGLE_H),
                localX, logical, button, action)) {
            modelGuide = !modelGuide;
            com.huhutalk.phone.PhoneOverlay.requestRedraw();
            return true;
        }
        if (canEditPlatform() && !busy && hitButton(innerX, L.modeRowY, half,
                PhoneText.px(TOGGLE_H), localX, logical, button, action)) {
            mode = VoiceSettingsProtocol.CredentialMode.INDEPENDENT;
            return true;
        }
        if (canEditPlatform() && !busy && hitButton(innerX + half + gap, L.modeRowY,
                innerW - half - gap, PhoneText.px(TOGGLE_H), localX, logical, button, action)) {
            mode = VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN;
            return true;
        }
        if (canEditPlatform() && !busy && hitButton(innerX, L.clearKeyY, innerW,
                PhoneText.px(TOGGLE_H), localX, logical, button, action)) {
            savePlatform(true);
            return true;
        }
        if (canEditPlatform() && !busy && hitButton(innerX, L.saveY, innerW,
                PhoneText.px(BTN_H), localX, logical, button, action)) {
            savePlatform(false);
            return true;
        }
        if (canEditPlatform() && !busy && hitButton(innerX, L.previewButtonY, innerW,
                PhoneText.px(BTN_H), localX, logical, button, action)) {
            previewPlatform();
            return true;
        }
        if (hitButton(cardX, L.designHeaderY, cardW, PhoneText.px(HEADER_H),
                localX, logical, button, action)) {
            designOpen = !designOpen;
            return true;
        }
        if (designOpen && L.designCopyY >= 0
                && hitButton(innerX, L.designCopyY, innerW, PhoneText.px(BTN_H),
                localX, logical, button, action)) {
            copyToClipboard(lastCreatedId);
            return true;
        }
        if (designOpen && canEditPlatform() && !busy
                && hitButton(innerX, L.designCreateY, innerW, PhoneText.px(BTN_H),
                localX, logical, button, action)) {
            createDesigned();
            return true;
        }
        if (designOpen && !busy && L.designPlayY >= 0
                && hitButton(innerX, L.designPlayY, innerW, PhoneText.px(BTN_H),
                localX, logical, button, action)) {
            playPreview(lastCreatedPreview, lastCreatedId);
            return true;
        }
        if (hitButton(cardX, L.cloneHeaderY, cardW, PhoneText.px(HEADER_H),
                localX, logical, button, action)) {
            cloneOpen = !cloneOpen;
            return true;
        }
        if (cloneOpen && canEditPlatform() && !busy) {
            if (hitButton(innerX, L.cloneModeRowY, half, PhoneText.px(TOGGLE_H),
                    localX, logical, button, action)) {
                cloneLocal = false;
                return true;
            }
            if (hitButton(innerX + half + gap, L.cloneModeRowY, innerW - half - gap,
                    PhoneText.px(TOGGLE_H), localX, logical, button, action)) {
                cloneLocal = true;
                return true;
            }
            if (hitButton(innerX, L.cloneSubmitY, innerW, PhoneText.px(BTN_H),
                    localX, logical, button, action)) {
                submitClone();
                return true;
            }
        }
        if (hitButton(cardX, L.libraryHeaderY, cardW, PhoneText.px(HEADER_H),
                localX, logical, button, action)) {
            libraryOpen = !libraryOpen;
            return true;
        }
        if (libraryOpen) {
            int bw = (innerW - PhoneText.px(4) * 2) / 3;
            for (EntryRow row : L.entries) {
                if (hitButton(innerX, row.buttonsY, bw, PhoneText.px(LIB_BTN_H),
                        localX, logical, button, action)) {
                    copyToClipboard(row.entry.voiceId());
                    return true;
                }
                if (canEditPlatform() && !busy
                        && hitButton(innerX + bw + PhoneText.px(4), row.buttonsY, bw,
                        PhoneText.px(LIB_BTN_H), localX, logical, button, action)) {
                    setDefaultVoice(row.entry.voiceId());
                    return true;
                }
                if (canEditPlatform() && !busy
                        && hitButton(innerX + (bw + PhoneText.px(4)) * 2, row.buttonsY, bw,
                        PhoneText.px(LIB_BTN_H), localX, logical, button, action)) {
                    previewVoice(row.entry.voiceId());
                    return true;
                }
            }
        }
        return false;
    }

    // ==================== 业务动作 ====================

    private void savePlatform(boolean clearKey) {
        String key = clearKey ? "" : keyInput.value().trim();
        String workspace = workspaceInput.value().trim();
        String defaultVoice = defaultVoiceInput.value().trim();
        String defaultInstruction = defaultInstructionInput.value().trim();
        run("gui.huhutalk.voice_settings.status.saving",
                VoiceSettingsClient.editPlatform(mode,
                        key.isEmpty() && !clearKey ? null : key,
                        workspace, defaultVoice, defaultInstruction),
                reply -> {
                    if (reply.snapshot() == null) {
                        fail(reply.error());
                        return;
                    }
                    snapshot = reply.snapshot();
                    onSnapshotLoaded();
                    keyInput.value("");
                    setStatus(clearKey
                                    ? "gui.huhutalk.voice_settings.status.key_cleared"
                                    : "gui.huhutalk.voice_settings.status.saved",
                            false);
                });
    }

    private void createDesigned() {
        String prefix = designPrefix.value().trim();
        String prompt = designPrompt.value().trim();
        String preview = designPreviewText.value().trim();
        if (!validPrefix(prefix) || prompt.isEmpty() || prompt.length() > 500
                || preview.length() < 15 || preview.length() > 200) {
            setStatus("gui.huhutalk.voice_settings.status.validation", true);
            return;
        }
        creatingKind = PhoneText.tr("gui.huhutalk.voice_settings.kind.designed");
        run("gui.huhutalk.voice_settings.status.creating",
                VoiceSettingsClient.design(prefix, prompt, preview), this::onCreated);
    }

    private void submitClone() {
        String prefix = clonePrefix.value().trim();
        if (!validPrefix(prefix)) {
            setStatus("gui.huhutalk.voice_settings.status.validation", true);
            return;
        }
        if (!cloneLocal) {
            String url = cloneUrl.value().trim();
            if (url.isEmpty()) {
                setStatus("gui.huhutalk.voice_settings.status.validation", true);
                return;
            }
            creatingKind = PhoneText.tr("gui.huhutalk.voice_settings.kind.cloned");
            run("gui.huhutalk.voice_settings.status.creating",
                    VoiceSettingsClient.cloneUrl(prefix, url), this::onCreated);
            return;
        }
        String pathText = clonePath.value().trim();
        if (pathText.isEmpty()) {
            setStatus("gui.huhutalk.voice_settings.status.path_required", true);
            return;
        }
        if (busy) {
            return;
        }
        busy = true;
        setStatus("gui.huhutalk.voice_settings.status.reading_file", false);
        long requestEpoch = pageEpoch;
        CompletableFuture.supplyAsync(() -> readBounded(pathText),
                        Util.backgroundExecutor())
                .whenComplete((bytes, failure) -> Minecraft.getInstance().execute(() -> {
                    if (requestEpoch != pageEpoch) {
                        return;
                    }
                    busy = false;
                    if (failure != null) {
                        fail(readCode(failure));
                        return;
                    }
                    creatingKind = PhoneText.tr("gui.huhutalk.voice_settings.kind.cloned");
                    run("gui.huhutalk.voice_settings.status.creating",
                            VoiceSettingsClient.cloneBytes(prefix, bytes), this::onCreated);
                }));
    }

    private void onCreated(VoiceSettingsClient.Reply reply) {
        if (reply.createdId() == null || reply.createdId().isEmpty()) {
            fail(reply.error());
            return;
        }
        lastCreatedId = reply.createdId();
        lastCreatedPreview = reply.previewBytes();
        lastCreatedKind = creatingKind;
        if (reply.error() != null) {
            setStatus("gui.huhutalk.voice_settings.status.created_storage_warning", true,
                    reply.error().name());
        } else {
            setStatus("gui.huhutalk.voice_settings.status.created", false,
                    reply.createdId());
        }
        // 快照更新由 UI 另发一次普通 snapshot；不等待不存在的终止帧。
        refreshSnapshotQuietly();
    }

    private void refreshSnapshotQuietly() {
        long requestEpoch = pageEpoch;
        VoiceSettingsClient.snapshot(null).whenComplete((reply, failure) ->
                Minecraft.getInstance().execute(() -> {
                    if (requestEpoch != pageEpoch || reply == null
                            || reply.snapshot() == null) {
                        return;
                    }
                    snapshot = reply.snapshot();
                    onSnapshotLoaded();
                }));
    }

    private void setDefaultVoice(String voiceId) {
        if (voiceId == null || voiceId.isEmpty()) {
            return;
        }
        run("gui.huhutalk.voice_settings.status.saving",
                VoiceSettingsClient.editPlatform(mode, null, null, voiceId),
                reply -> {
                    if (reply.snapshot() == null) {
                        fail(reply.error());
                        return;
                    }
                    snapshot = reply.snapshot();
                    onSnapshotLoaded();
                    defaultVoiceInput.value(voiceId);
                    setStatus("gui.huhutalk.voice_settings.status.default_set", false);
                });
    }

    private void previewVoice(String voiceId) {
        String text = previewTextInput.value().trim();
        if (text.isEmpty()) {
            text = PhoneText.tr(SAMPLE_TEXT);
        }
        requestPreview(null, voiceId, text, defaultInstructionInput.value().trim());
    }

    private void previewPlatform() {
        String voice = defaultVoiceInput.value().trim();
        if (voice.isEmpty() && snapshot != null) {
            voice = snapshot.defaultVoiceId();
        }
        if (voice.isEmpty()) {
            setStatus("gui.huhutalk.voice_settings.status.validation", true);
            return;
        }
        String text = previewTextInput.value().trim();
        if (text.isEmpty()) {
            text = PhoneText.tr(SAMPLE_TEXT);
        }
        // 平台配置试听使用输入框当前值，包括已清空（显式无场景），不额外 append 已保存值。
        requestPreview(null, voice, text, defaultInstructionInput.value().trim());
    }

    private static boolean validPrefix(String prefix) {
        return prefix != null && prefix.matches("[A-Za-z0-9]{1,10}");
    }

    /** 后台有界读取：先 size，再 readNBytes(max+1)，绝不 readAllBytes。 */
    private static byte[] readBounded(String pathText) {
        try {
            Path path = Path.of(pathText);
            if (Files.size(path) > VoiceCloneSample.MAX_AUDIO_BYTES) {
                throw new VoiceException(VoiceException.Code.AUDIO_TOO_LARGE,
                        "clone file exceeds size limit");
            }
            byte[] bytes;
            try (InputStream in = Files.newInputStream(path)) {
                bytes = in.readNBytes(VoiceCloneSample.MAX_AUDIO_BYTES + 1);
            }
            if (bytes.length > VoiceCloneSample.MAX_AUDIO_BYTES) {
                throw new VoiceException(VoiceException.Code.AUDIO_TOO_LARGE,
                        "clone file exceeds size limit");
            }
            VoiceCloneSample.parse(bytes);
            return bytes;
        } catch (InvalidPathException exception) {
            throw new VoiceException(VoiceException.Code.VALIDATION, "invalid clone path");
        } catch (IOException exception) {
            throw new VoiceException(VoiceException.Code.IO, "cannot read clone file");
        }
    }

    private static VoiceException.Code readCode(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause instanceof VoiceException voice
                ? voice.code() : VoiceException.Code.IO;
    }
}
