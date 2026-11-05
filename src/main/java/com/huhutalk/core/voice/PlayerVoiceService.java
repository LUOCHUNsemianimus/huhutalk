package com.huhutalk.core.voice;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.voice.VoiceChunkAssembler;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.archive.ArchiveAccess;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.chat.MaidChatHandler;
import com.huhutalk.network.S2CPhoneVoiceMessagePacket;
import com.huhutalk.network.S2CVoiceMessagePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 玩家 WAV 分块上传的服务端状态机。
 *
 * <p>按 server 隔离，每玩家至多 1 份、每 server 至多 8 份、每份 ≤2 MiB；BEGIN 主线程
 * 解析并冻结 worldId，CHUNK 复用 {@link VoiceChunkAssembler} 复核 hash；COMMIT 只消费
 * 一次并调用 {@link VoiceMessageService#saveRecording}。READY 才用 03 的投递包发
 * {@code isPlayer=true}，非空 transcript 再走原 {@link MaidChatHandler#handleChat} 入口。
 * 请求首次接受后 60 秒绝对过期，不因后续坏包续命。</p>
 */
public final class PlayerVoiceService {

    public static final int MAX_UPLOADS_PER_SERVER = 8;
    public static final long TIMEOUT_MILLIS = 60_000L;
    public static final long BEGIN_COOLDOWN_MILLIS = 1_000L;
    public static final int COMPLETED_CACHE_SIZE = 32;

    /** 语音转写作为 SYSTEM 说明插入本轮请求，不伪装成客户端文本气泡，也不编造音色。 */
    private static final String VOICE_TRANSCRIPT_CONTEXT =
            "The following user message is a speech-recognition transcript of the master's voice message. "
                    + "Only the recognized words are available; no tone, pitch, emotion, timbre, or audio "
                    + "quality information was provided. Do not claim to have heard the audio or invent "
                    + "vocal qualities. Reply normally as the maid.";

    private static final String FALLBACK_WORLD = "voice-upload";
    private static final Map<MinecraftServer, State> STATES = new HashMap<>();

    private PlayerVoiceService() {
    }

    /** 由服务端主线程调用；非主线程会自行重派。 */
    public static void handle(ServerPlayer player, VoiceUploadProtocol.Metadata metadata,
                              byte[] data) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(metadata, "metadata");
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            byte[] copy = data == null ? null : data.clone();
            server.execute(() -> handle(player, metadata, copy));
            return;
        }
        State state = stateFor(server);
        if (state == null) {
            return;
        }
        try {
            metadata.validateData(data);
        } catch (RuntimeException exception) {
            // 坏 CHUNK/不完整 COMMIT 属于本上传的终止错误：只清匹配 request/message/maid
            // 的那份 buffer，别动其他 nonce 的 pending 上传。
            terminateMatchingUpload(state, player, metadata);
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.INVALID_REQUEST);
            return;
        }
        switch (metadata.operation()) {
            case BEGIN -> handleBegin(state, player, metadata);
            case CHUNK -> handleChunk(state, player, metadata, data);
            case COMMIT -> handleCommit(state, player, metadata);
            case CANCEL -> handleCancel(state, player, metadata);
        }
    }

    private static void handleBegin(State state, ServerPlayer player,
                                    VoiceUploadProtocol.Metadata metadata) {
        UUID owner = player.getUUID();
        long now = System.nanoTime();
        Long last = state.lastBeginNanos.get(owner);
        if (last != null && now - last < java.util.concurrent.TimeUnit.MILLISECONDS
                .toNanos(BEGIN_COOLDOWN_MILLIS)) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.RATE_LIMITED);
            return;
        }
        if (!isCurrentConnection(state, player)) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.NO_PERMISSION);
            return;
        }
        if (!mayRead(state, player, metadata.maidStableId())) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.NO_PERMISSION);
            return;
        }
        if (state.completedIds.contains(metadata.messageId())) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.CONFLICT);
            return;
        }
        if (state.uploads.containsKey(owner)) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.BUSY);
            return;
        }
        if (state.uploads.size() >= MAX_UPLOADS_PER_SERVER) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.BUSY);
            return;
        }
        VoiceMessageRef ref;
        try {
            ref = new VoiceMessageRef(metadata.messageId(), metadata.contentHash(),
                    metadata.byteSize(), metadata.durationMillis(), state.worldId);
        } catch (IllegalArgumentException exception) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.INVALID_REQUEST);
            return;
        }
        Upload upload = new Upload(owner, metadata.requestId(), metadata.messageId(),
                metadata.maidStableId(), metadata.bubbleMute(), metadata.chatBannerMute(),
                state.worldId, ref, new VoiceChunkAssembler(ref),
                System.currentTimeMillis() + TIMEOUT_MILLIS);
        state.uploads.put(owner, upload);
        state.lastBeginNanos.put(owner, now);
    }

    private static void handleChunk(State state, ServerPlayer player,
                                    VoiceUploadProtocol.Metadata metadata, byte[] data) {
        Upload upload = state.uploads.get(player.getUUID());
        if (upload == null) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.NOT_FOUND);
            return;
        }
        if (!upload.matches(metadata)) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.CONFLICT);
            return;
        }
        if (!isCurrentConnection(state, player) || upload.committed
                || !upload.worldId.equals(state.worldId)) {
            state.uploads.remove(player.getUUID());
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.NO_PERMISSION);
            return;
        }
        try {
            upload.assembler.accept(metadata.chunkIndex(), metadata.chunkCount(),
                    upload.ref, data);
        } catch (IllegalArgumentException exception) {
            state.uploads.remove(player.getUUID());
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.AUDIO_CORRUPT);
        }
    }

    private static void handleCommit(State state, ServerPlayer player,
                                     VoiceUploadProtocol.Metadata metadata) {
        Upload upload = state.uploads.get(player.getUUID());
        if (upload == null) {
            VoiceProtocol.ErrorCode code = state.completedIds.contains(metadata.messageId())
                    ? VoiceProtocol.ErrorCode.CONFLICT : VoiceProtocol.ErrorCode.NOT_FOUND;
            sendError(state, player, metadata, code);
            return;
        }
        if (!upload.matches(metadata)) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.CONFLICT);
            return;
        }
        if (upload.committed) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.CONFLICT);
            return;
        }
        if (!isCurrentConnection(state, player) || !upload.worldId.equals(state.worldId)) {
            state.uploads.remove(player.getUUID());
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.NO_PERMISSION);
            return;
        }
        if (!upload.assembler.isComplete()) {
            state.uploads.remove(player.getUUID());
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.AUDIO_CORRUPT);
            return;
        }
        byte[] wav;
        try {
            wav = upload.assembler.audio();
            // 服务端按实际 WAV 再验一次：不信 BEGIN 声明的时长/格式。
            VoiceAudioInfo.parseWav(wav);
        } catch (RuntimeException exception) {
            state.uploads.remove(player.getUUID());
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.AUDIO_CORRUPT);
            return;
        }
        upload.committed = true;
        upload.transcript = metadata.transcript() == null ? "" : metadata.transcript();
        VoiceMessageService.saveRecording(player, upload.maidStableId, upload.messageId,
                upload.transcript, wav, response -> onSaveResponse(state, player, upload, response));
    }

    private static void handleCancel(State state, ServerPlayer player,
                                     VoiceUploadProtocol.Metadata metadata) {
        Upload upload = state.uploads.get(player.getUUID());
        if (upload == null) {
            return; // 取消幂等：已经清理过就不报错。
        }
        if (!upload.matches(metadata)) {
            sendError(state, player, metadata, VoiceProtocol.ErrorCode.CONFLICT);
            return;
        }
        state.uploads.remove(player.getUUID());
        rememberCompleted(state, upload.messageId);
    }

    private static void onSaveResponse(State state, ServerPlayer player, Upload upload,
                                       VoiceProtocol.Response response) {
        if (!isCurrentState(state) || state.uploads.get(upload.owner) != upload
                || !upload.committed) {
            return;
        }
        if (!isCurrentConnection(state, player)
                || !state.worldId.equals(upload.worldId)) {
            state.uploads.remove(upload.owner);
            return;
        }
        switch (response.status()) {
            case READY -> {
                state.uploads.remove(upload.owner);
                rememberCompleted(state, upload.messageId);
                // 保存服务内部使用 local-* requestId；必须映射回上传自己的
                // requestId/maid/message/world，客户端 onDelivered 才能匹配清理。
                VoiceProtocol.Response mapped = mapToUpload(upload, response);
                PacketDistributor.sendToPlayer(player,
                        new S2CPhoneVoiceMessagePacket(mapped.toJson(), true));
                if (upload.transcript != null && !upload.transcript.isBlank()) {
                    try {
                        // 7 参原入口：不复用 C2S 包、不额外落客户端纯文本气泡。
                        MaidChatHandler.handleChat(player, upload.maidStableId,
                                upload.transcript, upload.bubbleMute, upload.chatBannerMute,
                                null, VOICE_TRANSCRIPT_CONTEXT);
                    } catch (RuntimeException exception) {
                        HuhuTalk.LOGGER.warn(
                                "[HuhuTalk] voice transcript chat failed: {}",
                                exception.getClass().getSimpleName());
                    }
                }
            }
            case ERROR -> {
                state.uploads.remove(upload.owner);
                VoiceProtocol.Response mapped = mapToUpload(upload, response);
                try {
                    PacketDistributor.sendToPlayer(player,
                            new S2CVoiceMessagePacket(mapped.toJson(), new byte[0]));
                } catch (RuntimeException exception) {
                    HuhuTalk.LOGGER.warn("[HuhuTalk] dropped voice upload error: {}",
                            exception.getClass().getSimpleName());
                }
            }
            default -> {
                // 只接受最终 READY/ERROR；其余状态不改变当前提交。
            }
        }
    }

    /** 把保存回调的内部 local-* 响应映射回本次上传的客户端身份字段。 */
    private static VoiceProtocol.Response mapToUpload(Upload upload,
                                                      VoiceProtocol.Response response) {
        if (response.status() == VoiceProtocol.Status.READY) {
            return VoiceProtocol.Response.ready(upload.requestId, upload.maidStableId,
                    upload.worldId, response.text(), response.ref());
        }
        if (response.status() == VoiceProtocol.Status.ERROR) {
            return VoiceProtocol.Response.error(upload.requestId, upload.maidStableId,
                    upload.messageId, upload.worldId, response.error());
        }
        return response;
    }

    /** 仅清理与 metadata 的 request/message/maid 完全匹配的本玩家上传。 */
    private static void terminateMatchingUpload(State state, ServerPlayer player,
                                                VoiceUploadProtocol.Metadata metadata) {
        if (metadata.operation() != VoiceUploadProtocol.Operation.CHUNK
                && metadata.operation() != VoiceUploadProtocol.Operation.COMMIT) {
            return;
        }
        Upload upload = state.uploads.get(player.getUUID());
        if (upload != null && upload.matches(metadata)) {
            state.uploads.remove(player.getUUID());
        }
    }

    /** ServerTickEvent.Post：清理 60 秒绝对过期的未提交上传。 */
    public static void tick(MinecraftServer server) {
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            server.execute(() -> tick(server));
            return;
        }
        State state = STATES.get(server);
        if (state == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Upload>> iterator = state.uploads.entrySet().iterator();
        while (iterator.hasNext()) {
            Upload upload = iterator.next().getValue();
            if (!upload.committed && now > upload.expiresAt) {
                iterator.remove();
            }
        }
    }

    public static void onPlayerGone(UUID playerId) {
        if (playerId == null) {
            return;
        }
        for (State state : STATES.values()) {
            state.uploads.remove(playerId);
            state.lastBeginNanos.remove(playerId);
        }
    }

    public static void onServerStopping(MinecraftServer server) {
        if (server == null) {
            return;
        }
        State state = STATES.remove(server);
        if (state != null) {
            state.uploads.clear();
            state.lastBeginNanos.clear();
            state.completedIds.clear();
        }
    }

    private static State stateFor(MinecraftServer server) {
        State state = STATES.get(server);
        if (state == null) {
            try {
                state = new State(server);
            } catch (RuntimeException exception) {
                HuhuTalk.LOGGER.error("[HuhuTalk] cannot initialise voice upload state");
                return null;
            }
            STATES.put(server, state);
        }
        return state;
    }

    private static boolean isCurrentState(State state) {
        return STATES.get(state.server) == state;
    }

    private static boolean isCurrentConnection(State state, ServerPlayer player) {
        return player.getServer() == state.server
                && state.server.getPlayerList().getPlayer(player.getUUID()) == player
                && player.isAlive() && !player.isRemoved();
    }

    private static boolean mayRead(State state, ServerPlayer player, String maidStableId) {
        try {
            return ArchiveAccess.mayRead(state.server, player, maidStableId);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static void rememberCompleted(State state, String messageId) {
        state.completedIds.add(messageId);
        while (state.completedIds.size() > COMPLETED_CACHE_SIZE) {
            Iterator<String> iterator = state.completedIds.iterator();
            if (iterator.hasNext()) {
                iterator.next();
                iterator.remove();
            }
        }
    }

    private static void sendError(State state, ServerPlayer player,
                                  VoiceUploadProtocol.Metadata metadata,
                                  VoiceProtocol.ErrorCode code) {
        String world = state.worldId == null || state.worldId.isBlank()
                ? FALLBACK_WORLD : state.worldId;
        try {
            PacketDistributor.sendToPlayer(player, new S2CVoiceMessagePacket(
                    VoiceProtocol.Response.error(metadata.requestId(), metadata.maidStableId(),
                            metadata.messageId(), world, code).toJson(), new byte[0]));
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] dropped voice upload protocol error: {}",
                    exception.getClass().getSimpleName());
        }
    }

    private static final class State {
        private final MinecraftServer server;
        private final String worldId;
        private final Map<UUID, Upload> uploads = new HashMap<>();
        private final Map<UUID, Long> lastBeginNanos = new HashMap<>();
        private final LinkedHashSet<String> completedIds = new LinkedHashSet<>();

        private State(MinecraftServer server) {
            this.server = server;
            // 主线程构造；worldId 在此解析一次并冻结，后台/后续包只读。
            this.worldId = ArchiveService.originWorldId(server);
        }
    }

    private static final class Upload {
        private final UUID owner;
        private final String requestId;
        private final String messageId;
        private final String maidStableId;
        private final boolean bubbleMute;
        private final boolean chatBannerMute;
        private final String worldId;
        private final VoiceMessageRef ref;
        private final VoiceChunkAssembler assembler;
        private final long expiresAt;
        private boolean committed;
        private String transcript;

        private Upload(UUID owner, String requestId, String messageId, String maidStableId,
                       boolean bubbleMute, boolean chatBannerMute, String worldId,
                       VoiceMessageRef ref, VoiceChunkAssembler assembler, long expiresAt) {
            this.owner = owner;
            this.requestId = requestId;
            this.messageId = messageId;
            this.maidStableId = maidStableId;
            this.bubbleMute = bubbleMute;
            this.chatBannerMute = chatBannerMute;
            this.worldId = worldId;
            this.ref = ref;
            this.assembler = assembler;
            this.expiresAt = expiresAt;
        }

        private boolean matches(VoiceUploadProtocol.Metadata metadata) {
            return requestId.equals(metadata.requestId())
                    && messageId.equals(metadata.messageId())
                    && maidStableId.equals(metadata.maidStableId());
        }
    }
}
