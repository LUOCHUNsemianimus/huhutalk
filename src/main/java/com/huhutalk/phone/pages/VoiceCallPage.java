package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.client.render.CallIcon;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.network.C2SPlayerCallPacket;
import net.minecraft.client.Minecraft;
import java.util.Locale;
import java.util.UUID;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * 女仆语音通话页。
 *
 * <p>本页是<b>无资源视图</b>：只读取 {@link VoiceCallClient#snapshot()} 并调用拨号、静音、
 * 打断、挂断入口；麦克风/播放器/网络会话都在独立的 call client 里，不随页面打开/关闭
 * 创建或销毁。收起手机、切页、按返回只离开页面，不会挂断正在进行的通话。</p>
 *
 * <p>进入本页不自动拨号；玩家必须点「拨号」。失败/结束只显示固定翻译键与手动「重新拨号」，
 * 不做自动重拨。最近识别文字只来自 STT 结果，最多 {@link VoiceCallClient#MAX_TRANSCRIPTS}
 * 条，不把场景 instruction 当朗读内容。</p>
 */
public final class VoiceCallPage extends PhonePage {

    private static final int OUTER = 10;
    private static final int GAP = 8;
    private static final int CARD_R = 8;
    private static final int AVATAR = 46;
    private static final int BTN_H = 24;

    private final UUID playerId;
    private final String stableId;
    private final String maidName;

    /** 当前页头像缓存：没有缓存文件也只尝试一次，避免每帧读文件。 */
    private ResourceLocation avatarTexture;
    private int[] avatarDims;
    private boolean avatarTried;

    private enum Action {
        DIAL, REDIAL, HANGUP, MUTE, UNMUTE, INTERRUPT, RETURN, VIDEO
    }

    private record Button(Action action, int x, int y, int w, int h) {
    }

    private static final class Layout {
        int avatarX, avatarY, avatarSize;
        int nameX, nameY, stateY;
        int statusY, statusH;
        int roundHintY;
        int transcriptTitleY, transcriptTop;
        List<Button> buttons = new ArrayList<>();
        List<String> transcriptLines = new ArrayList<>();
        int contentH;
    }

    public VoiceCallPage(String stableId, String maidName) {
        this.playerId = null;
        this.stableId = stableId == null ? "" : stableId;
        this.maidName = maidName == null ? "" : maidName;
    }

    /** Player voice entry for the shared chat page; opening does not initiate a call. */
    public VoiceCallPage(UUID playerId, String displayName) {
        this.playerId = java.util.Objects.requireNonNull(playerId);
        this.stableId = "";
        this.maidName = displayName == null ? "" : displayName;
    }

    @Override
    protected String title() {
        return PhoneText.tr("gui.huhutalk.call.title", displayNameFor(maidSnapshot()));
    }

    @Override
    protected int pageBackground() {
        return colors().pageBgList();
    }

    @Override
    protected int topBarBackground() {
        return BRAND_TOPBAR_BG;
    }

    @Override
    protected int contentHeight() {
        return layout(maidSnapshot()).contentH;
    }

    private VoiceCallClient.Snapshot maidSnapshot() {
        return playerId == null ? VoiceCallClient.snapshot() : null;
    }

    // ==================== 布局 ====================

    private Layout layout(VoiceCallClient.Snapshot snapshot) {
        Font font = font();
        Layout L = new Layout();
        float s = PhoneText.scale(1.0f);
        int lineH = Math.max(1, PhoneText.height(font, s));
        int width = width();
        int innerW = Math.max(1, width - PhoneText.px(OUTER) * 2);

        int y = PhoneText.px(6);
        L.avatarSize = PhoneText.px(AVATAR);
        L.avatarX = PhoneText.px(OUTER);
        L.avatarY = y;
        L.nameX = L.avatarX + L.avatarSize + PhoneText.px(12);
        int nameMaxW = Math.max(1, width - L.nameX - PhoneText.px(OUTER));
        L.nameY = y + Math.max(0, (L.avatarSize - lineH * 2 - PhoneText.px(2)) / 2);
        L.stateY = L.nameY + lineH + PhoneText.px(2);
        y += L.avatarSize + GAP;

        L.statusY = y;
        L.statusH = PhoneText.px(34);
        y += L.statusH + PhoneText.px(4);
        L.roundHintY = y;
        if (playerId == null) y += lineH + GAP;

        List<Action> actions = actions(snapshot);
        int count = actions.size();
        int gap = PhoneText.px(GAP);
        int btnW = Math.max(1, (innerW - gap * Math.max(0, count - 1)) / Math.max(1, count));
        for (int i = 0; i < count; i++) {
            L.buttons.add(new Button(actions.get(i), PhoneText.px(OUTER) + i * (btnW + gap),
                    y, btnW, PhoneText.px(BTN_H)));
        }
        y += PhoneText.px(BTN_H) + GAP;
        if (playerId == null && !isOtherCall(snapshot)) {
            L.buttons.add(new Button(Action.VIDEO, PhoneText.px(OUTER), y, innerW, PhoneText.px(BTN_H)));
            y += PhoneText.px(BTN_H) + GAP;
        }

        if (playerId != null) {
            L.contentH = Math.max(0, y - PhoneText.px(6) + PhoneText.px(4));
            return L;
        }
        L.transcriptTitleY = y;
        y += lineH + PhoneText.px(3);
        L.transcriptTop = y;
        List<String> transcripts = snapshot.transcripts();
        int countShown = Math.min(VoiceCallClient.MAX_TRANSCRIPTS, transcripts.size());
        int transcriptMaxW = Math.max(1, width - PhoneText.px(OUTER) * 2 - PhoneText.px(12));
        if (countShown == 0) {
            L.transcriptLines.add(PhoneText.tr("gui.huhutalk.call.transcripts.empty"));
            y += lineH + PhoneText.px(2);
        } else {
            for (int i = transcripts.size() - countShown; i < transcripts.size(); i++) {
                String shown = PhoneText.truncate(font, transcripts.get(i), transcriptMaxW, s);
                L.transcriptLines.add(shown);
                y += lineH + PhoneText.px(2);
            }
        }
        L.contentH = Math.max(0, y - PhoneText.px(6) + PhoneText.px(4));
        return L;
    }

    private List<Action> actions(VoiceCallClient.Snapshot snapshot) {
        if (playerId != null) {
            var pending = PlayerCallClient.pending();
            PlayerCallState state = playerState();
            if (pending != null && pending.operation() == C2SPlayerCallPacket.Operation.DIAL
                    && playerId.equals(pending.subject())) return List.of(Action.HANGUP);
            if (pending != null) return List.of();
            if (state != null && state.phase() == PlayerCallState.Phase.CONNECTED)
                return List.of(Action.HANGUP, PlayerCallMediaClient.isMuted() ? Action.UNMUTE : Action.MUTE);
            if (state != null && state.phase() == PlayerCallState.Phase.RINGING) {
                var self = Minecraft.getInstance().player;
                return self != null && state.caller().uuid().equals(self.getUUID())
                        ? List.of(Action.HANGUP) : List.of();
            }
            PlayerCallState current = PlayerCallClient.snapshot();
            if (current != null && current.phase() != PlayerCallState.Phase.ENDED) return List.of();
            return List.of(state != null || PlayerCallClient.timedOut() || PlayerCallClient.lastCode() != null
                    ? Action.REDIAL : Action.DIAL);
        }
        if (!snapshot.active()) {
            return List.of(snapshot.errorKey() == null ? Action.DIAL : Action.REDIAL);
        }
        if (!stableId.equals(snapshot.maidId())) {
            // 别的女仆正在通话：只给返回入口，不提供静音/挂断，避免误操作旧 call。
            return List.of(Action.RETURN);
        }
        return List.of(Action.HANGUP, snapshot.muted() ? Action.UNMUTE : Action.MUTE, Action.INTERRUPT);
    }

    /** 当前通话是否属于本页女仆；不同女仆时只显示忙与返回入口。 */
    private boolean isOtherCall(VoiceCallClient.Snapshot snapshot) {
        return playerId == null && snapshot.active() && !stableId.equals(snapshot.maidId());
    }

    // ==================== 渲染 ====================

    @Override
    protected void renderContent(GuiGraphics g, int originX, int originY, int w, int h, float partialTick) {
        // 计时/状态每帧变化：让模型屏的自持重绘环继续推进（不强行全局刷新）。
        PhoneOverlay.requestRedraw();
        VoiceCallClient.Snapshot snapshot = maidSnapshot();
        Layout L = layout(snapshot);
        Font font = font();
        ColorScheme c = colors();
        float s = PhoneText.scale(1.0f);
        int lineH = Math.max(1, PhoneText.height(font, s));

        renderHeader(g, font, c, L, snapshot, originX, originY, s);
        renderStatus(g, font, c, L, snapshot, originX, originY, s);
        if (playerId == null) {
            String roundHint = PhoneText.truncate(font, PhoneText.tr("gui.huhutalk.call.round_hint"),
                    Math.max(1, width() - PhoneText.px(OUTER) * 2), s);
            PhoneText.draw(g, font, roundHint,
                    originX + PhoneText.px(OUTER), originY + scrollY(L.roundHintY),
                    c.textMuted(), s);
        }

        for (Button button : L.buttons) {
            int x = originX + button.x();
            int y = originY + scrollY(button.y());
            int color = switch (button.action()) {
                case HANGUP -> VideoCallControls.HANGUP;
                case DIAL, REDIAL -> VideoCallControls.ANSWER;
                case UNMUTE -> VideoCallControls.MUTED;
                default -> VideoCallControls.NEUTRAL;
            };
            PhoneShapes.fillRoundedRect(g, x, y, button.w(), button.h(), PhoneText.px(CARD_R), color);
            CallIcon icon = switch (button.action()) {
                case DIAL, REDIAL, RETURN -> CallIcon.ANSWER;
                case HANGUP -> CallIcon.HANGUP;
                case MUTE -> CallIcon.MIC;
                case UNMUTE -> CallIcon.MIC_MUTED;
                case INTERRUPT -> CallIcon.INTERRUPT;
                case VIDEO -> CallIcon.VIDEO;
            };
            icon.drawWithLabel(g, font, buttonLabel(button.action()), x, y, button.w(), button.h(), 0xFF282127, s);
        }

        if (playerId == null) {
            PhoneText.draw(g, font, PhoneText.tr("gui.huhutalk.call.transcripts.title"),
                    originX + PhoneText.px(OUTER), originY + scrollY(L.transcriptTitleY), c.textMuted(), s);
            int listY = originY + scrollY(L.transcriptTop);
            for (String line : L.transcriptLines) {
                PhoneText.draw(g, font, line, originX + PhoneText.px(OUTER) + PhoneText.px(6),
                        listY, c.textSecondary(), s);
                listY += lineH + PhoneText.px(2);
            }
        }
    }

    private void renderHeader(GuiGraphics g, Font font, ColorScheme c, Layout L,
                              VoiceCallClient.Snapshot snapshot, int originX, int originY, float s) {
        int x = originX + L.avatarX;
        int y = originY + scrollY(L.avatarY);
        ResourceLocation texture = playerId == null ? avatarTexture() : null;
        if (playerId != null) {
            PhoneImages.drawPlayerHead(g, playerId, x, y, L.avatarSize);
        } else if (texture != null && avatarDims != null) {
            g.blit(texture, x, y, L.avatarSize, L.avatarSize, 0.0f, 0.0f,
                    avatarDims[0], avatarDims[1], avatarDims[0], avatarDims[1]);
        } else {
            PhoneShapes.fillRoundedRect(g, x, y, L.avatarSize, L.avatarSize, 8, 0xFFB0BEC5);
        }
        int nameMaxW = Math.max(1, width() - L.nameX - PhoneText.px(OUTER));
        String name = PhoneText.truncate(font, displayNameFor(snapshot), nameMaxW, s);
        PhoneText.draw(g, font, name, originX + L.nameX, originY + scrollY(L.nameY),
                c.textPrimary(), s);
        PhoneText.draw(g, font, PhoneText.tr(playerId == null ? "gui.huhutalk.call.subtitle" : "gui.huhutalk.player_call.voice"),
                originX + L.nameX, originY + scrollY(L.stateY), c.textSecondary(), s);
    }

    private void renderStatus(GuiGraphics g, Font font, ColorScheme c, Layout L,
                              VoiceCallClient.Snapshot snapshot, int originX, int originY, float s) {
        int x = originX + PhoneText.px(OUTER);
        int y = originY + scrollY(L.statusY);
        int w = width() - PhoneText.px(OUTER) * 2;
        PhoneShapes.fillRoundedRect(g, x, y, w, L.statusH, PhoneText.px(CARD_R), c.cardBg());
        int lineH = Math.max(1, PhoneText.height(font, s));
        String state = stateText(snapshot);
        int maxW = Math.max(1, w - PhoneText.px(16));
        PhoneText.draw(g, font, PhoneText.truncate(font, state, maxW, s),
                x + PhoneText.px(8), y + PhoneText.px(5), c.textPrimary(), s);
        boolean playerConnected = playerId != null && playerState() != null
                && playerState().phase() == PlayerCallState.Phase.CONNECTED;
        String timer = playerConnected
                ? PhoneText.tr("gui.huhutalk.call.elapsed", formatElapsed(PlayerCallClient.elapsedMillis()))
                : playerId == null && snapshot.active() && snapshot.elapsedMillis() > 0L
                ? PhoneText.tr("gui.huhutalk.call.elapsed", formatElapsed(snapshot.elapsedMillis())) : "";
        PhoneText.draw(g, font, timer, x + PhoneText.px(8),
                y + PhoneText.px(5) + lineH + PhoneText.px(2), c.textSecondary(), s);
        if (playerId == null && snapshot.active() && snapshot.muted() || playerId != null && playerState() != null
                && playerState().phase() == PlayerCallState.Phase.CONNECTED && PlayerCallMediaClient.isMuted()) {
            String muted = PhoneText.tr("gui.huhutalk.call.mic_muted");
            PhoneText.draw(g, font, muted, x + w - PhoneText.px(8) - PhoneText.width(font, muted, s),
                    y + PhoneText.px(5) + lineH + PhoneText.px(2), 0xFFE05252, s);
        }
    }

    private String stateText(VoiceCallClient.Snapshot snapshot) {
        if (playerId != null) return playerStatus();
        if (isOtherCall(snapshot)) {
            String name = friendlyName(snapshot.displayName(), snapshot.maidId());
            return PhoneText.tr("gui.huhutalk.call.busy_other", name);
        }
        if (!snapshot.active() && snapshot.errorKey() != null) {
            return PhoneText.tr(VoiceCallClient.localizedErrorKey());
        }
        return PhoneText.tr(snapshot.statusKey());
    }

    private static String buttonLabel(Action action) {
        return switch (action) {
            case DIAL -> PhoneText.tr("gui.huhutalk.call.dial");
            case REDIAL -> PhoneText.tr("gui.huhutalk.call.redial");
            case HANGUP -> PhoneText.tr("gui.huhutalk.call.hangup");
            case MUTE -> PhoneText.tr("gui.huhutalk.call.mute");
            case UNMUTE -> PhoneText.tr("gui.huhutalk.call.unmute");
            case INTERRUPT -> PhoneText.tr("gui.huhutalk.call.interrupt");
            case RETURN -> PhoneText.tr("gui.huhutalk.call.return_to_call");
            case VIDEO -> PhoneText.tr("gui.huhutalk.call.video.subtitle");
        };
    }

    // ==================== 点击 ====================

    @Override
    protected boolean onContentClick(double localX, double localY, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) {
            return false;
        }
        double logical = logicalY(localY);
        VoiceCallClient.Snapshot snapshot = maidSnapshot();
        Layout L = layout(snapshot);
        if (isOtherCall(snapshot)) {
            // 不同女仆通话：只允许跳到正在通话的那一页，不暗中挂断旧 call。
            int y = L.buttons.isEmpty() ? -1 : L.buttons.get(0).y();
            if (y >= 0 && hit(PhoneText.px(OUTER), y,
                    width() - PhoneText.px(OUTER) * 2, PhoneText.px(BTN_H), localX, logical)) {
                PhoneOverlay.pushPage(new VoiceCallPage(snapshot.maidId(),
                        friendlyName(snapshot.displayName(), snapshot.maidId())));
                return true;
            }
            return false;
        }
        for (Button b : L.buttons) {
            if (!hit(b.x(), b.y(), b.w(), b.h(), localX, logical)) {
                continue;
            }
            if (playerId != null) {
                switch (b.action()) {
                    case DIAL, REDIAL -> PlayerCallClient.dial(playerId, PlayerCallState.Kind.VOICE);
                    case HANGUP -> {
                        PlayerCallState state = playerState();
                        if (state != null && state.phase() == PlayerCallState.Phase.CONNECTED) PlayerCallClient.hangup();
                        else PlayerCallClient.cancel();
                    }
                    case MUTE -> PlayerCallMediaClient.setMuted(true);
                    case UNMUTE -> PlayerCallMediaClient.setMuted(false);
                    default -> { }
                }
                PhoneOverlay.requestRedraw();
                return true;
            }
            switch (b.action()) {
                case DIAL, REDIAL -> VoiceCallClient.dial(stableId, maidName);
                case HANGUP -> VoiceCallClient.hangup();
                case MUTE -> VoiceCallClient.mute(true);
                case UNMUTE -> VoiceCallClient.mute(false);
                case INTERRUPT -> VoiceCallClient.interrupt();
                case VIDEO -> PhoneOverlay.pushPage(new VideoCallPage(stableId, maidName));
                case RETURN -> PhoneOverlay.pushPage(new VoiceCallPage(snapshot.maidId(),
                        friendlyName(snapshot.displayName(), snapshot.maidId())));
            }
            PhoneOverlay.requestRedraw();
            return true;
        }
        return false;
    }

    // ==================== 工具 ====================

    /**
     * 通话页姓名：本页正在进行的通话以会话快照为准；否则用页面携带的联系人名。
     * 空名或等于 stableId 时回退本地化通用名，任何显示路径都不落回 UUID。
     */
    private String displayNameFor(VoiceCallClient.Snapshot snapshot) {
        if (playerId == null && snapshot.active() && stableId.equals(snapshot.maidId())) {
            return friendlyName(snapshot.displayName(), snapshot.maidId());
        }
        return friendlyName(maidName, stableId);
    }

    private PlayerCallState playerState() {
        PlayerCallState state = PlayerCallClient.snapshot();
        return state != null && state.kind() == PlayerCallState.Kind.VOICE
                && (state.caller().uuid().equals(playerId) || state.recipient().uuid().equals(playerId))
                ? state : null;
    }

    private String playerStatus() {
        var pending = PlayerCallClient.pending();
        PlayerCallState state = playerState();
        String key;
        if (pending != null) key = pending.operation() == C2SPlayerCallPacket.Operation.DIAL ? "dialing" : "pending";
        else if (PlayerCallClient.timedOut()) key = "timeout";
        else if (PlayerCallClient.lastCode() != null && PlayerCallClient.lastCode() != com.huhutalk.core.voice.PlayerCallSessions.Code.OK)
            key = "error." + PlayerCallClient.lastCode().name().toLowerCase(Locale.ROOT);
        else if (state == null) key = PlayerCallClient.available() ? "unavailable" : "unsupported";
        else if (state.phase() == PlayerCallState.Phase.RINGING) key = "ringing";
        else if (state.phase() == PlayerCallState.Phase.CONNECTED) key = "connected";
        else key = state.endReason().name().toLowerCase(Locale.ROOT);
        return PhoneText.tr("gui.huhutalk.player_call." + key);
    }

    private static String friendlyName(String name, String stableId) {
        String trimmed = name == null ? "" : name.strip();
        if (trimmed.isEmpty() || trimmed.equals(stableId)) {
            return PhoneText.tr("gui.huhutalk.call.unknown_name");
        }
        return trimmed;
    }

    /**
     * 头像只在第一次显示时查一次；未拍过头像时立即回退占位，不会每帧 Files.exists。
     */
    private ResourceLocation avatarTexture() {
        if (!avatarTried) {
            avatarTried = true;
            avatarTexture = MaidAvatarManager.getOrLoadTexture(stableId);
            avatarDims = avatarTexture == null ? null : MaidAvatarManager.getTextureSize(stableId);
        }
        return avatarTexture;
    }

    /** 通话时长：短时 mm:ss，超过 1 小时用 h:mm:ss。 */
    public static String formatElapsed(long millis) {
        long totalSeconds = Math.max(0L, millis / 1000L);
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return String.format("%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format("%02d:%02d", minutes, seconds);
    }
}
