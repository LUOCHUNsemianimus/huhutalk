package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.client.render.CallIcon;
import com.huhutalk.client.render.MaidCallVideoView;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.voice.MaidCallInvitation;
import com.huhutalk.common.voice.VoiceCallState;
import com.huhutalk.network.C2SMaidCallAnswerPacket;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.phone.PhoneOverlay;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

public final class MaidCallPage extends PhonePage {
    private static MaidCallInvitation incoming;
    private static UUID opened;
    private static boolean videoSession;

    private final String maid;
    private final String name;
    private String previousStatus = "";
    private long previousSecond = -1;
    private boolean playerRear;
    private int hovered = -1;

    public boolean playerRearCamera() { return playerRear; }

    private enum Control {
        VOICE("voice"), VIDEO("video"), ACCEPT("accept"), REJECT("reject"),
        MUTE("mute"), UNMUTE("unmute"), SPEAKER_OFF("speaker_off"), SPEAKER_ON("speaker_on"),
        INTERRUPT("interrupt"), CAMERA("camera"), MINIMIZE("minimize"), END("end");
        final String key;
        Control(String key) { this.key = key; }
    }

    MaidCallPage(String maid, String name) {
        this.maid = maid;
        this.name = name;
    }

    public String callMaidId() { return maid; }
    public boolean isVoiceCall() { return !videoSession; }

    static String connectedVideoCallId(String maidId) {
        return videoSession && maidId.equals(VoiceCallClient.maidId())
                ? VoiceCallClient.connectedCallId() : null;
    }

    private static String label(String key) { return PhoneText.tr("gui.huhutalk.maid_call." + key); }

    public static void receive(S2CMaidCallInvitationPacket packet) {
        if (packet.invitation() == null) {
            if (incoming != null && incoming.id().equals(packet.id())) incoming = null;
            VoiceCallClient.completeInvitation(packet.id());
        } else if (incoming == null || !incoming.id().equals(packet.id())) {
            incoming = packet.invitation();
            var player = Minecraft.getInstance().player;
            if (player != null && !HuhuTalkClientSettings.isDndEnabled()) {
                player.displayClientMessage(Component.translatable(
                        "gui.huhutalk.maid_call.incoming_notice", incoming.displayName()), true);
            }
        }
        PhoneOverlay.requestRedraw();
    }

    public static void resetIncoming() {
        incoming = null;
        opened = null;
        videoSession = false;
    }

    public static void tick() {
        var mc = Minecraft.getInstance();
        if (incoming != null && !incoming.id().equals(opened) && !HuhuTalkClientSettings.isDndEnabled()
                && mc.screen == null && !PhoneOverlay.isCameraMode() && PhoneOverlay.isVisible()) {
            opened = incoming.id();
            if (!(PhoneOverlay.getCurrentPage() instanceof MaidCallPage page && page.maid.equals(incoming.maidId()))) {
                PhoneOverlay.pushPage(new MaidCallPage(incoming.maidId(), incoming.displayName()));
            }
        }
        if (PhoneOverlay.getCurrentPage() instanceof MaidCallPage page) {
            long seconds = VoiceCallClient.elapsedMillis() / 1000;
            String status = page.status();
            if (seconds != page.previousSecond || !status.equals(page.previousStatus)) {
                page.previousSecond = seconds;
                page.previousStatus = status;
                PhoneOverlay.requestRedraw();
            }
        }
    }

    private boolean ownsCall() { return VoiceCallClient.isActive() && maid.equals(VoiceCallClient.maidId()); }
    private boolean offered() { return incoming != null && maid.equals(incoming.maidId()); }

    private List<Control> controls() {
        if (offered() && !VoiceCallClient.isActive()) return List.of(Control.ACCEPT, Control.REJECT);
        if (!ownsCall()) return VoiceCallClient.isActive() ? List.of() : List.of(Control.VOICE, Control.VIDEO);
        var mic = VoiceCallClient.muted() ? Control.UNMUTE : Control.MUTE;
        var sound = VoiceCallClient.isPlaybackMuted() ? Control.SPEAKER_ON : Control.SPEAKER_OFF;
        var phase = VoiceCallClient.phase();
        if (phase == null) return List.of(Control.END);
        var buttons = new java.util.ArrayList<>(List.of(mic, sound));
        if (phase != VoiceCallState.Phase.LISTENING) buttons.add(Control.INTERRUPT);
        if (videoSession) buttons.add(Control.CAMERA);
        buttons.addAll(List.of(Control.MINIMIZE, Control.END));
        return buttons;
    }

    private String status() {
        if (offered() && !ownsCall()) return label(incoming.mode() == MaidCallInvitation.Mode.VIDEO
                ? "incoming_video" : "incoming_voice");
        if (!ownsCall() && VoiceCallClient.isActive()) return label("busy");
        String error = VoiceCallClient.localizedErrorKey();
        return PhoneText.tr(error == null ? VoiceCallClient.statusKey() : error);
    }

