package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.api.phone.ui.PhoneWidget;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.VoiceSettingsClient;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.core.voice.VoiceMp3Info;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * 两张语音设置页共用的安全回调、状态、试听与按钮绘制。
 *
 * <p>页面只在这里做网络 future 的页面代次检查、busy 防连点、固定错误码提示、
 * 剪贴板复制与 {@link PhoneVoicePlayer} 预览播放；不复制播放器或 HTTP。</p>
 */
public abstract class VoiceSettingsPageBase extends PhonePage {

    protected static final int OUTER = 8;
    protected static final int INNER = 10;
    protected static final int CARD_R = 8;
    protected static final int GAP = 6;
    protected static final int BTN_H = 22;
    protected static final int BOX_H = 20;
    protected static final int LABEL_H = 11;

    private static final long STATUS_MS = 4200L;
    private static final String STATUS_FAILED = "gui.huhutalk.voice_settings.status.failed";
    private static final String STATUS_COPIED = "gui.huhutalk.voice_settings.status.copied";
    private static final String STATUS_PREVIEW_PLAYING =
            "gui.huhutalk.voice_settings.status.preview_playing";
    private static final String STATUS_PREVIEW_INVALID =
            "gui.huhutalk.voice_settings.status.preview_invalid";

    private static final int MAX_PREVIEW_CACHE_BYTES = 2 * 1024 * 1024;

    private final String previewScope;
    protected VoiceSettingsProtocol.Snapshot snapshot;
    protected boolean busy;
    protected long pageEpoch;
    private PhoneVoicePlayer previewPlayer;
    private String previewCacheKey = "";
    private byte[] previewCacheBytes = new byte[0];

    private String statusKey = "";
    private Object[] statusArgs = new Object[0];
    private boolean statusError;
    private long statusAt;

    protected VoiceSettingsPageBase(String previewScope) {
        this.previewScope = previewScope == null || previewScope.isBlank()
                ? "voice-settings" : previewScope;
    }

    // ==================== 生命周期 ====================

    @Override
    public void onOpen() {
        pageEpoch++;
        busy = false;
        clearStatus();
        if (previewPlayer == null) {
            previewPlayer = new PhoneVoicePlayer(this, previewScope, false);
        }
        refreshSnapshot();
    }

    @Override
    public void onClose() {
        pageEpoch++;
        busy = false;
        VoiceSettingsClient.cancel();
        if (previewPlayer != null) {
            previewPlayer.reset();
            previewPlayer = null;
        }
        clearPreviewCache();
        clearStatus();
    }

    /** 页面以哪位 maid 取 snapshot；平台页为 null。 */
    protected String snapshotMaidId() {
        return null;
    }

    protected void refreshSnapshot() {
        busy = true;
        long requestEpoch = pageEpoch;
        VoiceSettingsClient.snapshot(snapshotMaidId()).whenComplete((reply, failure) ->
                Minecraft.getInstance().execute(() -> {
                    if (requestEpoch != pageEpoch) {
                        return;
                    }
                    busy = false;
                    if (failure != null || reply == null || reply.snapshot() == null) {
                        setStatus(STATUS_FAILED, true, codeName(reply));
                        return;
                    }
                    snapshot = reply.snapshot();
                    onSnapshotLoaded();
                }));
    }

    /** snapshot 到达后的页面初始化（例如凭据模式）。 */
    protected void onSnapshotLoaded() {
    }

    protected boolean canEditPlatform() {
        return snapshot != null && snapshot.canEditPlatform();
    }

    // ==================== 请求包装 ====================

    /**
     * 每个 future 只接受本页打开期间的结果；关闭/换页后晚到结果直接丢弃。
     * 不把异常正文或响应正文显示给玩家。
     */
    protected boolean run(String busyKey, CompletableFuture<VoiceSettingsClient.Reply> future,
                          Consumer<VoiceSettingsClient.Reply> done) {
        if (busy || future == null) {
            return false;
        }
        busy = true;
        setStatus(busyKey, false);
        long requestEpoch = pageEpoch;
        future.whenComplete((reply, failure) -> Minecraft.getInstance().execute(() -> {
            if (requestEpoch != pageEpoch) {
                return;
            }
            busy = false;
            if (failure != null || reply == null) {
                setStatus(STATUS_FAILED, true, "IO");
                return;
            }
            done.accept(reply);
        }));
        return true;
    }

