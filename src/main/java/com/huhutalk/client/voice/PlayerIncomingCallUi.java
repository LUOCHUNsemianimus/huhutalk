package com.huhutalk.client.voice;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.common.voice.MaidCallInvitation;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.network.C2SMaidCallAnswerPacket;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.VideoCallPage;
import com.huhutalk.client.theme.ThemeManager;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Routes both kinds of verified incoming call and owns their local ringtone. */
public final class PlayerIncomingCallUi {
    private record VideoRoute(UUID callId, boolean bubble, boolean revealed) {}
    public record IncomingCall(UUID id, UUID playerId, MaidCallInvitation maid, boolean video) {
        public String name(boolean showPlayerId) {
            if (maid != null) {
                return maid.displayName().isBlank() ? PhoneText.tr("gui.huhutalk.call.unknown_name") : maid.displayName();
            }
            var connection = Minecraft.getInstance().getConnection();
            var info = connection == null ? null : connection.getPlayerInfo(playerId);
            if (info != null) return info.getProfile().getName();
            return showPlayerId ? playerId.toString() : PhoneText.tr("gui.huhutalk.call.unknown_name");
        }

        public void drawAvatar(GuiGraphics graphics, int x, int y, int size) {
            if (maid == null) {
                PhoneImages.drawPlayerHead(graphics, playerId, x, y, size);
            } else {
                PhoneStatusBanner.drawMaidAvatar(graphics, maid.maidId(), name(false), x, y, size, ThemeManager.getActive());
            }
        }

        public boolean answering() {
            return maid == null ? PlayerCallClient.pending() != null : maidAnswer != null;
        }
    }

    private static VideoRoute videoRoute;
    private static MaidCallInvitation maidInvitation;
    private static MaidCallInvitation.Decision maidAnswer;
    private static UUID presented;
    private static UUID ringing;
    private static SimpleSoundInstance sound;
    private static int ticksUntilRing;

    private PlayerIncomingCallUi() {}

    static void onPlayerSnapshot() {
        updateRoute(incoming());
        PhoneOverlay.requestRedraw();
    }

    private static void updateRoute(IncomingCall call) {
        if (call == null || !call.video()) {
            videoRoute = null;
        } else if (videoRoute == null || !videoRoute.callId().equals(call.id())) {
            videoRoute = new VideoRoute(call.id(), PhoneOverlay.isOperatingPhone(), false);
        }
    }

    private static PlayerCallState incomingPlayer() {
        var local = Minecraft.getInstance().player;
        PlayerCallState state = PlayerCallClient.snapshot();
        return local != null && PlayerCallClient.available() && state != null
                && state.phase() == PlayerCallState.Phase.RINGING
                && state.recipient().uuid().equals(local.getUUID()) ? state : null;
    }

    private static IncomingCall incoming() {
        PlayerCallState state = incomingPlayer();
        if (state != null) {
            return new IncomingCall(state.callId(), state.caller().uuid(), null, state.kind() == PlayerCallState.Kind.VIDEO);
        }
        return maidInvitation == null ? null : new IncomingCall(maidInvitation.id(), null, maidInvitation,
                maidInvitation.mode() == MaidCallInvitation.Mode.VIDEO);
    }

    public static IncomingCall bubble() {
        IncomingCall call = incoming();
        return call != null && (!call.video()
                || videoRoute != null && videoRoute.bubble() && videoRoute.callId().equals(call.id())) ? call : null;
    }

    public static void revealVideoOnPhoneEntry() {
        if (videoRoute != null && !videoRoute.bubble() && !videoRoute.revealed()) {
            videoRoute = new VideoRoute(videoRoute.callId(), false, true);
            PhoneOverlay.requestRedraw();
        }
    }

    public static PlayerCallState fullscreenVideo() {
        IncomingCall call = fullscreen();
        return call != null && call.playerId() != null ? incomingPlayer() : null;
    }

    public static IncomingCall fullscreen() {
        IncomingCall call = incoming();
        return videoRoute != null && videoRoute.revealed() && call != null
                && videoRoute.callId().equals(call.id()) ? call : null;
    }

    public static void receiveMaidInvitation(S2CMaidCallInvitationPacket packet) {
        if (!canAnswerMaid()) return;
        if (packet.invitation() != null) {
            if (maidInvitation != null) return;
            maidInvitation = packet.invitation();
        } else {
            if (maidInvitation == null || !maidInvitation.id().equals(packet.id())) return;
            MaidCallInvitation closed = maidInvitation;
            maidInvitation = null;
            if (maidAnswer == MaidCallInvitation.Decision.ACCEPT) {
                if (VoiceCallClient.completeInvitation(closed.id())) {
                    openMaidCall(closed);
                } else {
                    showMaidCallError();
                }
            }
            maidAnswer = null;
        }
        updateRoute(incoming());
        PhoneOverlay.requestRedraw();
    }

