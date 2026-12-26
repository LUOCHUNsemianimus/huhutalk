package com.huhutalk.client.network;

import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.ServerFeaturePayloads;
import com.huhutalk.network.ServerFeaturePayloads.FeatureQuery;
import com.huhutalk.network.ServerFeaturePayloads.FeatureReply;
import com.huhutalk.network.transport.PacketTransport;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;

import java.util.UUID;

public final class ServerFeatureClient {
    private static final FeatureState STATE = new FeatureState();

    private ServerFeatureClient() {}

    private static Connection activeConnection() {
        var listener = Minecraft.getInstance().getConnection();
        return listener == null ? null : listener.getConnection();
    }

    public static boolean groupSpaceForward() {
        return supports(ServerFeaturePayloads.GROUP_SPACE_FORWARD);
    }

    public static boolean maidSpaceForward() {
        return supports(ServerFeaturePayloads.MAID_SPACE_FORWARD);
    }

    public static boolean imageVision() {
        return supports(ServerFeaturePayloads.GROUP_IMAGE_VISION);
    }

    public static boolean groupQuickSetup() {
        return supports(ServerFeaturePayloads.GROUP_QUICK_SETUP);
    }

    public static boolean socialSettings() {
        return supports(ServerFeaturePayloads.SOCIAL_SETTINGS);
    }

    public static UUID maidDirectorySession() {
        return supports(ServerFeaturePayloads.ASK_AI_MAID_DIRECTORY) ? STATE.sessionNonce : null;
    }

    public static void queryReminderSupport() {
        supports(ServerFeaturePayloads.GROUP_REMINDER);
    }

    static void queryVideoCameraSupport() {
        supports(ServerFeaturePayloads.MAID_VIDEO_CAMERA);
    }

    public static boolean supportsGroupPaymentDeepSeek() {
        return supports(ServerFeaturePayloads.GROUP_PAYMENT_DEEPSEEK);
    }

    public static boolean supportsMaidVoiceUpload() {
        return supports(ServerFeaturePayloads.MAID_VOICE_UPLOAD);
    }

    private static boolean supports(int feature) {
        var active = activeConnection();
        STATE.useConnection(active);
        if (active == null || !active.isConnected() || !PacketTransport.supports(active)) return false;
        var nonce = STATE.beginQuery();
        if (nonce != null) PacketTransport.sendToServer(new FeatureQuery(nonce));
        return STATE.supports(feature);
    }

    static void receive(FeatureReply reply) {
        var active = activeConnection();
        if (active == null || !active.isConnected()) return;
        STATE.useConnection(active);
        boolean wasSelfieReady = STATE.supports(ServerFeaturePayloads.MAID_FRAMED_SELFIE);
        boolean quickSetupBefore = STATE.supports(ServerFeaturePayloads.GROUP_QUICK_SETUP);
        boolean wasReminderReady = STATE.supports(ServerFeaturePayloads.GROUP_REMINDER);
        boolean wasForwardReady = STATE.supports(ServerFeaturePayloads.GROUP_SPACE_FORWARD);
        boolean wasMaidForwardReady = STATE.supports(ServerFeaturePayloads.MAID_SPACE_FORWARD);
        boolean wasCameraReady = STATE.supports(ServerFeaturePayloads.MAID_VIDEO_CAMERA);
        boolean deepSeekBefore = STATE.supports(ServerFeaturePayloads.GROUP_PAYMENT_DEEPSEEK);
        boolean imageVision = STATE.receive(active, reply.nonce(), reply.features());
        if (!wasCameraReady && STATE.supports(ServerFeaturePayloads.MAID_VIDEO_CAMERA)
                && MaidModPresence.isLoaded()) {
            PacketTransport.sendToServer(new ServerFeaturePayloads.VideoCameraReady(STATE.sessionNonce));
        }
        if (!wasSelfieReady && STATE.supports(ServerFeaturePayloads.MAID_FRAMED_SELFIE)) {
            PacketTransport.sendToServer(new ServerFeaturePayloads.FramedSelfieReady());
        }
        if (!wasReminderReady && STATE.supports(ServerFeaturePayloads.GROUP_REMINDER)) {
            PacketTransport.sendToServer(new ServerFeaturePayloads.ReminderReady());
        }
        if (!wasForwardReady && STATE.supports(ServerFeaturePayloads.GROUP_SPACE_FORWARD)) {
            PacketTransport.sendToServer(new com.huhutalk.network.GroupSpaceForwardPayloads.Ready());
            PhoneOverlay.requestRedraw();
        }
        if (!wasMaidForwardReady && STATE.supports(ServerFeaturePayloads.MAID_SPACE_FORWARD)) {
            PacketTransport.sendToServer(new com.huhutalk.network.MaidSpaceForwardPayloads.Ready());
            PhoneOverlay.requestRedraw();
        }
        if (imageVision || deepSeekBefore != STATE.supports(ServerFeaturePayloads.GROUP_PAYMENT_DEEPSEEK)
                || quickSetupBefore != STATE.supports(ServerFeaturePayloads.GROUP_QUICK_SETUP)) {
            PhoneOverlay.requestRedraw();
        }
    }

    static final class FeatureState {
        private Object connection;
        private UUID pendingNonce;
        private UUID sessionNonce;
        private boolean queried;
        private int features;

        void useConnection(Object active) {
            if (active == connection) return;
            connection = active;
            pendingNonce = null;
            sessionNonce = null;
            queried = false;
            features = 0;
        }

        UUID beginQuery() {
            if (connection == null || queried) return null;
            queried = true;
            pendingNonce = UUID.randomUUID();
            return pendingNonce;
        }

        boolean receive(Object active, UUID nonce, int features) {
            if (active != connection || pendingNonce == null || !pendingNonce.equals(nonce)) return false;
            pendingNonce = null;
            sessionNonce = nonce;
            this.features = features;
            return imageVision();
        }

        boolean imageVision() {
            return supports(ServerFeaturePayloads.GROUP_IMAGE_VISION);
        }

        boolean supports(int feature) {
            return (features & feature) != 0;
        }
    }
}