    protected void fail(VoiceException.Code code) {
        setStatus(STATUS_FAILED, true, code == null ? "IO" : code.name());
    }

    protected void clearStatus() {
        statusKey = "";
        statusArgs = new Object[0];
        statusError = false;
        statusAt = 0L;
    }

    protected void setStatus(String key, boolean error, Object... args) {
        statusKey = key == null ? "" : key;
        statusArgs = args == null ? new Object[0] : args.clone();
        statusError = error;
        statusAt = System.currentTimeMillis();
    }

    // ==================== 试听 / 复制 ====================

    /**
     * 兼容旧调用：不发送 instruction 字段，缓存键仍显式区分“未提供”。
     */
    protected void requestPreview(String maidId, String voiceId, String text) {
        requestPreview(maidId, voiceId, text, null);
    }

    /**
     * 共用试听入口：只缓存当前一段（maidId + voiceId + text + instruction 命中直接
     * toggle），任一变化都重新请求；离页 {@link #onClose()} 清空，避免把旧页面的
     * 音频带到新页面。instruction 为 null 表示请求字段缺省，空串表示显式无指令。
     */
    protected void requestPreview(String maidId, String voiceId, String text,
                                  String instruction) {
        String id = voiceId == null ? "" : voiceId.trim();
        String spoken = text == null ? "" : text;
        String instructionKey = instruction == null ? "N" : "V" + instruction;
        String key = (maidId == null ? "" : maidId.trim()) + "\u0000" + id + "\u0000"
                + spoken + "\u0000" + instructionKey;
        byte[] cached = previewCacheBytes;
        if (key.equals(previewCacheKey) && cached.length > 0) {
            playPreview(cached, id);
            return;
        }
        run("gui.huhutalk.voice_settings.status.preview_loading",
                VoiceSettingsClient.preview(maidId, id, spoken, instruction),
                reply -> {
                    byte[] bytes = reply.previewBytes();
                    if (bytes.length == 0) {
                        fail(reply.error());
                        return;
                    }
                    if (bytes.length <= MAX_PREVIEW_CACHE_BYTES) {
                        previewCacheKey = key;
                        previewCacheBytes = bytes;
                    } else {
                        clearPreviewCache();
                    }
                    playPreview(bytes, id);
                });
    }

    private void clearPreviewCache() {
        previewCacheKey = "";
        previewCacheBytes = new byte[0];
    }

    protected void playPreview(byte[] bytes, String identity) {
        if (bytes == null || bytes.length == 0) {
            setStatus(STATUS_PREVIEW_INVALID, true);
            return;
        }
        try {
            VoiceMp3Info info = VoiceMp3Info.parse(bytes);
            VoiceMessageRef ref = new VoiceMessageRef(
                    "preview-" + Integer.toHexString(identity == null ? 0 : identity.hashCode()),
                    VoiceUploadProtocol.sha256Hex(bytes), bytes.length,
                    info.durationMillis(), "voice-settings-preview");
            if (previewPlayer == null) {
                previewPlayer = new PhoneVoicePlayer(this, previewScope, false);
            }
            previewPlayer.togglePreview(ref, bytes);
            setStatus(STATUS_PREVIEW_PLAYING, false);
        } catch (RuntimeException exception) {
            setStatus(STATUS_PREVIEW_INVALID, true);
        }
    }

    protected void copyToClipboard(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        try {
            Minecraft.getInstance().keyboardHandler.setClipboard(text);
            setStatus(STATUS_COPIED, false);
        } catch (RuntimeException exception) {
            setStatus(STATUS_FAILED, true, "IO");
        }
    }

    // ==================== 绘制小工具 ====================

