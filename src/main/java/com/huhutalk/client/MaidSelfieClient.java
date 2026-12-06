package com.huhutalk.client;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.network.GroupMediaPayloads.Capture;
import com.huhutalk.network.AgentTaskSelfiePayloads;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.MaidSelfieFraming;
import com.huhutalk.init.HuhuTalkSounds;
import com.huhutalk.network.S2CMaidFramedSelfiePacket;
import com.huhutalk.network.S2CMaidSelfiePacket;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;
import java.util.Arrays;

/**
 * 女仆自拍的客户端请求状态机。
 *
 * <p>网络层只登记<b>一项</b>有界、可过期、绑定当前连接/世界的请求。真正出图在
 * {@code ClientModEvents.RenderFrame.Pre} 调用的 {@link #onRenderFramePre} 里执行一次：
 * 先用当前世界按实体 ID 查找并交叉核对类型、UUID、stableId、存活状态与所在世界，
 * 再复用 {@link SelfieCameraTarget} 的同一离屏 FBO/截图/恢复路径。空闲时不渲染，
 * 玩家相机（前摄/后摄/确认页）活跃时明确失败，绝不与玩家取景/快门共用靶串帧。</p>
 */
public final class MaidSelfieClient {
    private static final Logger LOGGER = LoggerFactory.getLogger("huhutalk.maid_selfie");
    /** 请求从登记到出图的最长等待；过期即明确失败，不无限等待。 */
    private static final long REQUEST_TTL_MS = 5000L;

    private static Request pending;

    private MaidSelfieClient() {
    }

    /** 服务端请求：只做当前世界/实体校验和登记，不渲染。主线程调用。 */
    public static void onRequest(S2CMaidSelfiePacket packet) {
        if (packet == null) {
            return;
        }
        register(packet.stableId(), packet.entityId(), packet.entityUuid(),
                MaidSelfieFraming.PORTRAIT, 0);
    }

    /**
     * 带取景/滚转的服务端请求。未知取景标识明确失败，不静默替换为普通构图；
     * 滚转在客户端入口再次限制到 {@code +/-10}。其余校验与旧请求完全共用。
     */
    public static void onRequest(S2CMaidFramedSelfiePacket packet) {
        if (packet == null) {
            return;
        }
        MaidSelfieFraming framing = MaidSelfieFraming.fromId(packet.framing());
        if (framing == null) {
            notifyFailure(packet.stableId(), "gui.huhutalk.chat.selfie.failed");
            LOGGER.info("[HuhuTalk/Selfie] 收到未知取景标识，拒绝请求 stableId={} framing={}",
                    packet.stableId(), packet.framing());
            return;
        }
        register(packet.stableId(), packet.entityId(), packet.entityUuid(),
                framing, MaidSelfieFraming.clampRoll(packet.roll()));
    }

    public static void onGroupRequest(Capture capture) {
        register(capture.maid(), capture.entityId(), capture.entityUuid(), MaidSelfieFraming.PORTRAIT, 0, capture, null);
    }

    public static void onRequest(AgentTaskSelfiePayloads.Request request) {
        MaidSelfieFraming framing = MaidSelfieFraming.fromId(request.framing());
        if (framing != MaidSelfieFraming.SCENIC || pending != null) {
            rejectTask(request, framing != MaidSelfieFraming.SCENIC ? "invalid_framing" : "camera_pending");
            return;
        }
        register(request.maid(), request.entityId(), request.entityUuid(), framing, 0, null, request);
    }

    private static void register(String stableId, int entityId, UUID entityUuid,
                                 MaidSelfieFraming framing, int roll) {
        register(stableId, entityId, entityUuid, framing, roll, null, null);
    }

