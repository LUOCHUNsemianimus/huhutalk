package com.huhutalk.client.voice;

import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.phone.PlayerIncomingCallScreen;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.PlayerCallPage;
import com.huhutalk.phone.pages.VoiceCallPage;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvents;

/** Presents the verified recipient snapshot and owns its local ringtone. */
public final class PlayerIncomingCallUi {
    private static UUID presented;
    private static UUID ringing;
    private static SimpleSoundInstance sound;
    private static int ticksUntilRing;

    private PlayerIncomingCallUi() {}

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        PlayerCallState state = PlayerCallClient.snapshot();
        boolean incoming = mc.player != null && mc.level != null && PlayerCallClient.available()
                && state != null && state.phase() == PlayerCallState.Phase.RINGING
                && state.recipient().uuid().equals(mc.player.getUUID());
        if (!incoming) {
            stopRinging();
            if (mc.screen instanceof PlayerIncomingCallScreen screen) {
                if (state != null && mc.player != null && PlayerCallClient.available()
                        && state.callId().equals(presented) && state.phase() == PlayerCallState.Phase.CONNECTED
                        && state.recipient().uuid().equals(mc.player.getUUID())) {
                    String name = state.caller().uuid().toString();
                    var info = mc.getConnection().getPlayerInfo(state.caller().uuid());
                    if (info != null) name = info.getProfile().getName();
                    screen.closeForStateChange();
                    PhoneOverlay.openIncomingCallPage(state.kind() == PlayerCallState.Kind.VOICE
                            ? new VoiceCallPage(state.caller().uuid(), name)
                            : new PlayerCallPage(state.caller().uuid(), name, state.kind()));
                } else screen.closeForStateChange();
            }
            return;
        }
        if (!state.callId().equals(ringing)) {
            stopRinging();
            ringing = state.callId();
        }
        if (ticksUntilRing-- <= 0) {
            sound = SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BELL.value(), 1.0f, 1.0f);
            mc.getSoundManager().play(sound);
            ticksUntilRing = 40;
        }
        if (!state.callId().equals(presented) && mc.screen == null) {
            presented = state.callId();
            mc.setScreen(new PlayerIncomingCallScreen(state, mc.screen));
        }
    }

    private static void stopRinging() {
        if (sound != null) Minecraft.getInstance().getSoundManager().stop(sound);
        sound = null;
        ringing = null;
        ticksUntilRing = 0;
    }

    public static void reset() {
        stopRinging();
        presented = null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof PlayerIncomingCallScreen screen) screen.closeForStateChange();
    }
}