    @Override protected String title() { return name; }
    private int row() { return PhoneText.px(24); }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        var controls = controls();
        int top = h - ((controls.size() + 1) / 2) * row();
        int pictureHeight = Math.max(0, top - 2 * row());
        int pictureWidth = Math.min(w, pictureHeight * 2 / 3);
        boolean video = !isVoiceCall() && ownsCall() && MaidCallVideoView.drawMaid(this, graphics,
                x + (w - pictureWidth) / 2, y + row(), pictureWidth, pictureHeight);
        var texture = video ? null : MaidAvatarManager.getOrLoadTexture(maid);
        if (texture != null && pictureHeight > 0) {
            int side = Math.min(top - 2 * row(), w / 2);
            int[] dim = MaidAvatarManager.getTextureSize(maid);
            PhoneImages.drawCover(graphics, texture, x + (w - side) / 2, y + row(), side, side, dim[0], dim[1]);
        }
        if (!isVoiceCall() && ownsCall() && pictureHeight > 0) {
            int previewH = Math.min(pictureHeight / 2, w / 2);
            int previewW = previewH * 2 / 3;
            MaidCallVideoView.drawLocal(this, graphics, x + w - previewW - 3, y + row() + 3, previewW, previewH);
        }
        float scale = PhoneText.scale(0.85f);
        String status = PhoneText.truncate(font(), status(), w - 4, scale);
        PhoneText.drawCenteredIn(graphics, font(), status, x, y + top - row(), w, row(), colors().textPrimary(), scale);
        if (ownsCall() && VoiceCallClient.connectedCallId() != null) {
            long seconds = VoiceCallClient.elapsedMillis() / 1000;
            PhoneText.drawCenteredIn(graphics, font(), String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60),
                    x, y, w, row(), colors().textSecondary(), scale);
        }
        for (int i = 0; i < controls.size(); i++) {
            var control = controls.get(i);
            int left = x + i % 2 * (w / 2);
            int buttonTop = y + top + i / 2 * row();
            int color = switch (control) {
                case ACCEPT -> CallIcon.ANSWER_BACKGROUND;
                case END, REJECT -> CallIcon.HANGUP_BACKGROUND;
                default -> 0xFF464655;
            };
            CallIcon.drawBackground(graphics, left + 2, buttonTop + 2, w / 2 - 4, row() - 4, color);
            icon(control).drawWithLabel(graphics, font(), label(control.key), left + 2, buttonTop + 2,
                    w / 2 - 4, row() - 4, 0xFFFFFFFF, scale);
        }
        if (hovered >= 0 && hovered < controls.size()) {
            String text = label(controls.get(hovered).key);
            int pane = Math.min(w - 4, PhoneText.width(font(), text, scale) + 8);
            int tooltipY = y + top + hovered / 2 * row() - row();
            int left = hovered % 2 == 0 ? x + 2 : x + w - pane - 2;
            PhoneShapes.fillRoundedRect(graphics, left, tooltipY, pane, row() - 2, 4, 0xF0242228);
            PhoneText.drawCenteredIn(graphics, font(), PhoneText.truncate(font(), text, pane - 4, scale),
                    left, tooltipY, pane, row() - 2, 0xFFFFFFFF, scale);
        }
    }

    private static CallIcon icon(Control control) {
        return switch (control) {
            case VOICE, ACCEPT -> CallIcon.ANSWER;
            case END, REJECT -> CallIcon.HANGUP;
            case INTERRUPT -> CallIcon.INTERRUPT;
            case MUTE -> CallIcon.MIC;
            case UNMUTE -> CallIcon.MIC_MUTED;
            case SPEAKER_OFF -> CallIcon.SPEAKER;
            case SPEAKER_ON -> CallIcon.SPEAKER_MUTED;
            case MINIMIZE -> CallIcon.MINIMIZE;
            case CAMERA -> CallIcon.FLIP;
            case VIDEO -> CallIcon.VIDEO;
        };
    }

    @Override public void mouseMoved(double x, double y) {
        int next = controlAt(x, y - contentTop(), controls());
        if (next != hovered) {
            hovered = next;
            PhoneOverlay.requestRedraw();
        }
    }

    private int controlAt(double x, double y, List<Control> controls) {
        int top = contentViewHeight() - ((controls.size() + 1) / 2) * row();
        if (x < 0 || x >= width() || y < top || y >= contentViewHeight()) return -1;
        int index = (int) ((y - top) / row()) * 2 + (x >= width() / 2 ? 1 : 0);
        return index < controls.size() ? index : -1;
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || x < 0 || x >= width()) return false;
        var controls = controls();
        int index = controlAt(x, y, controls);
        if (index < 0) return false;
        switch (controls.get(index)) {
            case VOICE, VIDEO -> {
                if (VoiceCallClient.dial(maid, name)) videoSession = controls.get(index) == Control.VIDEO;
            }
            case ACCEPT, REJECT -> {
                var offer = incoming;
                if (offer == null || !maid.equals(offer.maidId())) return false;
                boolean accept = controls.get(index) == Control.ACCEPT;
                if (accept && !VoiceCallClient.prepareInvitation(offer.id(), maid, name)) break;
                if (accept) videoSession = offer.mode() == MaidCallInvitation.Mode.VIDEO;
                var decision = accept ? MaidCallInvitation.Decision.ACCEPT : MaidCallInvitation.Decision.REJECT;
                PacketDistributor.sendToServer(new C2SMaidCallAnswerPacket(new MaidCallInvitation.Answer(offer.id(), decision)));
                incoming = null;
            }
            case MUTE, UNMUTE -> VoiceCallClient.toggleMute();
            case SPEAKER_OFF, SPEAKER_ON -> VoiceCallClient.togglePlaybackMute();
            case INTERRUPT -> VoiceCallClient.interrupt();
            case CAMERA -> playerRear = !playerRear;
            case MINIMIZE -> PhoneOverlay.popPage();
            case END -> VoiceCallClient.hangup();
        }
        PhoneOverlay.requestRedraw();
        return true;
    }
}
