package com.huhutalk.core.voice;

import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.space.SpaceService;


import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.network.MaidCallHistoryPayloads;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.voice.MaidCallInvitation;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.network.C2SMaidCallAnswerPacket;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import com.huhutalk.common.voice.VideoCameraAngles;
import com.huhutalk.common.voice.MaidVideoCalibration;
import com.huhutalk.network.S2CVideoCameraAnglesPacket;
import com.huhutalk.network.ServerFeaturePayloads;
import com.huhutalk.network.S2CMaidVideoCameraFacingPacket;
import com.huhutalk.common.voice.VoiceCallState;
import com.huhutalk.common.voice.VoiceCallText;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveTurnContext;
import com.huhutalk.core.chat.MaidChatHandler;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.chat.PhoneChatSourceController;
import com.huhutalk.network.S2CVoiceCallPacket;
import com.huhutalk.network.S2CVoiceCallCuesPacket;
import com.huhutalk.common.voice.VoiceCallCues;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import com.huhutalk.network.transport.PacketDistributor;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 服务端主线程的实时语音通话状态机。
 *
 * <p>每玩家 1 通、每女仆 1 通、全服最多 {@value #MAX_CALLS} 通。callId 只由服务器生成；
 * 客户端 dial nonce 只用于同一次拨号的幂等。首版自动分轮半双工：一个 TRANSCRIPT 进入
 * THINKING，LLM 回复后按 {@link VoiceCallText} 分块依次 SYNTHESIZING/SPEAKING，
 * 每块等客户端同 turn/part 的 PLAYED 才推进下一块或回到 LISTENING。</p>
 *
 * <p>所有状态只在服务端主线程读写；异步合成完成通过 {@code server.execute} 投递回主线程，
 * 并在投递后重新核对 call/turn/part/future 活跃性。中断/挂断/停服先清 future 字段再
 * cancel，避免取消回调同步修改 Map 造成重入。</p>
 */
public final class VoiceCallService {

    public static final int MAX_CALLS = 64;
    public static final int HEARTBEAT_TIMEOUT_TICKS = 20 * 20;
    public static final int THINKING_TIMEOUT_TICKS = 120 * 20;
    public static final int SYNTHESIS_TIMEOUT_TICKS = 90 * 20;
    public static final int MIN_SPEAKING_TIMEOUT_TICKS = 30 * 20;
    public static final int SPEAKING_GRACE_TICKS = 15 * 20;
    public static final int VALIDATION_INTERVAL_TICKS = 20;

    private static final Map<MinecraftServer, State> STATES = new HashMap<>();

    private VoiceCallService() {
    }

    /** 稳定回调令牌：callId + 它所属的对话 turn。旧 turn 的回调必须被忽略。 */
    public record CallToken(UUID callId, int turn) {
        public CallToken {
            Objects.requireNonNull(callId, "callId");
            if (turn < 1) {
                throw new IllegalArgumentException("turn must be positive");
            }
        }
    }

    public enum PhoneTextStatus { ACCEPTED, QUEUE_FULL, NO_VIDEO }

    public static PhoneTextStatus submitPhoneText(ServerPlayer player, EntityMaid maid, String maidId,
                                                   String text, UUID requestId, String quoteId) {
        MinecraftServer server = player.getServer();
        if (server == null || player.connection == null || !server.isSameThread()
                || !isCurrentPlayer(server, player)) {
            return PhoneTextStatus.NO_VIDEO;
        }
        State state = STATES.get(server);
        Call call = state == null ? null : state.byPlayer.get(player.getUUID());
        if (call == null || !call.videoSession || call.maidAtDial != maid
                || !call.maidStableId.equals(maidId) || state.byMaid.get(maidId) != call
                || maid.getServer() != server || maidPermission(player, maid) != null) {
            return PhoneTextStatus.NO_VIDEO;
        }
        var receipt = ArchiveService.recordVideoCallText(server, player, maid, maidId, text,
                requestId, quoteId, !call.phoneText.isFull());
        if (receipt == null) return PhoneTextStatus.QUEUE_FULL;
        if (receipt.created()) {
            call.phoneText.add(new PhoneText(text, receipt.turn(), receipt.quote()));
        }
        if (requestId != null) {
            PacketDistributor.sendToPlayer(player, new com.huhutalk.network.S2CMaidChatSentPacket(
                    maidId, requestId, receipt.turn().playerMessageId(), receipt.original().text()));
        }
        if (receipt.created()) dispatchPhoneText(state, player, call);
        return PhoneTextStatus.ACCEPTED;
    }

    public static boolean hasActiveCallForMaid(MinecraftServer server, String maidId) {
        State state = STATES.get(server);
        return state != null && state.byMaid.containsKey(maidId);
    }

    /** 网络层入口。<b>必须在服务端主线程调用。</b> */
    public static void handle(ServerPlayer player, VoiceCallProtocol.Request request) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(request, "request");
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            server.execute(() -> handle(player, request));
            return;
        }
        if (!isCurrentPlayer(server, player)) {
            return;
        }
        State state = STATES.computeIfAbsent(server, State::new);
        try {
            switch (request.op()) {
                case DIAL -> dial(state, player, request);
                case HEARTBEAT -> heartbeat(state, player, request);
                case TRANSCRIPT -> transcript(state, player, request);
                case MUTE -> mute(state, player, request);
                case PLAYED -> played(state, player, request);
                case INTERRUPT -> interrupt(state, player, request);
                case HANGUP -> hangup(state, player, request);
            }
        } catch (RuntimeException exception) {
            // 不把异常内容/堆栈/内部状态发给客户端。
            HuhuTalk.LOGGER.error("[HuhuTalk] unexpected voice call failure for {}",
                    player.getUUID());
            sendError(player, request.dialNonce(), request.callId(),
                    request.maidStableId(), VoiceCallProtocol.ErrorCode.INTERNAL);
        }
    }

    /**
     * 回调/状态机用的活跃判断。只有仍停留在 THINKING 的当前轮才允许 LLM 回调写历史、
     * 执行工具或交付语音；超时/失败回到 LISTENING 后迟到的回调一律失效。
     * 非主线程或已释放返回 false。
     */
    public static boolean isActive(CallToken token) {
        Call call = findCall(token);
        if (call == null) {
            return false;
        }
        State state = currentState(call);
        return state != null && state.server.isSameThread()
                && call.turn == token.turn()
                && call.phase == VoiceCallState.Phase.THINKING;
    }

    public static void setVideoCameraMode(ServerPlayer player, UUID callId, int revision, boolean enabled) {
        MinecraftServer server = player.getServer();
        if (server == null || !server.isSameThread() || !isCurrentPlayer(server, player)) return;
        State state = STATES.get(server);
        Call call = state == null ? null : state.byPlayer.get(player.getUUID());
        if (call == null || call.connection != player || !call.callId.equals(callId) || revision <= call.cameraRevision) return;
        call.cameraRevision = revision;
        call.videoCameraEnabled = enabled;
        call.videoSession |= enabled;
        call.cameraAngles = VideoCameraAngles.ZERO;
        call.maidRearCamera = false;
    }

    private static Call videoCameraCall(CallToken token, ServerPlayer player) {
        Call call = currentTurn(token, player);
        if (call == null || !call.videoCameraEnabled) return null;
        EntityMaid maid = MaidStableIdHelper.findMaid(player.getServer(), call.maidStableId);
        if (maid == null || !maid.isAlive() || !maid.isOwnedBy(player) || !PhoneHelper.hasPhone(maid)) return null;
        return call;
    }

    private static Call currentTurn(CallToken token, ServerPlayer player) {
        if (player == null || token == null) return null;
        MinecraftServer server = player.getServer();
        if (server == null || !server.isSameThread() || !isCurrentPlayer(server, player)) return null;
        State state = STATES.get(server);
        Call call = state == null ? null : state.byPlayer.get(player.getUUID());
        if (call == null || state.byCallId.get(token.callId()) != call || call.turn != token.turn()
                || call.phase != VoiceCallState.Phase.THINKING) return null;
        return call;
    }

    /** Recheck the authenticated participant and the current turn before reading private facts. */
    public static boolean isCurrentVideoTurn(CallToken token, ServerPlayer player, String maidId) {
        Call call = currentTurn(token, player);
        return call != null && call.videoSession && call.maidStableId.equals(maidId);
    }

    public static boolean isVideoCall(CallToken token, ServerPlayer player) {
        return videoCameraCall(token, player) != null;
    }

    public static boolean hasVideoCamera(CallToken token, ServerPlayer player) {
        return hasVideoCameraAngles(token, player) || hasVideoCameraFacing(token, player);
    }

    private static boolean hasVideoCameraAngles(CallToken token, ServerPlayer player) {
        Call call = videoCameraCall(token, player);
        if (call == null || !ServerFeaturePayloads.supportsVideoCamera(player)) return false;
        EntityMaid maid = MaidStableIdHelper.findMaid(player.getServer(), call.maidStableId);
        return maid != null && MaidVideoCalibration.usesSharedWineFoxPose(maid.getModelId());
    }

    public static boolean hasVideoCameraFacing(CallToken token, ServerPlayer player) {
        return videoCameraCall(token, player) != null
                && ServerFeaturePayloads.supportsVideoCamera(player);
    }

    public static boolean setMaidVideoCameraFacing(CallToken token, ServerPlayer player, boolean rear) {
        if (!hasVideoCameraFacing(token, player)) return false;
        Call call = videoCameraCall(token, player);
        call.maidRearCamera = rear;
        PacketDistributor.sendToPlayer(player, new S2CMaidVideoCameraFacingPacket(call.callId, call.cameraRevision, rear));
        return true;
    }

    public static VideoCameraAngles adjustVideoCamera(CallToken token, ServerPlayer player,
            int pitchDelta, int yawDelta, int rollDelta, boolean reset) {
        if (!hasVideoCameraAngles(token, player)) return null;
        Call call = videoCameraCall(token, player);
        call.cameraAngles = reset ? VideoCameraAngles.ZERO : call.cameraAngles.add(pitchDelta, yawDelta, rollDelta);
        PacketDistributor.sendToPlayer(player, new S2CVideoCameraAnglesPacket(call.callId, call.cameraRevision, call.cameraAngles));
        return call.cameraAngles;
    }

    /** 该女仆当前是否已在通话中（普通文本/图片/系统注入的 busy gate）。 */
    public static boolean hasActiveCallForMaid(String maidStableId) {
        if (maidStableId == null) {
            return false;
        }
        for (State state : STATES.values()) {
            if (state.byMaid.containsKey(maidStableId)) {
                return true;
            }
        }
        return false;
    }

    /** Existing audio calls retain priority over Agent work. A video session shares the tick. */
    public static boolean blocksAgentWork(MinecraftServer server, String maidStableId) {
        State state = STATES.get(server);
        Call call = state == null ? null : state.byMaid.get(maidStableId);
        return call != null && !call.videoSession;
    }

    /** Server-scoped device occupancy query; call on that server's thread. */
    public static boolean hasActiveCallForPlayer(MinecraftServer server, UUID playerId) {
        State state = STATES.get(server);
        return state != null && state.byPlayer.containsKey(playerId);
    }

    /** Reservation gate for autonomous social work on the server thread. */
    public static boolean hasReservedCall(MinecraftServer server, UUID playerId, String maidId) {
        State state = STATES.get(server);
        return PlayerCallSignalService.hasActiveCall(server, playerId) || occupiesPlayer(server, playerId)
                || com.huhutalk.core.social.GroupVideoService.hasActiveCall(server, playerId)
                || state != null && (state.byMaid.containsKey(maidId) || state.invitations.hasMaid(maidId));
    }

    /** Player-call signaling shares the device reservation with maid invitations and media. */
    public static boolean occupiesPlayer(MinecraftServer server, UUID playerId) {
        State state = STATES.get(server);
        return state != null && (state.byPlayer.containsKey(playerId) || state.invitations.hasPlayer(playerId));
    }

    /**
     * Trusted server producer entry point. Reuse the invitation ID when retrying the same event.
     * Only the current owner can receive an offer. Must run on that player's server thread.
     */
    public static boolean invite(ServerPlayer player, String maidId, UUID invitationId) {
        return invite(player, maidId, invitationId, MaidCallInvitation.Mode.VIDEO, () -> true);
    }

    public static boolean canInvite(ServerPlayer player, String maidId) {
        return eligibleInviteMaid(player, maidId) != null;
    }

    private static EntityMaid eligibleInviteMaid(ServerPlayer player, String maidId) {
        MinecraftServer server = player.getServer();
        if (server == null || !server.isSameThread() || !isCurrentPlayer(server, player)
                || !supportsInvitations(player) || maidId == null || maidId.isBlank()
                || maidId.length() > VoiceCallProtocol.MAX_MAID_ID_CHARS) return null;
        State state = STATES.get(server);
        if (hasReservedCall(server, player.getUUID(), maidId)
                || state != null && state.byCallId.size() >= MAX_CALLS) return null;
        EntityMaid maid = MaidStableIdHelper.findMaid(server, maidId);
        return callEligibility(server, player, maid) == null ? maid : null;
    }

    public static boolean invite(ServerPlayer player, String maidId, UUID invitationId,
                                 MaidCallInvitation.Mode mode, BooleanSupplier stillAllowed) {
        EntityMaid maid = eligibleInviteMaid(player, maidId);
        if (maid == null || !stillAllowed.getAsBoolean()) return false;
        MinecraftServer server = player.serverLevel().getServer();
        State state = STATES.computeIfAbsent(server, State::new);
        String name = maid.getName().getString();
        int limit = MaidCallInvitation.MAX_NAME_CHARS;
        if (name.length() > limit) {
            name = name.substring(0, Character.isHighSurrogate(name.charAt(limit - 1)) ? limit - 1 : limit);
        }
        MaidCallInvitation invitation = new MaidCallInvitation(invitationId, maidId, name, mode);
        if (!state.invitations.offer(player.getUUID(), invitation, server.getTickCount(), stillAllowed)) return false;
        PacketDistributor.sendToPlayer(player, new S2CMaidCallInvitationPacket(invitationId, invitation));
        return true;
    }

    /** The answer carries no caller or recipient identity. Only this connection's offer is consumable. */
    public static void answerInvitation(ServerPlayer player, MaidCallInvitation.Answer answer) {
        MinecraftServer server = player.getServer();
        if (server == null || !server.isSameThread() || !isCurrentPlayer(server, player)
                || !supportsInvitations(player)) return;
        State state = STATES.get(server);
        if (state == null) return;
        var pending = state.invitations.take(player.getUUID(), answer.invitationId());
        if (pending == null) return;
        MaidCallInvitation invitation = pending.invitation();
        try {
            if (!pending.accepts(answer.decision(), server.getTickCount())) return;
            String maidId = invitation.maidId();
            String nonce = invitation.id().toString();
            EntityMaid maid = MaidStableIdHelper.findMaid(server, maidId);
            var error = busy(state, player.getUUID(), maidId)
                    ? VoiceCallProtocol.ErrorCode.BUSY : callEligibility(server, player, maid);
            if (error != null) {
                sendError(player, nonce, null, maidId, error);
                return;
            }
            startCall(state, player, maid, maidId, nonce, invitation.mode() == MaidCallInvitation.Mode.VIDEO, true);
        } finally {
            closeInvitation(player, invitation.id());
        }
    }

    private static boolean supportsInvitations(ServerPlayer player) {
        return player.connection != null;
    }

    private static void closeInvitation(ServerPlayer player, UUID invitationId) {
        if (player != null && supportsInvitations(player)) {
            PacketDistributor.sendToPlayer(player, new S2CMaidCallInvitationPacket(invitationId, null));
        }
    }

    /** 该玩家当前是否有通话。 */
    public static boolean hasActiveCallForPlayer(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        for (State state : STATES.values()) {
            if (state.byPlayer.containsKey(playerId)) {
                return true;
            }
        }
        return false;
    }

    /**
     * LLM 成功后的转交：把本轮 TTS 文本分块并开始合成第一块。必须是主线程。
     * 旧调用无视觉表情，保持原有行为。
     */
    public static void deliverReply(CallToken token, String ttsText, String instruction) {
        deliverReply(token, ttsText, instruction, null);
    }

    /**
     * 同上，并把本轮显式视觉表情写入通话。表情只在后续 SPEAKING STATE 随当前
     * turn/part/ref 发送；异常/结束路径统一由 {@link #clearSpeech(Call)} 清理。
     */
    public static void deliverReply(CallToken token, String ttsText, String instruction,
                                    VoiceExpression.Visual expression) {
        deliverReply(token, VoiceCallCues.parse(ttsText), instruction, expression);
    }

    public static void deliverReply(CallToken token, VoiceCallCues.Parsed parsed, String instruction,
                                    VoiceExpression.Visual expression) {
        Call call = findCall(token);
        if (call == null || call.turn != token.turn()
                || call.phase != VoiceCallState.Phase.THINKING) {
            return;
        }
        List<String> pieces;
        try {
            pieces = VoiceCallText.split(parsed.text());
        } catch (IllegalArgumentException exception) {
            failTurn(call, VoiceCallProtocol.ErrorCode.TEXT_TOO_LONG);
            return;
        }
        String normalizedInstruction;
        try {
            normalizedInstruction = VoiceExpression.normalizeInstruction(instruction);
        } catch (VoiceException exception) {
            normalizedInstruction = "";
        }
        call.turnInstruction = normalizedInstruction;
        call.visualExpression = expression;
        call.pieces = pieces;
        call.cues = VoiceCallCues.project(VoiceCallCues.mergeExpression(parsed, expression), pieces);
        call.part = 0;
        call.completedTurn = -1;
        call.completedPart = -1;
        startPiece(call);
    }

    /** LLM/工具失败：固定 error route，回到 LISTENING，不输出普通聊天错误。 */
    public static void failReply(CallToken token, VoiceCallProtocol.ErrorCode code) {
        Call call = findCall(token);
        if (call == null || call.turn != token.turn()) {
            return;
        }
        failTurn(call, code == null ? VoiceCallProtocol.ErrorCode.INTERNAL : code);
    }

    /** 玩家登出：释放其通话与 future，不回包。 */
    public static void onLogout(UUID playerId) {
        if (playerId == null) {
            return;
        }
        for (State state : STATES.values()) {
            state.invitations.logout(playerId);
            Call call = state.byPlayer.get(playerId);
            if (call != null) {
                release(state, call);
            }
        }
    }

    /** 停服：释放全部通话与 future。 */
    public static void onStop(MinecraftServer server) {
        if (server == null) {
            return;
        }
        State state = STATES.remove(server);
        if (state == null) {
            return;
        }
        for (Call call : new ArrayList<>(state.byCallId.values())) {
            cancelSynthesis(call);
            archiveVideoSummary(state, call);
            closePhoneSource(call);
        }
        state.byCallId.clear();
        state.byPlayer.clear();
        state.byMaid.clear();
        state.byDial.clear();
    }

    /** 每 tick 检查心跳、登出、女仆卸载/归属/手机失效与阶段超时。 */
    public static void tick(MinecraftServer server) {
        if (server == null) {
            return;
        }
        State state = STATES.get(server);
        if (state == null) {
            return;
        }
        long now = server.getTickCount();
        state.invitations.expire(now, (playerId, invitationId) ->
                closeInvitation(server.getPlayerList().getPlayer(playerId), invitationId));
        if (state.byCallId.isEmpty()) return;
        for (Call call : new ArrayList<>(state.byCallId.values())) {
            if (state.byCallId.get(call.callId) != call) {
                continue;
            }
            ServerPlayer player = server.getPlayerList().getPlayer(call.playerId);
            if (player == null) {
                release(state, call);
                continue;
            }
            if (now - call.lastHeartbeatTick > HEARTBEAT_TIMEOUT_TICKS) {
                // 连接仍在时明确通知客户端关闭麦克风；仅玩家已不在线时静默释放。
                sendCallError(call, VoiceCallProtocol.ErrorCode.TIMEOUT);
                release(state, call);
                continue;
            }
            if (now >= call.nextValidationTick) {
                call.nextValidationTick = now + VALIDATION_INTERVAL_TICKS;
                VoiceCallProtocol.ErrorCode invalidReason =
                        invalidMaidReason(server, player, call.maidStableId);
                if (invalidReason != null) {
                    // 释放前按可知原因通知客户端，避免它继续采集麦克风。
                    sendCallError(call, invalidReason);
                    release(state, call);
                    continue;
                }
            }
            if (call.deadlineTick > 0L && now >= call.deadlineTick) {
                failTurn(call, VoiceCallProtocol.ErrorCode.TIMEOUT);
            }
            dispatchPhoneText(state, player, call);
        }
    }

    // ------------------------------------------------------------------
    // 操作
    // ------------------------------------------------------------------

    private static void dial(State state, ServerPlayer player, VoiceCallProtocol.Request request) {
        String nonceKey = player.getUUID() + "|" + request.dialNonce();
        Call existing = state.byDial.get(nonceKey);
        if (existing != null) {
            if (existing.maidStableId.equals(request.maidStableId())) {
                sendState(existing);
            } else {
                sendError(player, request.dialNonce(), null, request.maidStableId(),
                        VoiceCallProtocol.ErrorCode.BUSY);
            }
            return;
        }
        if (busy(state, player.getUUID(), request.maidStableId())) {
            sendError(player, request.dialNonce(), null, request.maidStableId(),
                    VoiceCallProtocol.ErrorCode.BUSY);
            return;
        }
        MinecraftServer server = state.server;
        EntityMaid maid = MaidStableIdHelper.findMaid(server, request.maidStableId());
        var error = callEligibility(server, player, maid);
        if (error != null) {
            sendError(player, request.dialNonce(), null, request.maidStableId(), error);
            return;
        }
        startCall(state, player, maid, request.maidStableId(), request.dialNonce(), false, false);
    }

    private static boolean busy(State state, UUID playerId, String maidId) {
        return hasReservedCall(state.server, playerId, maidId) || state.byCallId.size() >= MAX_CALLS;
    }

    private static VoiceCallProtocol.ErrorCode callEligibility(MinecraftServer server, ServerPlayer player,
                                                               EntityMaid maid) {
        var permission = maidPermission(player, maid);
        if (permission != null) return permission;
        LLMSite site = maid.getAiChatManager().getLLMSite();
        if (site == null || !site.enabled()) {
            return VoiceCallProtocol.ErrorCode.LLM_DISABLED;
        }
        try {
            if (!VoiceSettingsService.credentials(server).configured()) {
                return VoiceCallProtocol.ErrorCode.NO_CREDENTIALS;
            }
        } catch (VoiceException exception) {
            return VoiceCallProtocol.ErrorCode.NO_CREDENTIALS;
        } catch (RuntimeException exception) {
            return VoiceCallProtocol.ErrorCode.INTERNAL;
        }
        return HuhuTalkChatCallback.isPhoneChatActive(maid) ? VoiceCallProtocol.ErrorCode.BUSY : null;
    }

    private static void startCall(State state, ServerPlayer player, EntityMaid maid, String maidId, String nonce,
                                  boolean videoSession, boolean maidInitiated) {
        MinecraftServer server = state.server;
        UUID callId = UUID.randomUUID();
        Call call = new Call(callId, player, nonce, maidId, maid, server.getTickCount(), maidInitiated);
        call.videoSession = videoSession;
        state.byCallId.put(call.callId, call);
        state.byPlayer.put(call.playerId, call);
        state.byMaid.put(call.maidStableId, call);
        state.byDial.put(player.getUUID() + "|" + nonce, call);
        SpaceService.recordMaidLifeEvent(server, maid, call.playerId, call.maidStableId,
                Kind.CALL_STARTED, callId.toString());
        sendState(call);
    }

    private static void heartbeat(State state, ServerPlayer player,
                                  VoiceCallProtocol.Request request) {
        Call call = requireCall(state, player, request);
        if (call == null) {
            return;
        }
        call.lastHeartbeatTick = state.server.getTickCount();
        sendState(call);
    }

    private static void transcript(State state, ServerPlayer player,
                                   VoiceCallProtocol.Request request) {
        Call call = requireCall(state, player, request);
        if (call == null) {
            return;
        }
        // 过期转写不得触发 LLM、清音频或污染下一轮；附当前 STATE 便于客户端重同步。
        if (!VoiceCallState.expectedTurnMatches(call.turn, request.turn())) {
            sendCallError(call, VoiceCallProtocol.ErrorCode.STALE_TURN);
            sendState(call);
            return;
        }
        if (call.muted) {
            sendCallError(call, VoiceCallProtocol.ErrorCode.MUTED);
            return;
        }
        if (!VoiceCallState.acceptsTranscript(call.phase)) {
            sendCallError(call, VoiceCallProtocol.ErrorCode.STALE_STATE);
            return;
        }
        EntityMaid maid = MaidStableIdHelper.findMaid(state.server,
                call.maidStableId);
        if (maid == null || !maid.isOwnedBy(player) || !PhoneHelper.hasPhone(maid)) {
            release(state, call);
            sendError(player, request.dialNonce(), call.callId.toString(),
                    call.maidStableId, VoiceCallProtocol.ErrorCode.MAID_OFFLINE);
            return;
        }
        startInputTurn(state, player, call, request.text(), null);
    }

    private static void dispatchPhoneText(State state, ServerPlayer player, Call call) {
        if (state.byCallId.get(call.callId) != call || !isCurrentPlayer(state.server, player)
                || maidPermission(player, call.maidAtDial) != null) return;
        PhoneText next = call.phoneText.poll(call.phase);
        if (next != null) startInputTurn(state, player, call, next.text(), next.turn(), next.quote());
    }

    private static void startInputTurn(State state, ServerPlayer player, Call call, String text,
                                       ArchiveTurnContext archivedText) {
        startInputTurn(state, player, call, text, archivedText, null);
    }

    private static void startInputTurn(State state, ServerPlayer player, Call call, String text,
                                       ArchiveTurnContext archivedText, com.huhutalk.core.chat.PhoneMessageQuote quote) {
        cancelSynthesis(call);
        clearSpeech(call);
        call.turn++;
        call.part = 0;
        call.completedTurn = -1;
        call.completedPart = -1;
        call.phase = VoiceCallState.Phase.THINKING;
        call.deadlineTick = state.server.getTickCount() + THINKING_TIMEOUT_TICKS;
        CallToken token = new CallToken(call.callId, call.turn);
        sendState(call);
        try {
            boolean dispatched = archivedText == null
                    ? MaidChatHandler.handleVoiceCall(player, call.maidStableId, text, token)
                    : MaidChatHandler.handleVideoCallText(player, call.maidStableId, text, token, archivedText, quote);
            if (!dispatched) failReply(token, VoiceCallProtocol.ErrorCode.CHAT_FAILED);
        } catch (RuntimeException failure) {
            HuhuTalk.LOGGER.warn("Could not start call turn {}", call.callId, failure);
            failReply(token, VoiceCallProtocol.ErrorCode.CHAT_FAILED);
        }
    }

    private static void mute(State state, ServerPlayer player,
                             VoiceCallProtocol.Request request) {
        Call call = requireCall(state, player, request);
        if (call == null) {
            return;
        }
        call.muted = Boolean.TRUE.equals(request.muted());
        sendState(call);
    }

    private static void played(State state, ServerPlayer player,
                               VoiceCallProtocol.Request request) {
        Call call = requireCall(state, player, request);
        if (call == null) {
            return;
        }
        int turn = request.turn();
        int part = request.part();
        if (turn == call.turn && call.phase == VoiceCallState.Phase.SPEAKING
                && part == call.part) {
            cancelSynthesis(call);
            if (call.part + 1 >= call.pieces.size()) {
                call.completedTurn = call.turn;
                call.completedPart = part;
                clearSpeech(call);
                call.phase = VoiceCallState.Phase.LISTENING;
                call.deadlineTick = 0L;
                sendState(call);
                closePhoneSource(call);
                return;
            }
            call.part++;
            startPiece(call);
            return;
        }
        // duplicate ACK：同一轮已播放过的更早块，或最后一块完成后重发，幂等忽略。
        if (turn == call.turn && part < call.part) {
            return;
        }
        if (call.phase == VoiceCallState.Phase.LISTENING
                && turn == call.completedTurn && part == call.completedPart) {
            return;
        }
        sendCallError(call, turn != call.turn
                ? VoiceCallProtocol.ErrorCode.STALE_TURN
                : VoiceCallProtocol.ErrorCode.STALE_STATE);
    }

    private static void interrupt(State state, ServerPlayer player,
                                  VoiceCallProtocol.Request request) {
        Call call = requireCall(state, player, request);
        if (call == null) {
            return;
        }
        // 旧轮次打断不能清掉下一轮/当前轮的音频或状态。
        if (!VoiceCallState.expectedTurnMatches(call.turn, request.turn())) {
            sendCallError(call, VoiceCallProtocol.ErrorCode.STALE_TURN);
            sendState(call);
            return;
        }
        cancelSynthesis(call);
        clearSpeech(call);
        call.turn++;
        call.part = 0;
        call.completedTurn = -1;
        call.completedPart = -1;
        call.phase = VoiceCallState.Phase.LISTENING;
        call.deadlineTick = 0L;
        sendState(call);
        closePhoneSource(call);
    }

    private static void hangup(State state, ServerPlayer player,
                               VoiceCallProtocol.Request request) {
        Call call = requireCall(state, player, request);
        if (call != null) {
            release(state, call);
        }
    }

    // ------------------------------------------------------------------
    // 合成/播放推进
    // ------------------------------------------------------------------

    private static void startPiece(Call call) {
        State state = currentState(call);
        if (state == null || call.part < 0 || call.part >= call.pieces.size()) {
            return;
        }
        String text = call.pieces.get(call.part);
        QwenTtsClient tts;
        String voiceId;
        String instruction;
        try {
            tts = VoiceSettingsService.client(state.server);
            voiceId = VoiceSettingsService.resolveVoiceId(state.server,
                    call.playerId, call.maidStableId);
            String defaultInstruction = VoiceSettingsService.resolveInstruction(
                    state.server, call.playerId, call.maidStableId);
            instruction = VoiceExpression.composeInstruction(defaultInstruction,
                    call.turnInstruction);
        } catch (VoiceException exception) {
            failTurn(call, VoiceCallProtocol.ErrorCode.NO_CREDENTIALS);
            return;
        } catch (RuntimeException exception) {
            failTurn(call, VoiceCallProtocol.ErrorCode.SYNTHESIS_FAILED);
            return;
        }
        CompletableFuture<QwenTtsClient.VoiceSynthesis> future;
        try {
            future = tts.synthesize(text, voiceId, instruction);
        } catch (RuntimeException exception) {
            failTurn(call, VoiceCallProtocol.ErrorCode.SYNTHESIS_FAILED);
            return;
        }
        cancelSynthesis(call);
        call.phase = VoiceCallState.Phase.SYNTHESIZING;
        call.deadlineTick = state.server.getTickCount() + SYNTHESIS_TIMEOUT_TICKS;
        call.synthFuture = future;
        sendState(call);
        future.whenComplete((synthesis, failure) -> post(state.server,
                () -> finishSynthesis(state, call, future, synthesis, failure)));
    }

    private static void finishSynthesis(State state, Call call,
                                        CompletableFuture<?> future,
                                        QwenTtsClient.VoiceSynthesis synthesis,
                                        Throwable failure) {
        if (state.byCallId.get(call.callId) != call || call.synthFuture != future) {
            return;
        }
        call.synthFuture = null;
        if (future.isCancelled()) {
            return;
        }
        if (failure != null || synthesis == null
                || call.phase != VoiceCallState.Phase.SYNTHESIZING) {
            failTurn(call, VoiceCallProtocol.ErrorCode.SYNTHESIS_FAILED);
            return;
        }
        ServerPlayer player = state.server.getPlayerList().getPlayer(call.playerId);
        if (player == null) {
            release(state, call);
            return;
        }
        try {
            byte[] mp3 = synthesis.mp3();
            VoiceAudioInfo info = VoiceAudioInfo.parse(mp3);
            String messageId = "call-" + call.callId + "-" + call.turn + "-" + call.part;
            VoiceMessageRef ref = new VoiceMessageRef(messageId, sha256(mp3),
                    mp3.length, info.durationMillis(), call.callId.toString());
            call.currentRef = ref;
            call.currentAudio = mp3;
            call.phase = VoiceCallState.Phase.SPEAKING;
            long durationTicks = Math.max(MIN_SPEAKING_TIMEOUT_TICKS,
                    (info.durationMillis() * 20L + 999L) / 1000L + SPEAKING_GRACE_TICKS);
            call.deadlineTick = state.server.getTickCount() + durationTicks;
            sendState(call);
            try {
            if (!call.cues.get(call.part).isEmpty() && player.connection != null) {
                var weighted = VoiceCallCues.weight(call.pieces.get(call.part), call.cues.get(call.part));
                PacketDistributor.sendToPlayer(player, S2CVoiceCallCuesPacket.create(new S2CVoiceCallCuesPacket.Data(
                        call.callId, call.turn, call.part, ref.messageId(), ref.contentHash(),
                        weighted.length(), weighted.cues())));
            }
            } catch (RuntimeException exception) {
                HuhuTalk.LOGGER.warn("Optional voice call cues could not be sent", exception);
            }
            sendChunks(call);
        } catch (RuntimeException exception) {
            failTurn(call, VoiceCallProtocol.ErrorCode.SYNTHESIS_FAILED);
        }
    }

    private static void sendChunks(Call call) {
        VoiceMessageRef ref = call.currentRef;
        byte[] audio = call.currentAudio;
        if (ref == null || audio == null) {
            failTurn(call, VoiceCallProtocol.ErrorCode.INTERNAL);
            return;
        }
        int count = VoiceProtocol.chunkCount(audio.length);
        for (int index = 0; index < count; index++) {
            int offset = index * VoiceProtocol.MAX_CHUNK_BYTES;
            int length = Math.min(VoiceProtocol.MAX_CHUNK_BYTES, audio.length - offset);
            byte[] chunk = Arrays.copyOfRange(audio, offset, offset + length);
            send(call, VoiceCallProtocol.Response.audioChunk(
                    call.dialNonce, call.callId.toString(), call.maidStableId, ref,
                    call.turn, call.part, index, count, chunk));
        }
    }

    private static void failTurn(Call call, VoiceCallProtocol.ErrorCode code) {
        cancelSynthesis(call);
        clearSpeech(call);
        // 递增轮次让任何已提交/迟到的 LLM、工具或合成回调的旧 token 立即失效。
        call.turn++;
        call.part = 0;
        call.completedTurn = -1;
        call.completedPart = -1;
        call.phase = VoiceCallState.Phase.LISTENING;
        call.deadlineTick = 0L;
        sendCallError(call, code);
        sendState(call);
        closePhoneSource(call);
    }

    // ------------------------------------------------------------------
    // 状态/工具
    // ------------------------------------------------------------------

    private static Call requireCall(State state, ServerPlayer player,
                                     VoiceCallProtocol.Request request) {
        if (request.callId() == null) {
            sendError(player, request.dialNonce(), null, request.maidStableId(),
                    VoiceCallProtocol.ErrorCode.INVALID_REQUEST);
            return null;
        }
        UUID id;
        try {
            id = UUID.fromString(request.callId());
        } catch (IllegalArgumentException exception) {
            sendError(player, request.dialNonce(), request.callId(), request.maidStableId(),
                    VoiceCallProtocol.ErrorCode.INVALID_REQUEST);
            return null;
        }
        Call call = state.byCallId.get(id);
        if (call == null || !call.playerId.equals(player.getUUID())
                || !call.dialNonce.equals(request.dialNonce())
                || !call.maidStableId.equals(request.maidStableId())) {
            sendError(player, request.dialNonce(), request.callId(), request.maidStableId(),
                    VoiceCallProtocol.ErrorCode.STALE_CALL);
            return null;
        }
        return call;
    }

    private static Call findCall(CallToken token) {
        if (token == null) {
            return null;
        }
        for (State state : STATES.values()) {
            Call call = state.byCallId.get(token.callId());
            if (call != null && call.turn == token.turn()) {
                return call;
            }
        }
        return null;
    }

    private static State currentState(Call call) {
        for (State state : STATES.values()) {
            if (state.byCallId.get(call.callId) == call) {
                return state;
            }
        }
        return null;
    }

    private static void release(State state, Call call) {
        cancelSynthesis(call);
        clearSpeech(call);
        boolean removed = state.byCallId.remove(call.callId, call);
        state.byPlayer.remove(call.playerId);
        state.byMaid.remove(call.maidStableId);
        state.byDial.entrySet().removeIf(entry -> entry.getValue() == call);
        closePhoneSource(call);
        if (removed) {
            SpaceService.recordMaidLifeEvent(state.server, call.maidAtDial, call.playerId, call.maidStableId,
                    Kind.CALL_ENDED, call.callId.toString());
            archiveVideoSummary(state, call);
        }
    }

    private static void archiveVideoSummary(State state, Call call) {
        if (!call.videoSession) return;
        try {
            long duration = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - call.connectedAtNanos);
            var summary = ArchiveService.recordVideoCallSummary(state.server, call.playerId, call.maidStableId,
                    call.callId, duration, call.maidInitiated);
            var player = state.server.getPlayerList().getPlayer(call.playerId);
            if (player != null) {
                PacketDistributor.sendToPlayer(player, new MaidCallHistoryPayloads.Result(call.maidStableId,
                        List.of(MaidCallHistoryPayloads.entry(summary))));
            }
        } catch (ArchiveException failure) {
            HuhuTalk.LOGGER.warn("Could not archive video call duration {}", call.callId, failure);
        }
    }

    private static void cancelSynthesis(Call call) {
        CompletableFuture<?> future = call.synthFuture;
        call.synthFuture = null;
        if (future != null) {
            future.cancel(true);
        }
    }

    private static void clearSpeech(Call call) {
        call.pieces = List.of();
        call.cues = List.of();
        call.currentRef = null;
        call.currentAudio = null;
        call.turnInstruction = "";
        call.visualExpression = null;
    }

    private static VoiceCallProtocol.ErrorCode invalidMaidReason(MinecraftServer server,
                                                                 ServerPlayer player,
                                                                 String stableId) {
        return maidPermission(player, MaidStableIdHelper.findMaid(server, stableId));
    }

    private static VoiceCallProtocol.ErrorCode maidPermission(ServerPlayer player, EntityMaid maid) {
        return MaidCallInvitations.permission(maid != null && maid.isAlive(),
                () -> maid.isOwnedBy(player), () -> PhoneHelper.hasPhone(maid));
    }

    private static boolean isCurrentPlayer(MinecraftServer server, ServerPlayer player) {
        return player.getServer() == server
                && server.getPlayerList().getPlayer(player.getUUID()) == player;
    }

    private static void sendState(Call call) {
        VoiceMessageRef ref = call.phase == VoiceCallState.Phase.SPEAKING
                ? call.currentRef : null;
        VoiceExpression.Visual expression = ref == null ? null : call.visualExpression;
        send(call, VoiceCallProtocol.Response.state(call.dialNonce,
                call.callId.toString(), call.maidStableId, call.phase, call.muted,
                call.turn, call.part, null, ref, expression));
    }

    private static void sendCallError(Call call, VoiceCallProtocol.ErrorCode code) {
        send(call, VoiceCallProtocol.Response.error(call.dialNonce,
                call.callId.toString(), call.maidStableId, code));
    }

    private static void sendError(ServerPlayer player, String dialNonce, String callId,
                                  String maidStableId, VoiceCallProtocol.ErrorCode code) {
        try {
            PacketDistributor.sendToPlayer(player, new S2CVoiceCallPacket(
                    VoiceCallProtocol.Response.error(dialNonce, callId, maidStableId, code)
                            .toJson(), null));
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] dropped voice call error for {}: {}",
                    player.getUUID(), exception.getClass().getSimpleName());
        }
    }

    private static void send(Call call, VoiceCallProtocol.Response response) {
        var player = call.connection;
        var server = player.getServer();
        if (server == null || server.getPlayerList().getPlayer(call.playerId) != player) return;
        try {
            PacketDistributor.sendToPlayer(player, new S2CVoiceCallPacket(response.toJson(), response.data()));
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("Could not send maid call packet {}: {}", call.callId,
                    exception.getClass().getSimpleName());
        }
    }

    private static void closePhoneSource(Call call) {
        PhoneChatSourceController.close(call.maidAtDial);
    }

    private static void post(MinecraftServer server, Runnable task) {
        try {
            server.execute(task);
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] dropped finished voice call task");
        }
    }

    private static String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                out.append(Character.forDigit((value >>> 4) & 0xF, 16));
                out.append(Character.forDigit(value & 0xF, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static final class State {
        private final MinecraftServer server;
        private final Map<UUID, Call> byCallId = new HashMap<>();
        private final Map<UUID, Call> byPlayer = new HashMap<>();
        private final Map<String, Call> byMaid = new HashMap<>();
        private final Map<String, Call> byDial = new HashMap<>();
        private final MaidCallInvitations invitations = new MaidCallInvitations();

        private State(MinecraftServer server) {
            this.server = server;
        }
    }

    private static final class Call {
        private final PhoneTextInbox phoneText = new PhoneTextInbox();
        private final UUID callId;
        private final UUID playerId;
        private final ServerPlayer connection;
        private final String dialNonce;
        private final String maidStableId;
        private final EntityMaid maidAtDial;
        private final boolean maidInitiated;
        private final long connectedAtNanos = System.nanoTime();
        private VoiceCallState.Phase phase = VoiceCallState.Phase.LISTENING;
        private int turn;
        private int part;
        private int cameraRevision;
        private boolean videoCameraEnabled;
        private boolean videoSession;
        private boolean maidRearCamera;
        private VideoCameraAngles cameraAngles = VideoCameraAngles.ZERO;
        private boolean muted;
        private long lastHeartbeatTick;
        private long deadlineTick;
        private long nextValidationTick;
        private int completedTurn = -1;
        private int completedPart = -1;
        private CompletableFuture<?> synthFuture;
        private List<String> pieces = List.of();
        private List<List<VoiceCallCues.Cue>> cues = List.of();
        private String turnInstruction = "";
        private VoiceExpression.Visual visualExpression;
        private VoiceMessageRef currentRef;
        private byte[] currentAudio;

        private Call(UUID callId, ServerPlayer connection, String dialNonce, String maidStableId,
                     EntityMaid maidAtDial, long nowTick, boolean maidInitiated) {
            this.callId = callId;
            this.connection = connection;
            this.playerId = connection.getUUID();
            this.dialNonce = dialNonce;
            this.maidStableId = maidStableId;
            this.maidAtDial = maidAtDial;
            this.maidInitiated = maidInitiated;
            this.lastHeartbeatTick = nowTick;
            this.nextValidationTick = nowTick + VALIDATION_INTERVAL_TICKS;
        }
    }
    record PhoneText(String text, ArchiveTurnContext turn, com.huhutalk.core.chat.PhoneMessageQuote quote) {
        PhoneText(String text, ArchiveTurnContext turn) { this(text, turn, null); }
    }

    static final class PhoneTextInbox {
        private static final int LIMIT = 8;
        private final java.util.Deque<PhoneText> pending = new java.util.ArrayDeque<>();

        boolean isFull() {
            return pending.size() >= LIMIT;
        }

        void add(PhoneText input) {
            if (isFull()) throw new IllegalStateException("Video call text queue is full");
            pending.addLast(input);
        }

        PhoneText poll(VoiceCallState.Phase phase) {
            return VoiceCallState.acceptsTranscript(phase) ? pending.pollFirst() : null;
        }
    }
}
