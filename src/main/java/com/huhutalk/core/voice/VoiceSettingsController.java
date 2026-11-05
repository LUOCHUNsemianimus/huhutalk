package com.huhutalk.core.voice;

import com.github.tartaricacid.touhoulittlemaid.util.GameModeUtil;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.voice.VoiceChunkAssembler;
import com.huhutalk.common.voice.VoiceCloneSample;
import com.huhutalk.common.voice.VoiceIds;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.archive.ArchiveAccess;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.network.S2CVoiceSettingsPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * 语音设置的服务端 controller：权限、上传状态、异步创建/预览生命周期和回包。
 *
 * <p>所有公开入口都在服务端主线程执行；异步云请求完成后通过 {@code server.execute}
 * 回到主线程再读写 Store 和发送包。这里不实现客户端缓存/UI，也不新增线程池。</p>
 */
public final class VoiceSettingsController {

    public static final long UPLOAD_TIMEOUT_MILLIS = 60_000L;
    public static final long JOB_TIMEOUT_MILLIS = 90_000L;
    public static final int MAX_UPLOADS_GLOBAL = 8;
    public static final int MAX_JOBS_GLOBAL = 2;
    public static final int MAX_JOBS_PER_PLAYER = 1;
    public static final long CLONE_DURATION_TOLERANCE_MILLIS = 100L;

    private static final Map<MinecraftServer, State> STATES = new HashMap<>();

    private VoiceSettingsController() {
    }