    protected void voiceCard(GuiGraphics g, int x, int y, int w, int h) {
        if (ChatPage.modern()) ModernProfile.card(g, x, y, w, h);
        else PhoneShapes.fillRoundedRect(g, x, y, w, h, PhoneText.px(CARD_R), colors().cardBg());
    }

    protected void drawButton(GuiGraphics g, int x, int y, int w, int h, String label,
                              boolean enabled, boolean primary) {
        ColorScheme c = colors();
        if (ChatPage.modern()) {
            int background = !enabled ? (primary ? com.huhutalk.client.theme.ThemeManager.modern(0xFFEBD7E0) : 0xFFF1EDF0)
                    : primary ? ModernInbox.rose() : com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E7EF);
            int ink = !enabled ? ModernInbox.muted() : primary ? ModernInbox.paper() : ModernInbox.rose();
            PhoneShapes.fillRoundedRect(g, x, y, w, h, Math.min(PhoneText.px(6), h/3), background);
            ModernProfile.center(g, label, x + PhoneText.px(2), y + h/2, w - PhoneText.px(4), .82f, ink);
            return;
        }
        int bg;
        int fg;
        if (!enabled) {
            bg = c.neutralBg();
            fg = c.textMuted();
        } else if (primary) {
            bg = c.accent();
            fg = 0xFFFFFFFF;
        } else {
            bg = c.accentSoft();
            fg = c.textPrimary();
        }
        PhoneShapes.fillRoundedRect(g, x, y, w, h, Math.min(8, h / 2), bg);
        PhoneText.drawCenteredIn(g, font(), label, x, y, w, h, fg, PhoneText.scale(0.82f));
    }

    protected boolean hitButton(int x, int y, int w, int h, double localX, double localY,
                                int button, int action) {
        return action == GLFW.GLFW_PRESS && button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                && hit(x, y, w, h, localX, localY);
    }

    protected void drawLabel(GuiGraphics g, int x, int y, String key, int color) {
        PhoneText.draw(g, font(), PhoneText.tr(key), x, y, ChatPage.modern() ? ModernInbox.ink() : color, PhoneText.scale(0.8f));
    }

    protected void drawWrapped(GuiGraphics g, String text, int x, int y, int width,
                               int color, float scale) {
        Font font = font();
        String shown = PhoneText.truncate(font, text, Math.max(0, width), scale);
        PhoneText.draw(g, font, shown, x, y, color, scale);
    }

    /** 状态条固定在可视区底部；只显示固定语言键 + 固定 code，不显示异常正文。 */
    protected void renderStatus(GuiGraphics g, int originX, int originY, int w) {
        if (statusKey.isEmpty() || System.currentTimeMillis() - statusAt > STATUS_MS) {
            return;
        }
        String text = PhoneText.truncate(font(), PhoneText.tr(statusKey, statusArgs),
                Math.max(0, w - PhoneText.px(28)), PhoneText.scale(0.82f));
        int h = PhoneText.px(22);
        int x = originX + PhoneText.px(OUTER);
        int y = originY + contentViewHeight() - h - PhoneText.px(6);
        PhoneShapes.fillRoundedRect(g, x, y, w - PhoneText.px(OUTER) * 2, h, h / 2,
                statusError ? colors().dangerBg() : colors().accent());
        PhoneText.drawCenteredIn(g, font(), text, x, y,
                w - PhoneText.px(OUTER) * 2, h, 0xFFFFFFFF, PhoneText.scale(0.82f));
    }

    // ==================== 输入框分派 ====================

    protected static boolean dispatchText(PhoneWidget input, double x, double y,
                                          int button, int action) {
        if (input == null || input.width() <= 0) {
            return false;
        }
        return action == GLFW.GLFW_PRESS && input.mousePressed(x, y, button);
    }

    protected void styleInput(PhoneTextInput input, String placeholderKey) {
        input.placeholder(PhoneText.tr(placeholderKey));
    }

    private static String codeName(VoiceSettingsClient.Reply reply) {
        if (reply != null && reply.error() != null) {
            return reply.error().name();
        }
        return "IO";
    }
}