    private static void register(String stableId, int entityId, UUID entityUuid,
                                 MaidSelfieFraming framing, int roll, Capture groupCapture,
                                 AgentTaskSelfiePayloads.Request task) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            if (task != null) rejectTask(task, "world_missing");
            else if (groupCapture == null) notifyFailure(stableId, "gui.huhutalk.chat.selfie.entity_missing");
            else GroupMediaClient.sendCapture(groupCapture, null);
            return;
        }
        Entity entity = mc.level.getEntity(entityId);
        if (!isExpected(entity, stableId, entityUuid) || task != null && !ownedBy(entity, mc.player)) {
            if (task != null) rejectTask(task, entity == null ? "subject_untracked" : "subject_mismatch");
            else if (groupCapture == null) notifySubjectMissing(stableId, framing);
            else GroupMediaClient.sendCapture(groupCapture, null);
            return;
        }
        // 只登记一项请求：旧请求必须先兑现（明确失败），绝不静默丢弃后假装新请求成功。
        Request old = pending;
        if (old != null) {
            pending = null;
            fail(old, System.currentTimeMillis() > old.expiresAt
                    ? "gui.huhutalk.chat.selfie.timeout"
                    : "gui.huhutalk.chat.selfie.camera_busy");
        }
        pending = new Request(stableId, entityId, entityUuid,
                mc.level, mc.player, System.currentTimeMillis() + REQUEST_TTL_MS, framing, roll, groupCapture, task);
        LOGGER.info("[HuhuTalk/Selfie] 收到女仆自拍请求 stableId={} entityId={} framing={} roll={}",
                stableId, entityId, framing.id(), roll);
    }

    /** 渲染帧最早时机：若存在请求，验证后执行一次离屏拍摄。 */
    public static void onRenderFramePre(DeltaTracker deltaTracker) {
        Request request = pending;
        if (request == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (System.currentTimeMillis() > request.expiresAt) {
            pending = null;
            fail(request, "gui.huhutalk.chat.selfie.timeout");
            return;
        }
        boolean group = request.framing == MaidSelfieFraming.GROUP;
        boolean companions = request.framing == MaidSelfieFraming.MAIDS;
        if (mc.level == null || mc.player == null || mc.level != request.level
                || ((group || companions || request.groupCapture != null || request.task != null)
                    && mc.player != request.player)) {
            // 换世界/断线：请求绑定的是旧世界，绝不在新世界拍别的实体
            pending = null;
            fail(request, "gui.huhutalk.chat.selfie.world_changed");
            return;
        }
        if (mc.getCameraEntity() != mc.player) {
            pending = null;
            fail(request, "gui.huhutalk.chat.selfie.camera_busy");
            return;
        }
        Entity entity = request.level.getEntity(request.entityId);
        if (!isExpected(entity, request.stableId, request.entityUuid)
                || request.task != null && !ownedBy(entity, mc.player)) {
            pending = null;
            if (request.task != null) rejectTask(request.task, entity == null ? "subject_untracked" : "subject_mismatch");
            else if (request.groupCapture == null) notifySubjectMissing(request.stableId, request.framing);
            else GroupMediaClient.sendCapture(request.groupCapture, null);
            return;
        }
        double maxDistance = MaidSelfieFraming.GROUP_MAX_DISTANCE;
        if ((group || companions) && mc.player.distanceToSqr(entity) > maxDistance * maxDistance) {
            pending = null;
            notifyFailure(request.stableId, "gui.huhutalk.chat.selfie.group_too_far", true);
            return;
        }
        // 相机忙（前摄取景/后摄取景/确认页）或玩家已有抓图请求时，女仆请求明确失败，
        // 不共用靶、不消费玩家请求。
        if (SelfieCameraTarget.isRendering() || SelfieCameraTarget.isActive()
                || SelfieCameraTarget.hasPendingCapture() || PhoneOverlay.isCameraMode()) {
            pending = null;
            fail(request, "gui.huhutalk.chat.selfie.camera_busy");
            return;
        }

        pending = null;
        if (request.task != null) {
            String existing = ChatHistoryStorage.taskSelfieImage(request.stableId, request.task.event());
            if (existing != null && PhotoLibrary.readBytes(existing) != null) {
                taskReceipt(request.task, true);
                return;
            }
        }
        // RenderFrame.Pre 已在渲染线程上；这里立即拍一次，不经渲染层的 pending，
        // 因而不消费玩家快门请求、不更新玩家预览状态。
        byte[] png = SelfieCameraTarget.captureSubjectNow(entity, deltaTracker,
                request.framing, request.roll);
        onCaptured(request, png);
    }

    private static void onCaptured(Request request, byte[] png) {
        if (request.groupCapture != null) {
            GroupMediaClient.sendCapture(request.groupCapture, png);
            return;
        }
        if (png == null || png.length == 0) {
            if (request.task != null) {
                rejectTask(request.task, "capture_failed");
                return;
            }
            boolean group = isGroupPhoto(request.framing);
            notifyFailure(request.stableId, group ? "gui.huhutalk.chat.selfie.group_failed"
                    : "gui.huhutalk.chat.selfie.failed", group);
            return;
        }
        if (request.task != null) {
            String key = PhotoLibrary.saveToGallery(png);
            boolean stored = key != null && Arrays.equals(png, PhotoLibrary.readBytes(key))
                    && ChatHistoryStorage.appendTaskSelfie(request.stableId, request.task.event(), key);
            if (stored) {
                LOGGER.info("Private task selfie saved event={} request={} image={} bytes={}",
                        request.task.event(), request.task.request(), key, png.length);
                taskReceipt(request.task, true);
                showImage(request.stableId, key);
            } else {
                if (key != null) PhotoLibrary.deleteGallery(key);
                rejectTask(request.task, "image_or_chat_write_failed");
            }
            return;
        }
        String key = PhotoLibrary.persistChatImage(png);
        if (key == null) {
            // 写盘失败：不落历史、不显示假图/旧图，只给可翻译状态
            notifyFailure(request.stableId, "gui.huhutalk.chat.selfie.failed",
                    isGroupPhoto(request.framing));
            return;
        }
        // 独立女仆图片消息：沿用玩家发图的 image 字段与 ChatPage 恢复/绘制路径。
        ChatHistoryStorage.appendMessage(request.stableId, "", null, key, false, false);
        showImage(request.stableId, key);
        LOGGER.info("[HuhuTalk/Selfie] 女仆自拍已落盘 stableId={} key={}", request.stableId, key);
    }

    private static void showImage(String stableId, String key) {
        IPhonePage current = PhoneOverlay.getCurrentPage();
        if (current instanceof ChatPage chatPage
                && chatPage.matchesMaid(stableId)) {
            // 只追加图片气泡；不清输入、不清等待/断句状态，也不结束本轮聊天。
            chatPage.onReceiveSelfieImage(key);
            if (!PhoneOverlay.isVisible()
                    && !NotificationManager.preferences(NotificationManager.ContactType.MAID, stableId).muted()) {
                HuhuTalkSounds.playMsgReceiveOuter();
            }
        } else {
            NotificationManager.addUnread(stableId);
        }
    }

    private static boolean ownedBy(Entity entity, LocalPlayer owner) {
        return entity instanceof EntityMaid maid && maid.isOwnedBy(owner);
    }

    private static void taskReceipt(AgentTaskSelfiePayloads.Request task, boolean stored) {
        if (Minecraft.getInstance().getConnection() != null) {
            PacketDistributor.sendToServer(new AgentTaskSelfiePayloads.Receipt(task.request(), stored));
        }
    }

    private static void rejectTask(AgentTaskSelfiePayloads.Request task, String reason) {
        LOGGER.debug("Private task selfie unavailable event={} request={} reason={}", task.event(), task.request(), reason);
        taskReceipt(task, false);
    }

    /** 连接/世界重置：作废未兑现请求（不渲染、不落历史）。 */
    public static void onConnectionReset() {
        pending = null;
    }

    private static boolean isExpected(Entity entity, String stableId, UUID entityUuid) {
        return entity instanceof EntityMaid maid
                && maid.isAlive()
                && !maid.isRemoved()
                && maid.getUUID().equals(entityUuid)
                && maid instanceof StableIdProvider provider
                && stableId.equals(provider.getStableId());
    }

    private static void notifyFailure(String stableId, String translationKey) {
        notifyFailure(stableId, translationKey, false);
    }

    private static void fail(Request request, String translationKey) {
        if (request.task != null) rejectTask(request.task, translationKey);
        else if (request.groupCapture == null) notifyFailure(request.stableId, translationKey);
        else GroupMediaClient.sendCapture(request.groupCapture, null);
    }

    private static boolean isGroupPhoto(MaidSelfieFraming framing) {
        return framing == MaidSelfieFraming.GROUP || framing == MaidSelfieFraming.MAIDS;
    }

    private static void notifySubjectMissing(String stableId, MaidSelfieFraming framing) {
        boolean group = isGroupPhoto(framing);
        notifyFailure(stableId, group ? "gui.huhutalk.chat.selfie.group_subject_missing"
                : "gui.huhutalk.chat.selfie.entity_missing", group);
    }

    private static void notifyFailure(String stableId, String translationKey, boolean saveInChat) {
        String text = PhoneText.tr(translationKey);
        if (saveInChat) {
            ChatHistoryStorage.appendMessage(stableId, text, false, true);
        }
        IPhonePage current = PhoneOverlay.getCurrentPage();
        if (current instanceof ChatPage chatPage && chatPage.matchesMaid(stableId)) {
            chatPage.onSelfieNotice(text);
        } else if (saveInChat) {
            NotificationManager.addUnread(stableId);
        }
        // 手机屏内短提示：即使当前不在聊天页或页面刚被盖住也能看到结果
        PhoneOverlay.showBubble(text);
    }

    /**
     * 服务端自拍资格核对失败（跨维度/无手机/归属变更等）的固定键入口。
     * 只复用独立自拍提示，不进入普通聊天错误/回复通路，不触碰等待、输入或断句状态。
     */
    public static void onServerUnavailable(String stableId) {
        notifyFailure(stableId, "message.huhutalk.chat.selfie_unavailable");
    }

    private static final class Request {
        private final String stableId;
        private final int entityId;
        private final UUID entityUuid;
        private final ClientLevel level;
        private final LocalPlayer player;
        private final long expiresAt;
        private final MaidSelfieFraming framing;
        private final int roll;
        private final Capture groupCapture;
        private final AgentTaskSelfiePayloads.Request task;

        private Request(String stableId, int entityId, UUID entityUuid,
                        ClientLevel level, LocalPlayer player, long expiresAt,
                        MaidSelfieFraming framing, int roll, Capture groupCapture, AgentTaskSelfiePayloads.Request task) {
            this.stableId = stableId;
            this.entityId = entityId;
            this.entityUuid = entityUuid;
            this.level = level;
            this.player = player;
            this.expiresAt = expiresAt;
            this.framing = framing;
            this.roll = roll;
            this.groupCapture = groupCapture;
            this.task = task;
        }
    }
}
