package com.huhutalk.phone;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.theme.ThemeManager;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.common.voice.PlayerCallState;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** A non-pausing call prompt awaiting the authoritative response. */
public final class PlayerIncomingCallScreen extends Screen {
    private final UUID callId;
    private final PlayerCallState call;
    private final Screen previous;

    public PlayerIncomingCallScreen(PlayerCallState call, Screen previous) {
        super(Component.translatable("gui.huhutalk.player_call.incoming.title"));
        this.call = call;
        this.callId = call.callId();
        this.previous = previous instanceof PlayerIncomingCallScreen ? null : previous;
    }

    private boolean current() {
        PlayerCallState state = PlayerCallClient.snapshot();
        return state != null && state.callId().equals(callId)
                && state.phase() == PlayerCallState.Phase.RINGING && minecraft != null
                && minecraft.player != null && state.recipient().uuid().equals(minecraft.player.getUUID());
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        var colors = ThemeManager.getActive();
        int w = Math.min(260, width - 16), h = 136, x = (width - w) / 2, y = (height - h) / 2;
        PhoneShapes.fillRoundedRect(g, x, y, w, h, 10, colors.cardBg());
        float scale = PhoneText.scale(1.0f);
        String name = call.caller().uuid().toString();
        if (minecraft != null && minecraft.getConnection() != null) {
            var info = minecraft.getConnection().getPlayerInfo(call.caller().uuid());
            if (info != null) name = info.getProfile().getName();
        }
        PhoneText.drawCenteredIn(g, font, PhoneText.tr(call.kind() == PlayerCallState.Kind.VOICE
                ? "gui.huhutalk.player_call.incoming.voice" : "gui.huhutalk.player_call.incoming.video"), x, y + 12, w, 18, colors.textSecondary(), scale);
        PhoneText.drawCenteredIn(g, font, PhoneText.truncate(font, name, w - 20, scale), x, y + 34, w, 22, colors.textPrimary(), scale);
        int bw = (w - 36) / 2;
        PhoneShapes.fillRoundedRect(g, x + 12, y + 70, bw, 26, 6, colors.dangerBg());
        PhoneShapes.fillRoundedRect(g, x + w - 12 - bw, y + 70, bw, 26, 6, colors.accent());
        PhoneText.drawCenteredIn(g, font, PhoneText.tr("gui.huhutalk.player_call.incoming.reject"), x + 12, y + 70, bw, 26, colors.dangerText(), scale);
        PhoneText.drawCenteredIn(g, font, PhoneText.tr("gui.huhutalk.player_call.incoming.accept"), x + w - 12 - bw, y + 70, bw, 26, colors.topBarText(), scale);
        PhoneText.drawCenteredIn(g, font, PhoneText.tr(PlayerCallClient.pending() != null ? "gui.huhutalk.player_call.pending" : "gui.huhutalk.player_call.incoming.dismiss"), x, y + 105, w, 18, colors.textSecondary(), PhoneText.scale(0.8f));
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        int w = Math.min(260, width - 16), x = (width - w) / 2, y = (height - 136) / 2, bw = (w - 36) / 2;
        if (button == 0 && my >= y + 70 && my < y + 96 && current()) {
            boolean sent = false;
            if (mx >= x + 12 && mx < x + 12 + bw) sent = PlayerCallClient.reject();
            else if (mx >= x + w - 12 - bw && mx < x + w - 12) sent = PlayerCallClient.accept();

            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    public void closeForStateChange() {
        if (minecraft != null && minecraft.screen == this) minecraft.setScreen(previous);
    }
    @Override public void onClose() { if (current()) PlayerCallClient.reject(); else closeForStateChange(); }
}
