package com.huhutalk.client;

import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.common.voice.MaidSelfieFraming;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.integration.maid.client.MaidSelfieClientHooks;
import com.huhutalk.network.AgentTaskSelfiePayloads;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.mojang.logging.LogUtils;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;

public final class MaidSelfieClient {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long TTL_NANOS = 5_000_000_000L;
    private static Pending pending;
    private static FramedCapture framedCapture;

    public static void receive(com.huhutalk.network.S2CMaidFramedSelfiePacket packet) {
        var mc = Minecraft.getInstance();
        if (pending != null || mc.getConnection() == null || mc.level == null || mc.player == null
                || mc.getCameraEntity() != mc.player || PhoneOverlay.isCameraMode()
                || !MaidModPresence.isLoaded() || !packet.owner().equals(mc.player.getUUID())) return;
        if (framedCapture != null && framedCapture.connection() == mc.getConnection()
                && framedCapture.level() == mc.level && System.nanoTime() - framedCapture.deadline() < 0) return;
        var framing = MaidSelfieFraming.fromId(packet.framing());
        var subject = mc.level.getEntity(packet.entityId());
        if (framing == null || !validFramed(packet, framing, subject, mc.player)) return;
        framedCapture = new FramedCapture(packet, framing, mc.getConnection(), mc.level, mc.player, subject,
                mc.options.getCameraType(), System.nanoTime() + TTL_NANOS);
    }

    private static boolean validFramed(com.huhutalk.network.S2CMaidFramedSelfiePacket packet,
                                       MaidSelfieFraming framing, Entity subject, LocalPlayer owner) {
        double range = MaidSelfieFraming.GROUP_MAX_DISTANCE;
        return MaidSelfieClientHooks.matches(subject, owner, packet.maid(), packet.entityUuid())
                && (!framing.isGroupPhoto() || subject.distanceToSqr(owner) <= range * range)
                && (!packet.farm() || framing == MaidSelfieFraming.GROUP && MaidSelfieFraming.nearFarmland(subject));
    }

    private static void renderFramed(float partialTick) {
        var capture = framedCapture;
        framedCapture = null;
        if (capture == null) return;
        var mc = Minecraft.getInstance();
        var packet = capture.packet();
        if (mc.getConnection() != capture.connection() || !capture.connection().getConnection().isConnected()
                || mc.level != capture.level() || mc.player != capture.player() || mc.getCameraEntity() != mc.player
                || mc.options.getCameraType() != capture.cameraType() || PhoneOverlay.isCameraMode()
                || System.nanoTime() - capture.deadline() >= 0
                || mc.level.getEntity(packet.entityId()) != capture.subject()
                || !validFramed(packet, capture.framing(), capture.subject(), mc.player)) return;
        byte[] png = SelfieCameraTarget.captureFramedNow(capture.subject(), partialTick, capture.framing(), packet.roll());
        if (png == null || png.length == 0) {
            notifyFramedFailure(packet.maid(), capture.framing().isGroupPhoto());
            return;
        }
        String image = PhotoLibrary.persistChatImage(png);
        if (image == null || !ChatHistoryStorage.appendFramedSelfie(packet.maid(), image)) {
            notifyFramedFailure(packet.maid(), false);
            return;
        }
        display(packet.maid(), image);
    }

    private static void notifyFramedFailure(String maid, boolean group) {
        var message = net.minecraft.network.chat.Component.translatable(group
                ? "gui.huhutalk.chat.selfie.group_failed" : "gui.huhutalk.chat.selfie.failed");
        if (PhoneOverlay.getCurrentPage() instanceof ChatPage page && page.matchesMaid(maid)
                && PhoneOverlay.isVisible()) {
            page.onSelfieNotice(message.getString());
        } else if (Minecraft.getInstance().player != null) {
            Minecraft.getInstance().player.displayClientMessage(message, false);
        }
    }

    private record FramedCapture(com.huhutalk.network.S2CMaidFramedSelfiePacket packet, MaidSelfieFraming framing,
                                 ClientPacketListener connection, ClientLevel level, LocalPlayer player, Entity subject,
                                 net.minecraft.client.CameraType cameraType, long deadline) {}

    private MaidSelfieClient() {}

    public static void receive(AgentTaskSelfiePayloads.Request request) {
        Minecraft mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        if (connection == null) return;
        if (pending != null && pending.connection() == connection
                && pending.request().request().equals(request.request())) return;
        if (pending != null || mc.level == null || mc.player == null
                || !MaidModPresence.isLoaded() || !MaidSelfieFraming.SCENIC.id().equals(request.framing())) {
            fail(request, "request_unavailable");
            return;
        }
        Entity subject = mc.level.getEntity(request.entityId());
        if (!MaidSelfieClientHooks.matches(subject, mc.player, request)) {
            fail(request, "subject_mismatch");
            return;
        }
        pending = new Pending(request, connection, mc.level, mc.player, subject, System.nanoTime() + TTL_NANOS);
    }

    public static void onRenderFramePre(float partialTick) {
        Pending capture = pending;
        if (capture == null) {
            renderFramed(partialTick);
            return;
        }
        framedCapture = null;
        pending = null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.getConnection() != capture.connection()) return;
        var request = capture.request();
        if (mc.level != capture.level() || mc.player != capture.player()
                || System.nanoTime() - capture.deadline() >= 0) {
            fail(request, "world_changed_or_expired");
            return;
        }
        Entity subject = mc.level.getEntity(request.entityId());
        if (subject != capture.subject() || !MaidSelfieClientHooks.matches(subject, mc.player, request)) {
            fail(request, "subject_mismatch");
            return;
        }
        String existing = ChatHistoryStorage.taskSelfieImage(request.maid(), request.event());
        if (existing != null && PhotoLibrary.readBytes(existing) != null) {
            receipt(request, true);
            return;
        }
        byte[] png = PhoneOverlay.isCameraMode() ? null : SelfieCameraTarget.captureSubjectNow(subject, partialTick);
        if (png == null || png.length == 0) {
            fail(request, "camera_unavailable");
            return;
        }
        String image = PhotoLibrary.saveToGallery(png);
        if (image == null || !Arrays.equals(png, PhotoLibrary.readBytes(image))
                || !ChatHistoryStorage.appendTaskSelfie(request.maid(), request.event(), image)) {
            if (image != null) PhotoLibrary.deleteGallery(image);
            fail(request, "image_or_chat_write_failed");
            return;
        }
        receipt(request, true);
        display(request.maid(), image);
    }

    private static void display(String maid, String image) {
        if (PhoneOverlay.getCurrentPage() instanceof ChatPage page && page.matchesMaid(maid)) {
            page.onReceiveSelfieImage(image);
            if (PhoneOverlay.isVisible()) return;
        }
        NotificationManager.addUnread(maid);
    }

    private static void fail(AgentTaskSelfiePayloads.Request request, String reason) {
        LOGGER.debug("Private task selfie failed event={} request={} reason={}", request.event(), request.request(), reason);
        receipt(request, false);
    }

    private static void receipt(AgentTaskSelfiePayloads.Request request, boolean stored) {
        PacketDistributor.sendToServer(new AgentTaskSelfiePayloads.Receipt(request.request(), stored));
    }

    private record Pending(AgentTaskSelfiePayloads.Request request, ClientPacketListener connection,
                           ClientLevel level, LocalPlayer player, Entity subject, long deadline) {}
}
