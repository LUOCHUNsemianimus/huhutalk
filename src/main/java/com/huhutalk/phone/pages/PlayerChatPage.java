package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.*;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.client.voice.PlayerVoiceMessageClient;
import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.phone.PhoneTextCaptureScreen;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Player identity is explicit and never used as a maid cache key. */
public final class PlayerChatPage extends PhonePage {
    private final UUID peer;
    private final String name;
    private boolean edited;
    private final PhoneTextArea input = new PhoneTextArea().maxLength(2048).visibleLines(2)
            .onCommit(this::commitDraft);
    private final PhoneTextEditable editor = new PhoneTextEditable() {
        public String value() { return input.value(); }
        public int maxLengthValue() { return input.maxLengthValue(); }
        public boolean focused() { return input.focused(); }
        public void beginEdit() { edited = false; input.beginEdit(); }
        public void updateEditingText(String value, int cursor) {
            if (!input.value().equals(value)) edited = true;
            input.updateEditingText(value, cursor);
        }
        public void endEdit(boolean commit) { input.endEdit(commit); }
    };
    private final PhoneVoicePlayer voicePlayer;
    private List<PlayerConversationClient.TimelineRow> rows = List.of();
    private int voiceX, voiceY, voiceWidth, cancelX, cancelWidth;
    private static VoiceMessageRef ref(PlayerVoiceMessage m) { return new VoiceMessageRef(m.messageId().toString(), m.contentHash(), m.byteSize(), m.durationMillis(), "player"); }
    private int lastCount = -1, inputTop, sendX, sendY, sendWidth, sendHeight;
    private final PhoneList<PlayerConversationClient.TimelineRow> list = new PhoneList<>() {
        protected List<PlayerConversationClient.TimelineRow> items() { return rows; }
        protected int itemHeight() { return 20; }
        protected int itemHeight(int i) { var row = rows.get(i); return row.voice() != null ? 20 : Math.max(20, font().split(Component.literal(row.text().text()), Math.max(1, width() - 20)).size() * font().lineHeight + 8); }
        protected void renderItem(GuiGraphics g, int i, PlayerConversationClient.TimelineRow row, int x, int y, int w, int h, boolean hovered) {
            UUID sender = row.voice() != null ? row.voice().sender() : row.text().sender();
            boolean mine = Minecraft.getInstance().player != null && sender.equals(Minecraft.getInstance().player.getUUID());
            g.fill(x + (mine ? 12 : 2), y + 2, x + w - (mine ? 2 : 12), y + h - 2, mine ? colors().accent() : colors().cardBg());
            Component content = row.voice() == null ? Component.literal(row.text().text()) : Component.translatable("gui.huhutalk.player_chat.voice_row", (row.voice().durationMillis() + 999) / 1000, Component.translatable("gui.huhutalk.player_chat.playback." + voicePlayer.stateFor(ref(row.voice())).name().toLowerCase(java.util.Locale.ROOT)));
            int line = 0;
            for (var text : font().split(content, Math.max(1, w - 20))) g.drawString(font(), text, x + (mine ? 16 : 6), y + 4 + line++ * font().lineHeight, colors().textPrimary(), false);
        }
        protected void onItemClick(int i, PlayerConversationClient.TimelineRow row) { if (row.voice() != null) voicePlayer.toggle(ref(row.voice())); }
        protected int separatorColor() { return 0; }
    };
    private void commitDraft(String value) { if (edited) PlayerConversationClient.draft(peer, value); }
    public PlayerChatPage(UUID peer, String displayName) { this.peer = java.util.Objects.requireNonNull(peer); this.name = java.util.Objects.requireNonNull(displayName); this.voicePlayer = new PhoneVoicePlayer(this, ref -> PlayerVoiceMessageClient.read(this.peer, UUID.fromString(ref.messageId()))); }
    protected String title() { return name; }
    public void onOpen() { PlayerConversationClient.open(peer, name); input.value(PlayerConversationClient.draft(peer)); }
    public void onClose() { input.endEdit(false); voicePlayer.reset(); PlayerConversationClient.close(peer); }
    protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        if (!input.focused() && !input.value().equals(PlayerConversationClient.draft(peer))) input.value(PlayerConversationClient.draft(peer));
        rows = PlayerConversationClient.timeline(peer);
        list.invalidateLayout();
        int ih = input.preferredHeight(font()); inputTop = Math.max(0, h - ih - 48);
        list.setViewport(0, 24, w, Math.max(0, inputTop - 24));
        int callW = Math.max(1, (w - 9) / 2);
        PhoneShapes.fillRoundedRect(g, x + 3, y + 2, callW, 18, 4, colors().accent());
        PhoneShapes.fillRoundedRect(g, x + 6 + callW, y + 2, callW, 18, 4, colors().accent());
        PhoneText.drawCenteredIn(g, font(), PhoneText.truncate(font(), PhoneText.tr("gui.huhutalk.player_call.voice"), callW - 4, PhoneText.scale(0.8f)), x + 3, y + 2, callW, 18, colors().topBarText(), PhoneText.scale(0.8f));
        PhoneText.drawCenteredIn(g, font(), PhoneText.truncate(font(), PhoneText.tr("gui.huhutalk.player_call.video"), callW - 4, PhoneText.scale(0.8f)), x + 6 + callW, y + 2, callW, 18, colors().topBarText(), PhoneText.scale(0.8f));
        if (rows.size() != lastCount) { list.setScrollOffset(list.maxScroll()); lastCount = rows.size(); }
        list.render(g, x, y);
        input.placeholder(Component.translatable("gui.huhutalk.player_chat.placeholder").getString());
        input.bounds(2, inputTop, w - 4, ih); input.render(g, x, y);
        String key = PlayerConversationClient.error(peer);
        if (key.isEmpty() && PlayerConversationClient.sendState(peer) == PlayerConversationClient.SendState.SENDING) key = "gui.huhutalk.player_chat.sending";
        var voiceState = PlayerConversationClient.voiceState(peer);
        String voiceKey = switch (voiceState) {
            case IDLE -> "record"; case RECORDING -> "stop_send"; case PROCESSING -> "processing";
            case SENDING -> "voice_sending"; case FAILED -> PlayerConversationClient.voiceRetryable(peer) ? "retry" : "record";
        };
        Component voiceLabel = Component.translatable("gui.huhutalk.player_chat." + voiceKey);
        boolean showCancel = voiceState != PlayerConversationClient.VoiceState.IDLE;
        voiceX = 3; voiceY = h - 22;
        int voiceSpace = showCancel ? Math.max(0, (w - 10) / 2) : Math.max(0, w - 6);
        String voiceText = font().plainSubstrByWidth(voiceLabel.getString(), voiceSpace);
        voiceWidth = font().width(voiceText);
        g.drawString(font(), voiceText, x + voiceX, y + voiceY, colors().textPrimary(), false);
        cancelX = 3 + voiceSpace + 4;
        String cancelText = font().plainSubstrByWidth(Component.translatable("gui.huhutalk.player_chat.cancel_voice").getString(), Math.max(0, w - cancelX - 3));
        cancelWidth = font().width(cancelText);
        if (showCancel) g.drawString(font(), cancelText, x + cancelX, y + voiceY, colors().textPrimary(), false);
        if (key.isEmpty() && voiceState == PlayerConversationClient.VoiceState.FAILED) key = "gui.huhutalk.player_chat.voice_failed";
        if (!key.isEmpty()) g.drawString(font(), font().plainSubstrByWidth(Component.translatable(key).getString(), Math.max(0, w - 6)), x + 3, y + h - 34, colors().textPrimary(), false);
        Component sendLabel = Component.translatable("gui.huhutalk.player_chat.send");
        sendWidth = font().width(sendLabel); sendHeight = font().lineHeight;
        sendX = w - 35; sendY = h - 10;
        g.drawString(font(), sendLabel, x + sendX, y + sendY, colors().textPrimary(), false);
    }
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        if (y >= 2 && y < 20) {
            int callW = Math.max(1, (width() - 9) / 2);
            PlayerCallState.Kind kind = x >= 3 && x < 3 + callW ? PlayerCallState.Kind.VOICE
                    : x >= 6 + callW && x < 6 + 2 * callW ? PlayerCallState.Kind.VIDEO : null;
            if (kind != null) {
                PlayerCallState state = PlayerCallClient.snapshot();
                boolean own = state != null && state.phase() != PlayerCallState.Phase.ENDED
                        && (state.caller().uuid().equals(peer) || state.recipient().uuid().equals(peer));
                if (!own) PlayerCallClient.dial(peer, kind);
                PhoneOverlay.pushPage(kind == PlayerCallState.Kind.VOICE
                        ? new VoiceCallPage(peer, name) : new PlayerCallPage(peer, name, kind));
                return true;
            }
        }
        var voiceState = PlayerConversationClient.voiceState(peer);
        if (y >= voiceY && y < voiceY + font().lineHeight && x >= voiceX && x < voiceX + voiceWidth) {
            switch (voiceState) {
                case IDLE -> PlayerConversationClient.record(peer);
                case RECORDING -> PlayerConversationClient.finishRecording(peer);
                case FAILED -> { if (PlayerConversationClient.voiceRetryable(peer)) PlayerConversationClient.uploadVoice(peer); else PlayerConversationClient.record(peer); }
                default -> { }
            }
            return true;
        }
        if (voiceState != PlayerConversationClient.VoiceState.IDLE && y >= voiceY && y < voiceY + font().lineHeight && x >= cancelX && x < cancelX + cancelWidth) { PlayerConversationClient.cancelVoice(peer); return true; }
        if (input.hit(x, y)) {
            input.value(PlayerConversationClient.draft(peer));
            Minecraft.getInstance().setScreen(new PhoneTextCaptureScreen(editor)); return true;
        }
        if (x >= sendX && x < sendX + sendWidth && y >= sendY && y < sendY + sendHeight) { PlayerConversationClient.send(peer); return true; }
        return list.mouseClicked(x, y, button, action);
    }
    public boolean mouseScrolled(double x, double y, double delta) { return list.mouseScrolled(delta); }
}