    private static void openMaidCall(MaidCallInvitation invitation) {
        if (invitation.mode() == MaidCallInvitation.Mode.VIDEO) {
            var page = new VideoCallPage(invitation.maidId(), invitation.displayName());
            if (PhoneOverlay.isPhoneEntered()) PhoneOverlay.openIncomingCallPage(page);
            else VoiceCallHud.suspendVideo(page);
        } else if (PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() instanceof ChatPage chat
                && chat.matchesMaid(invitation.maidId())) {
            chat.showCallTools();
            PhoneOverlay.openIncomingCallPage(new VideoCallPage(invitation.maidId(), invitation.displayName(), true));
        } else {
            PhoneOverlay.openIncomingCallPage(new ChatPage(invitation.maidId(), invitation.displayName()).showCallTools());
            PhoneOverlay.openIncomingCallPage(new VideoCallPage(invitation.maidId(), invitation.displayName(), true));
        }
    }

    private static boolean canAnswerMaid() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && NetworkRegistry.hasChannel(connection, C2SMaidCallAnswerPacket.TYPE.id())
                && NetworkRegistry.hasChannel(connection, S2CMaidCallInvitationPacket.TYPE.id());
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        PlayerCallState state = PlayerCallClient.snapshot();
        IncomingCall call = mc.player == null || mc.level == null ? null : incoming();
        if (call == null) {
            videoRoute = null;
            stopRinging();
            if (presented != null && state != null && mc.player != null && PlayerCallClient.available()
                    && state.callId().equals(presented) && state.phase() == PlayerCallState.Phase.CONNECTED
                    && state.recipient().uuid().equals(mc.player.getUUID())) {
                String name = state.caller().uuid().toString();
                var info = mc.getConnection().getPlayerInfo(state.caller().uuid());
                if (info != null) name = info.getProfile().getName();
                presented = null;
                var peer = state.caller().uuid();
                if (state.kind() == PlayerCallState.Kind.VIDEO && !PhoneOverlay.isPhoneEntered()) {
                    VoiceCallHud.suspendVideo(new VideoCallPage(peer, name));
                    return;
                }
                if (PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() instanceof ChatPage chat
                        && chat.matchesPlayer(peer)) {
                    chat.showCallTools();
                    PhoneOverlay.requestRedraw();
                } else {
                    PhoneOverlay.openIncomingCallPage(new ChatPage(peer, name).showCallTools());
                }
                PhoneOverlay.openIncomingCallPage(new VideoCallPage(peer, name, state.kind() == PlayerCallState.Kind.VOICE));
            } else if (state == null || state.phase() == PlayerCallState.Phase.ENDED) presented = null;
            return;
        }
        if (call.maid() != null) PhoneStatusBanner.prepareMaidAvatar(call.maid().maidId());
        if (!call.id().equals(ringing)) {
            stopRinging();
            ringing = call.id();
        }
        if (ticksUntilRing-- <= 0) {
            sound = SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BELL.value(), 1.0f, 1.0f);
            mc.getSoundManager().play(sound);
            ticksUntilRing = 40;
        }
    }

    public static void accept() {
        IncomingCall call = incoming();
        if (call == null) return;
        if (call.maid() != null) answerMaid(call.maid(), MaidCallInvitation.Decision.ACCEPT);
        else if (PlayerCallClient.accept()) presented = call.id();
    }

    public static void reject() {
        IncomingCall call = incoming();
        if (call == null) return;
        if (call.maid() != null) answerMaid(call.maid(), MaidCallInvitation.Decision.REJECT);
        else PlayerCallClient.reject();
    }

    private static void answerMaid(MaidCallInvitation invitation, MaidCallInvitation.Decision decision) {
        if (maidAnswer != null || !canAnswerMaid()) return;
        if (decision == MaidCallInvitation.Decision.ACCEPT
                && !VoiceCallClient.prepareInvitation(invitation.id(), invitation.maidId(), invitation.displayName())) {
            showMaidCallError();
            return;
        }
        maidAnswer = decision;
        PacketDistributor.sendToServer(new C2SMaidCallAnswerPacket(new MaidCallInvitation.Answer(invitation.id(), decision)));
        PhoneOverlay.requestRedraw();
    }

    private static void showMaidCallError() {
        var player = Minecraft.getInstance().player;
        String key = VoiceCallClient.errorKey();
        if (player != null && key != null) player.displayClientMessage(Component.translatable(key), true);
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
        maidInvitation = null;
        maidAnswer = null;
        videoRoute = null;
        VoiceCallHud.reset();
    }
}