    /** C2S 已解码的请求；主线程入口。 */
    public static void handle(ServerPlayer player, VoiceSettingsProtocol.Request request,
                              byte[] data) {
        if (player == null || request == null) {
            return;
        }
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            server.execute(() -> handle(player, request, data));
            return;
        }
        State state = stateFor(server);
        try {
            switch (request.operation()) {
                case SNAPSHOT -> handleSnapshot(state, player, request);
                case EDIT_PLATFORM -> handleEditPlatform(state, player, request);
                case SET_MAID -> handleSetMaid(state, player, request);
                case DESIGN -> handleDesign(state, player, request);
                case CLONE_URL -> handleCloneUrl(state, player, request);
                case CLONE_BEGIN -> handleCloneBegin(state, player, request, data);
                case CLONE_CHUNK -> handleCloneChunk(state, player, request, data);
                case CLONE_COMMIT -> handleCloneCommit(state, player, request, data);
                case CANCEL -> handleCancel(state, player, request, data);
                case PREVIEW -> handlePreview(state, player, request, data);
            }
        } catch (VoiceException exception) {
            sendError(state, player.getUUID(), request, exception.code());
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.error("[HuhuTalk] voice settings request failed: {}",
                    exception.getClass().getSimpleName());
            sendError(state, player.getUUID(), request, VoiceException.Code.IO);
        }
    }

    private static void handleSnapshot(State state, ServerPlayer player,
                                       VoiceSettingsProtocol.Request request) {
        send(player, VoiceSettingsProtocol.Response.snapshot(request.requestId(),
                snapshot(player, request.maidId())));
    }

    private static void handleEditPlatform(State state, ServerPlayer player,
                                           VoiceSettingsProtocol.Request request) {
        requirePlatform(player);
        VoiceSettingsStore.CredentialMode mode =
                VoiceSettingsStore.CredentialMode.valueOf(request.mode());
        VoiceSettingsService.editGlobal(player, mode, request.independentApiKey(),
                request.workspaceId(), request.defaultVoiceId(),
                request.defaultInstruction());
        send(player, VoiceSettingsProtocol.Response.snapshot(request.requestId(),
                snapshot(player, null)));
    }

    private static void handleSetMaid(State state, ServerPlayer player,
                                      VoiceSettingsProtocol.Request request) {
        String maid = request.maidId();
        if (maid == null || !mayRead(state.server, player, maid)) {
            throw new VoiceException(VoiceException.Code.OWNERSHIP,
                    "player may not edit this maid's voice");
        }
        VoiceSettingsService.setMaidSettings(player, maid, request.voiceId(),
                request.instruction());
        send(player, VoiceSettingsProtocol.Response.snapshot(request.requestId(),
                snapshot(player, maid)));
    }

    private static void handleDesign(State state, ServerPlayer player,
                                     VoiceSettingsProtocol.Request request) {
        requirePlatform(player);
        requireJobSlot(state, player, request);
        CompletableFuture<QwenTtsClient.VoiceCreation> future =
                VoiceSettingsService.client(state.server).createDesignedVoice(
                        request.prefix(), request.prompt(), request.previewText());
        startCreateJob(state, player, request, future, VoiceSettingsStore.VoiceKind.DESIGNED,
                request.prefix());
    }

    private static void handleCloneUrl(State state, ServerPlayer player,
                                       VoiceSettingsProtocol.Request request) {
        requirePlatform(player);
        requireJobSlot(state, player, request);
        CompletableFuture<QwenTtsClient.VoiceCreation> future =
                VoiceSettingsService.client(state.server).createClonedVoice(
                        request.prefix(), request.url());
        startCreateJob(state, player, request, future, VoiceSettingsStore.VoiceKind.CLONED,
                request.prefix());
    }

    private static void handleCloneBegin(State state, ServerPlayer player,
                                         VoiceSettingsProtocol.Request request, byte[] data) {
        requirePlatform(player);
        request.validateData(data);
        if (state.uploads.containsKey(player.getUUID())) {
            throw new VoiceException(VoiceException.Code.BUSY,
                    "a clone upload is already in progress");
        }
        if (state.uploads.size() >= MAX_UPLOADS_GLOBAL) {
            throw new VoiceException(VoiceException.Code.BUSY, "clone upload slots are full");
        }
        String worldId = ArchiveService.originWorldId(state.server);
        String messageId = "clone-" + request.requestId();
        VoiceMessageRef ref = request.cloneRef(messageId, worldId);
        long now = System.currentTimeMillis();
        Upload upload = new Upload(request.requestId(), request.prefix(), request.contentHash(),
                request.byteSize(), request.format(), request.durationMillis(),
                request.sampleRate(), ref, new VoiceChunkAssembler(ref), now + UPLOAD_TIMEOUT_MILLIS);
        state.uploads.put(player.getUUID(), upload);
        send(player, VoiceSettingsProtocol.Response.ack(request.requestId(),
                VoiceSettingsProtocol.Operation.CLONE_BEGIN));
    }

    private static void handleCloneChunk(State state, ServerPlayer player,
                                         VoiceSettingsProtocol.Request request, byte[] data) {
        Upload upload = state.uploads.get(player.getUUID());
        if (upload == null || !upload.requestId.equals(request.requestId())) {
            throw new VoiceException(VoiceException.Code.NOT_FOUND,
                    "no clone upload matches this request");
        }
        request.validateData(data);
        try {
            upload.assembler.accept(request.chunkIndex(), request.chunkCount(),
                    upload.ref, data);
        } catch (RuntimeException exception) {
            state.uploads.remove(player.getUUID());
            throw new VoiceException(VoiceException.Code.CORRUPT,
                    "clone chunk was rejected");
        }
    }

    private static void handleCloneCommit(State state, ServerPlayer player,
                                          VoiceSettingsProtocol.Request request, byte[] data) {
        request.validateData(data);
        // 上传期间可能被撤销平台权限：必须在任何解析/云提交前重新鉴权，
        // 拒绝时释放本次 upload，避免撤权后仍产生收费请求。
        try {
            requirePlatform(player);
        } catch (VoiceException exception) {
            state.uploads.remove(player.getUUID());
            throw exception;
        }
        Upload upload = state.uploads.get(player.getUUID());
        if (upload == null || !upload.requestId.equals(request.requestId())
                || !upload.assembler.isComplete()) {
            throw new VoiceException(VoiceException.Code.CONFLICT,
                    "clone upload is not complete");
        }
        byte[] audio = upload.assembler.audio();
        VoiceCloneSample sample;
        try {
            sample = VoiceCloneSample.parse(audio);
        } catch (VoiceException exception) {
            state.uploads.remove(player.getUUID());
            throw exception;
        } catch (RuntimeException exception) {
            state.uploads.remove(player.getUUID());
            throw new VoiceException(VoiceException.Code.AUDIO_INVALID,
                    "clone sample is invalid");
        }
        if (!sample.codec().equals(upload.format)
                || sample.byteSize() != upload.byteSize
                || sample.sampleRate() != upload.sampleRate
                || Math.abs((long) sample.durationMillis() - upload.durationMillis)
                > CLONE_DURATION_TOLERANCE_MILLIS) {
            state.uploads.remove(player.getUUID());
            throw new VoiceException(VoiceException.Code.AUDIO_INVALID,
                    "clone sample metadata does not match begin");
        }
        requireJobSlot(state, player, request);
        state.uploads.remove(player.getUUID());
        CompletableFuture<QwenTtsClient.VoiceCreation> future =
                VoiceSettingsService.client(state.server).createClonedVoice(
                        upload.prefix, sample.dataUri());
        startCreateJob(state, player, request, future, VoiceSettingsStore.VoiceKind.CLONED,
                upload.prefix);
    }

    private static void handleCancel(State state, ServerPlayer player,
                                     VoiceSettingsProtocol.Request request, byte[] data) {
        request.validateData(data);
        Upload upload = state.uploads.get(player.getUUID());
        if (upload != null && upload.requestId.equals(request.requestId())) {
            state.uploads.remove(player.getUUID());
        }
        Job job = state.jobs.get(player.getUUID());
        if (job != null && job.preview && job.requestId.equals(request.requestId())) {
            state.jobs.remove(player.getUUID());
            job.future.cancel(true);
        }
        // 已提交的云端 create 不取消：合法返回 id 仍需保存，避免重复收费。
        send(player, VoiceSettingsProtocol.Response.ack(request.requestId(),
                VoiceSettingsProtocol.Operation.CANCEL));
    }

    private static void handlePreview(State state, ServerPlayer player,
                                      VoiceSettingsProtocol.Request request, byte[] data) {
        request.validateData(data);
        String maid = request.maidId();
        if (maid == null) {
            requirePlatform(player);
        } else if (!mayRead(state.server, player, maid)) {
            throw new VoiceException(VoiceException.Code.OWNERSHIP,
                    "player may not preview this maid's voice");
        }
        requireJobSlot(state, player, request);
        String instruction = request.instruction();
        if (instruction == null) {
            // 未显式提供试听指令时读取已保存场景：女仆覆盖优先，否则全局默认。
            instruction = VoiceSettingsService.resolveInstruction(state.server,
                    player.getUUID(), maid);
        }
        CompletableFuture<QwenTtsClient.VoiceSynthesis> future =
                VoiceSettingsService.client(state.server).synthesize(
                        request.text(), request.voiceId(), instruction);
        startPreviewJob(state, player, request, future);
    }

    // ------------------------------------------------------------------
    // 异步任务
    // ------------------------------------------------------------------

    private static void startCreateJob(State state, ServerPlayer player,
                                       VoiceSettingsProtocol.Request request,
                                       CompletableFuture<QwenTtsClient.VoiceCreation> future,
                                       VoiceSettingsStore.VoiceKind kind, String prefix) {
        Job job = new Job(player.getUUID(), request.requestId(), request.operation(),
                false, future, System.currentTimeMillis() + JOB_TIMEOUT_MILLIS);
        state.jobs.put(player.getUUID(), job);
        future.whenComplete((creation, error) -> state.server.execute(
                () -> finishCreate(state, job, creation, error, kind, prefix)));
    }

    private static void startPreviewJob(State state, ServerPlayer player,
                                        VoiceSettingsProtocol.Request request,
                                        CompletableFuture<QwenTtsClient.VoiceSynthesis> future) {
        Job job = new Job(player.getUUID(), request.requestId(), request.operation(),
                true, future, System.currentTimeMillis() + JOB_TIMEOUT_MILLIS);
        state.jobs.put(player.getUUID(), job);
        future.whenComplete((synthesis, error) -> state.server.execute(
                () -> finishPreview(state, job, synthesis, error)));
    }

    private static void finishCreate(State state, Job job,
                                     QwenTtsClient.VoiceCreation creation, Throwable error,
                                     VoiceSettingsStore.VoiceKind kind, String prefix) {
        if (!isCurrent(state, job)) {
            return;
        }
        state.jobs.remove(job.owner);
        if (error != null) {
            sendError(state, job.owner, job.requestId, job.operation, codeOf(error));
            return;
        }
        if (creation == null || creation.voiceId() == null) {
            sendError(state, job.owner, job.requestId, job.operation,
                    VoiceException.Code.PARSE);
            return;
        }
        try {
            VoiceIds.validate(creation.voiceId());
        } catch (VoiceException exception) {
            sendError(state, job.owner, job.requestId, job.operation,
                    VoiceException.Code.PARSE);
            return;
        }
        VoiceException.Code saveError = null;
        try {
            VoiceSettingsService.recordCreated(state.server, creation.voiceId(),
                    creation.targetModel(), prefix, kind);
        } catch (VoiceException exception) {
            saveError = exception.code();
        } catch (RuntimeException exception) {
            saveError = VoiceException.Code.IO;
            HuhuTalk.LOGGER.error("[HuhuTalk] cannot save created voice metadata: {}",
                    exception.getClass().getSimpleName());
        }
        ServerPlayer player = online(state.server, job.owner);
        if (player == null) {
            return;
        }
        if (creation.previewAvailable()) {
            sendPreviewChunks(state, player, job, creation.previewMp3(), false);
        }
        send(player, VoiceSettingsProtocol.Response.created(job.requestId, job.operation,
                creation.voiceId(), saveError));
    }

    private static void finishPreview(State state, Job job,
                                      QwenTtsClient.VoiceSynthesis synthesis, Throwable error) {
        if (!isCurrent(state, job)) {
            return;
        }
        state.jobs.remove(job.owner);
        if (error != null) {
            sendError(state, job.owner, job.requestId, job.operation, codeOf(error));
            return;
        }
        ServerPlayer player = online(state.server, job.owner);
        if (player == null || synthesis == null) {
            return;
        }
        sendPreviewChunks(state, player, job, synthesis.mp3(), true);
    }

    private static void sendPreviewChunks(State state, ServerPlayer player, Job job,
                                          byte[] mp3, boolean reportError) {
        if (mp3 == null || mp3.length == 0) {
            return;
        }
        try {
            VoiceMp3Info info = VoiceMp3Info.parse(mp3);
            String worldId = ArchiveService.originWorldId(state.server);
            VoiceMessageRef ref = new VoiceMessageRef("preview-" + job.requestId,
                    VoiceUploadProtocol.sha256Hex(mp3), mp3.length, info.durationMillis(),
                    worldId);
            int chunks = VoiceProtocol.chunkCount(mp3.length);
            for (int index = 0; index < chunks; index++) {
                int start = index * VoiceProtocol.MAX_CHUNK_BYTES;
                int length = Math.min(VoiceProtocol.MAX_CHUNK_BYTES, mp3.length - start);
                byte[] chunk = Arrays.copyOfRange(mp3, start, start + length);
                send(player, VoiceSettingsProtocol.Response.preview(job.requestId, ref,
                        index, chunks, chunk));
            }
        } catch (VoiceException exception) {
            if (reportError) {
                sendError(state, job.owner, job.requestId, job.operation, exception.code());
            } else {
                HuhuTalk.LOGGER.warn("[HuhuTalk] created voice preview unavailable: {}",
                        exception.code());
            }
        } catch (RuntimeException exception) {
            if (reportError) {
                sendError(state, job.owner, job.requestId, job.operation,
                        VoiceException.Code.AUDIO_INVALID);
            } else {
                HuhuTalk.LOGGER.warn("[HuhuTalk] created voice preview invalid: {}",
                        exception.getClass().getSimpleName());
            }
        }
    }

    private static boolean isCurrent(State state, Job job) {
        return STATES.get(state.server) == state && state.jobs.get(job.owner) == job;
    }

    // ------------------------------------------------------------------
    // 快照 / 权限 / 回包
    // ------------------------------------------------------------------

    private static VoiceSettingsProtocol.Snapshot snapshot(ServerPlayer player, String maidId) {
        VoiceSettingsService.Snapshot source = VoiceSettingsService.snapshot(player, maidId);
        VoiceSettingsStore.Snapshot settings = source.settings();
        List<VoiceSettingsProtocol.Entry> library = new ArrayList<>();
        for (VoiceSettingsStore.VoiceEntry entry : settings.library()) {
            library.add(new VoiceSettingsProtocol.Entry(entry.voiceId(), entry.targetModel(),
                    entry.prefix(), VoiceSettingsProtocol.VoiceKind.valueOf(entry.kind().name()),
                    entry.createdAtEpochMillis()));
        }
        return new VoiceSettingsProtocol.Snapshot(
                VoiceSettingsProtocol.CredentialMode.valueOf(settings.mode().name()),
                settings.hasIndependentKey(), settings.workspaceId(),
                settings.defaultVoiceId(), settings.defaultInstruction(),
                source.maidVoiceId(), source.effectiveVoiceId(),
                source.maidInstruction(), source.effectiveInstruction(),
                source.canEditPlatform(), source.canEditMaid(), library);
    }

    private static boolean canEditSite(ServerPlayer player) {
        try {
            return player != null && GameModeUtil.canEditSite(player);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static void requirePlatform(ServerPlayer player) {
        if (!canEditSite(player)) {
            throw new VoiceException(VoiceException.Code.OWNERSHIP,
                    "player may not edit voice platform settings");
        }
    }

    private static boolean mayRead(MinecraftServer server, ServerPlayer player,
                                   String maidStableId) {
        try {
            return ArchiveAccess.mayRead(server, player, maidStableId);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static void requireJobSlot(State state, ServerPlayer player,
                                       VoiceSettingsProtocol.Request request) {
        if (state.jobs.containsKey(player.getUUID())
                || state.jobs.size() >= MAX_JOBS_GLOBAL) {
            throw new VoiceException(VoiceException.Code.BUSY,
                    "voice creation/preview slot is busy");
        }
    }

    private static ServerPlayer online(MinecraftServer server, UUID playerId) {
        ServerPlayer player = server.getPlayerList().getPlayer(playerId);
        if (player == null || player.getServer() != server
                || player.isRemoved() || !player.isAlive()) {
            return null;
        }
        return player;
    }

    private static void sendError(State state, UUID owner,
                                  VoiceSettingsProtocol.Request request,
                                  VoiceException.Code code) {
        ServerPlayer player = online(state.server, owner);
        if (player != null) {
            send(player, VoiceSettingsProtocol.Response.error(request.requestId(),
                    request.operation(), code));
        }
    }

    private static void sendError(State state, UUID owner, String requestId,
                                  VoiceSettingsProtocol.Operation operation,
                                  VoiceException.Code code) {
        ServerPlayer player = online(state.server, owner);
        if (player != null) {
            send(player, VoiceSettingsProtocol.Response.error(requestId, operation, code));
        }
    }

    private static void send(ServerPlayer player, VoiceSettingsProtocol.Response response) {
        if (player == null) {
            return;
        }
        try {
            PacketDistributor.sendToPlayer(player, S2CVoiceSettingsPacket.of(response));
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] dropped voice settings response: {}",
                    exception.getClass().getSimpleName());
        }
    }

    private static VoiceException.Code codeOf(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException || cause instanceof ExecutionException) {
            cause = cause.getCause();
        }
        if (cause instanceof VoiceException voiceException) {
            return voiceException.code();
        }
        if (cause instanceof CancellationException) {
            return VoiceException.Code.TIMEOUT;
        }
        return VoiceException.Code.IO;
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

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
        Iterator<Map.Entry<UUID, Upload>> uploads = state.uploads.entrySet().iterator();
        while (uploads.hasNext()) {
            if (now > uploads.next().getValue().expiresAt) {
                uploads.remove();
            }
        }
        Iterator<Map.Entry<UUID, Job>> jobs = state.jobs.entrySet().iterator();
        while (jobs.hasNext()) {
            Job job = jobs.next().getValue();
            if (now > job.deadline) {
                jobs.remove();
                job.future.cancel(true);
                sendError(state, job.owner, job.requestId, job.operation,
                        VoiceException.Code.TIMEOUT);
            }
        }
    }

    public static void onPlayerGone(UUID playerId) {
        if (playerId == null) {
            return;
        }
        for (State state : STATES.values()) {
            state.uploads.remove(playerId);
            Job job = state.jobs.get(playerId);
            if (job != null && job.preview) {
                state.jobs.remove(playerId);
                job.future.cancel(true);
            }
            // 已提交的 create 任务保留：返回的合法 id 仍需保存。
        }
    }

    public static void onServerStopping(MinecraftServer server) {
        if (server == null) {
            return;
        }
        State state = STATES.remove(server);
        if (state == null) {
            return;
        }
        for (Job job : state.jobs.values()) {
            job.future.cancel(true);
        }
        state.jobs.clear();
        state.uploads.clear();
    }

    private static State stateFor(MinecraftServer server) {
        return STATES.computeIfAbsent(server, State::new);
    }

    private static final class State {
        private final MinecraftServer server;
        private final Map<UUID, Upload> uploads = new HashMap<>();
        private final Map<UUID, Job> jobs = new HashMap<>();

        private State(MinecraftServer server) {
            this.server = server;
        }
    }

    private static final class Upload {
        private final String requestId;
        private final String prefix;
        private final String contentHash;
        private final int byteSize;
        private final String format;
        private final int durationMillis;
        private final int sampleRate;
        private final VoiceMessageRef ref;
        private final VoiceChunkAssembler assembler;
        private final long expiresAt;

        private Upload(String requestId, String prefix, String contentHash, int byteSize,
                       String format, int durationMillis, int sampleRate,
                       VoiceMessageRef ref, VoiceChunkAssembler assembler, long expiresAt) {
            this.requestId = requestId;
            this.prefix = prefix;
            this.contentHash = contentHash;
            this.byteSize = byteSize;
            this.format = format;
            this.durationMillis = durationMillis;
            this.sampleRate = sampleRate;
            this.ref = ref;
            this.assembler = assembler;
            this.expiresAt = expiresAt;
        }
    }

    private static final class Job {
        private final UUID owner;
        private final String requestId;
        private final VoiceSettingsProtocol.Operation operation;
        private final boolean preview;
        private final CompletableFuture<?> future;
        private final long deadline;

        private Job(UUID owner, String requestId,
                    VoiceSettingsProtocol.Operation operation, boolean preview,
                    CompletableFuture<?> future, long deadline) {
            this.owner = owner;
            this.requestId = requestId;
            this.operation = operation;
            this.preview = preview;
            this.future = future;
            this.deadline = deadline;
        }
    }
}
