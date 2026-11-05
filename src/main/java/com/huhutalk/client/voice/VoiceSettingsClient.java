package com.huhutalk.client.voice;

import com.huhutalk.common.voice.VoiceChunkAssembler;
import com.huhutalk.common.voice.VoiceCloneSample;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.network.C2SVoiceSettingsPacket;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 手机语音设置页的客户端控制器（主线程调用）。
 *
 * <p>每个 pending 只接受与自身 nonce 完全一致、且连接代次未改变的响应。快照/编辑/
 * 设置以安全 snapshot 终止；创建以 CREATED 终止并保留 createdId、可选预览 bytes 与
 * 固定存储错误；服务端 PREVIEW 分块完整组装后才终止。请求 future 有界超时，
 * 登出/换世界立即作废，绝不把旧连接结果交给新页面。</p>
 *
 * <p>本类不读文件、不写聊天档案、不触发 LLM；本地音频由 UI 在后台读取后以 bytes
 * 传入 {@link #cloneBytes(String, byte[])}。</p>
 */
public final class VoiceSettingsClient {

    private static final long REQUEST_TIMEOUT_MS = 20_000L;
    private static final long CREATE_TIMEOUT_MS = 120_000L;
    private static final int MAX_PENDING = 8;
    private static final byte[] NO_BYTES = new byte[0];

    private static final Map<String, Pending> PENDING = new LinkedHashMap<>();
    private static long epoch;

    private VoiceSettingsClient() {
    }

    public static synchronized CompletableFuture<Reply> snapshot(String maidId) {
        try {
            return sendSimple(VoiceSettingsProtocol.snapshot(
                    VoiceSettingsProtocol.newRequestId(), maidId));
        } catch (RuntimeException exception) {
            return completed(Reply.error(VoiceException.Code.VALIDATION));
        }
    }

    public static synchronized CompletableFuture<Reply> editPlatform(
            VoiceSettingsProtocol.CredentialMode mode, String independentApiKey,
            String workspaceId, String defaultVoiceId) {
        return editPlatform(mode, independentApiKey, workspaceId, defaultVoiceId, null);
    }

    public static synchronized CompletableFuture<Reply> editPlatform(
            VoiceSettingsProtocol.CredentialMode mode, String independentApiKey,
            String workspaceId, String defaultVoiceId, String defaultInstruction) {
        try {
            return sendSimple(VoiceSettingsProtocol.editPlatform(
                    VoiceSettingsProtocol.newRequestId(), mode, independentApiKey,
                    workspaceId, defaultVoiceId, defaultInstruction));
        } catch (RuntimeException exception) {
            return completed(Reply.error(VoiceException.Code.VALIDATION));
        }
    }

    public static synchronized CompletableFuture<Reply> setMaidVoice(String maidId,
                                                                    String voiceId) {
        return setMaidVoice(maidId, voiceId, null);
    }

    /**
     * 兼容旧入口：未提供 instruction 时字段缺省（保留服务端已存值），不传空串误清。
     * voiceId/instruction 至少一项；空串表示显式清除对应覆盖。
     */
    public static synchronized CompletableFuture<Reply> setMaidVoice(String maidId,
                                                                    String voiceId,
                                                                    String instruction) {
        try {
            return sendSimple(VoiceSettingsProtocol.setMaid(
                    VoiceSettingsProtocol.newRequestId(), maidId, voiceId, instruction));
        } catch (RuntimeException exception) {
            return completed(Reply.error(VoiceException.Code.VALIDATION));
        }
    }

    public static synchronized CompletableFuture<Reply> design(String prefix, String prompt,
                                                              String previewText) {
        try {
            return sendCreate(VoiceSettingsProtocol.design(
                    VoiceSettingsProtocol.newRequestId(), prefix, prompt, previewText));
        } catch (RuntimeException exception) {
            return completed(Reply.error(VoiceException.Code.VALIDATION));
        }
    }

    public static synchronized CompletableFuture<Reply> cloneUrl(String prefix, String url) {
        try {
            return sendCreate(VoiceSettingsProtocol.cloneUrl(
                    VoiceSettingsProtocol.newRequestId(), prefix, url));
        } catch (RuntimeException exception) {
            return completed(Reply.error(VoiceException.Code.VALIDATION));
        }
    }

    /**
     * 提交本地 WAV/MP3 bytes。调用方负责在后台线程完成有界文件读取；这里立即做
     * {@link VoiceCloneSample} 校验，BEGIN 收到 ACK 后才按同一 nonce 发 chunk + commit。
     */
    public static synchronized CompletableFuture<Reply> cloneBytes(String prefix,
                                                                   byte[] audio) {
        if (PENDING.size() >= MAX_PENDING) {
            return completed(Reply.error(VoiceException.Code.BUSY));
        }
        VoiceCloneSample sample;
        byte[] bytes;
        try {
            if (audio == null || audio.length == 0) {
                return completed(Reply.error(VoiceException.Code.AUDIO_EMPTY));
            }
            bytes = audio.clone();
            sample = VoiceCloneSample.parse(bytes);
        } catch (VoiceException exception) {
            return completed(Reply.error(exception.code()));
        } catch (RuntimeException exception) {
            return completed(Reply.error(VoiceException.Code.AUDIO_INVALID));
        }
        String requestId = VoiceSettingsProtocol.newRequestId();
        try {
            VoiceSettingsProtocol.Request begin = VoiceSettingsProtocol.cloneBegin(
                    requestId, prefix, VoiceUploadProtocol.sha256Hex(bytes), bytes.length,
                    sample.codec(), (int) sample.durationMillis(), sample.sampleRate());
            CompletableFuture<Reply> result = new CompletableFuture<>();
            Pending pending = new Pending(epoch, requestId,
                    VoiceSettingsProtocol.Operation.CLONE_BEGIN, Kind.CLONE, result,
                    System.currentTimeMillis() + CREATE_TIMEOUT_MS);
            pending.cloneAudio = bytes;
            pending.cloneStage = CloneStage.BEGIN;
            register(pending);
            send(begin, NO_BYTES);
            return result;
        } catch (RuntimeException exception) {
            return completed(Reply.error(VoiceException.Code.VALIDATION));
        }
    }

    public static synchronized CompletableFuture<Reply> preview(String maidId, String voiceId,
                                                                String text) {
        return preview(maidId, voiceId, text, null);
    }

    /**
     * 试听时可显式传 instruction（包括空串）覆盖已保存场景；null 表示字段缺省，
     * 服务端按当前女仆/全局默认解析。
     */
    public static synchronized CompletableFuture<Reply> preview(String maidId, String voiceId,
                                                                String text,
                                                                String instruction) {
        try {
            return sendPreview(VoiceSettingsProtocol.preview(
                    VoiceSettingsProtocol.newRequestId(), maidId, voiceId, text, instruction));
        } catch (RuntimeException exception) {
            return completed(Reply.error(VoiceException.Code.VALIDATION));
        }
    }

    /** 页面离开/切 scope：尽力通知服务端释放上传/预览，并完成所有本地 pending。 */
    public static synchronized void cancel() {
        List<Pending> pending = new ArrayList<>(PENDING.values());
        PENDING.clear();
        for (Pending item : pending) {
            sendCancelQuietly(item.requestId);
            item.result.complete(Reply.error(VoiceException.Code.IO));
        }
    }

    /** 断线/登出/换世界：递增代次，旧连接响应永远不会匹配新 pending。 */
    public static synchronized void onConnectionReset() {
        epoch++;
        List<Pending> pending = new ArrayList<>(PENDING.values());
        PENDING.clear();
        for (Pending item : pending) {
            item.result.complete(Reply.error(VoiceException.Code.IO));
        }
    }

    /** 每客户端 tick：有界超时；外部取消的 future 也一并清理。 */
    public static synchronized void tick() {
        long now = System.currentTimeMillis();
        List<Pending> expired = new ArrayList<>();
        var iterator = PENDING.values().iterator();
        while (iterator.hasNext()) {
            Pending pending = iterator.next();
            if (pending.result.isDone() || now > pending.deadline) {
                iterator.remove();
                expired.add(pending);
            }
        }
        for (Pending pending : expired) {
            if (pending.kind == Kind.CLONE || pending.kind == Kind.PREVIEW) {
                sendCancelQuietly(pending.requestId);
            }
            pending.result.complete(Reply.error(VoiceException.Code.TIMEOUT));
        }
    }

    /** 网络处理器投递入口；只处理当前连接、当前 nonce 的响应。 */
    public static synchronized void onResponse(VoiceSettingsProtocol.Response response) {
        if (response == null) {
            return;
        }
        Pending pending = PENDING.get(response.requestId());
        if (pending == null || pending.epoch != epoch) {
            return;
        }
        // 克隆同一 nonce 依次使用 CLONE_BEGIN/CHUNK/COMMIT，创建成功的预览分块 operation
        // 也是 PREVIEW；nonce 已唯一，非 SIMPLE 只按 requestId + 连接代次匹配。
        // SIMPLE 的 EDIT/SET 合法终止是服务端同一 nonce 的 SNAPSHOT（operation=SNAPSHOT），
        // 必须接受；其他不匹配 op 的响应仍丢弃。
        if (pending.kind == Kind.SIMPLE
                && response.status() != VoiceSettingsProtocol.Status.SNAPSHOT
                && pending.operation != response.operation()) {
            return;
        }
        pending.deadline = System.currentTimeMillis()
                + (pending.kind == Kind.SIMPLE ? REQUEST_TIMEOUT_MS : CREATE_TIMEOUT_MS);
        switch (response.status()) {
            case ACK -> handleAck(pending, response);
            case SNAPSHOT -> {
                if (pending.kind == Kind.SIMPLE && response.snapshot() != null) {
                    finish(pending, Reply.snapshot(response.snapshot()));
                }
            }
            case CREATED -> handleCreated(pending, response);
            case PREVIEW -> handlePreview(pending, response);
            case ERROR -> {
                if (pending.kind == Kind.CLONE || pending.kind == Kind.PREVIEW) {
                    sendCancelQuietly(pending.requestId);
                }
                finish(pending, Reply.error(response.error() == null
                        ? VoiceException.Code.IO : response.error()));
            }
        }
    }

    private static void handleAck(Pending pending, VoiceSettingsProtocol.Response response) {
        if (pending.kind != Kind.CLONE || pending.cloneStage != CloneStage.BEGIN) {
            // 迟到/重复 ACK 不能误完成 commit，也不能改变后续阶段。
            return;
        }
        pending.cloneStage = CloneStage.CHUNKS;
        try {
            sendCloneChunksAndCommit(pending);
        } catch (RuntimeException exception) {
            finish(pending, Reply.error(VoiceException.Code.IO));
        }
    }

    private static void sendCloneChunksAndCommit(Pending pending) {
        byte[] audio = pending.cloneAudio;
        int count = VoiceProtocol.chunkCount(audio.length);
        for (int index = 0; index < count; index++) {
            int start = index * VoiceProtocol.MAX_CHUNK_BYTES;
            int length = Math.min(VoiceProtocol.MAX_CHUNK_BYTES, audio.length - start);
            byte[] chunk = Arrays.copyOfRange(audio, start, start + length);
            send(VoiceSettingsProtocol.cloneChunk(pending.requestId, index, count), chunk);
        }
        pending.cloneAudio = null;
        pending.cloneStage = CloneStage.COMMIT;
        send(VoiceSettingsProtocol.cloneCommit(pending.requestId), NO_BYTES);
    }

    private static void handleCreated(Pending pending, VoiceSettingsProtocol.Response response) {
        if (pending.kind != Kind.CREATE && pending.kind != Kind.CLONE) {
            return;
        }
        String createdId = response.createdId();
        if (createdId == null) {
            finish(pending, Reply.error(VoiceException.Code.PARSE));
            return;
        }
        byte[] bytes = assembledPreview(pending);
        finish(pending, Reply.created(createdId, response.error(), bytes));
    }

    private static void handlePreview(Pending pending,
                                      VoiceSettingsProtocol.Response response) {
        if (pending.kind != Kind.PREVIEW && pending.kind != Kind.CREATE
                && pending.kind != Kind.CLONE) {
            return;
        }
        if (pending.previewBroken) {
            return;
        }
        try {
            if (pending.assembler == null) {
                if (response.previewRef() == null) {
                    markPreviewProblem(pending);
                    return;
                }
                pending.assembler = new VoiceChunkAssembler(response.previewRef());
            }
            VoiceChunkAssembler.Result result = pending.assembler.accept(
                    response.chunkIndex(), response.chunkCount(), response.previewRef(),
                    response.data());
            if (result == VoiceChunkAssembler.Result.COMPLETE
                    && pending.kind == Kind.PREVIEW) {
                finish(pending, Reply.preview(pending.assembler.audio()));
            }
        } catch (RuntimeException exception) {
            markPreviewProblem(pending);
        }
    }

    /**
     * 创建/克隆的坏预览只丢弃预览，不允许提前结束 pending 丢掉已提交的云创建 ID；
     * 单独 PREVIEW 请求没有后续 CREATED 可等，仍按固定 CORRUPT 结束。
     */
    private static void markPreviewProblem(Pending pending) {
        if (pending.kind == Kind.PREVIEW) {
            finish(pending, Reply.error(VoiceException.Code.CORRUPT));
            return;
        }
        pending.previewBroken = true;
        pending.assembler = null;
    }

    private static byte[] assembledPreview(Pending pending) {
        if (pending.assembler == null || !pending.assembler.isComplete()) {
            return NO_BYTES;
        }
        try {
            return pending.assembler.audio();
        } catch (RuntimeException exception) {
            return NO_BYTES;
        }
    }

    private static CompletableFuture<Reply> sendSimple(VoiceSettingsProtocol.Request request) {
        if (PENDING.size() >= MAX_PENDING) {
            return completed(Reply.error(VoiceException.Code.BUSY));
        }
        CompletableFuture<Reply> result = new CompletableFuture<>();
        Pending pending = new Pending(epoch, request.requestId(), request.operation(),
                Kind.SIMPLE, result, System.currentTimeMillis() + REQUEST_TIMEOUT_MS);
        register(pending);
        try {
            send(request, NO_BYTES);
        } catch (RuntimeException exception) {
            finish(pending, Reply.error(VoiceException.Code.IO));
        }
        return result;
    }

    private static CompletableFuture<Reply> sendCreate(VoiceSettingsProtocol.Request request) {
        if (PENDING.size() >= MAX_PENDING) {
            return completed(Reply.error(VoiceException.Code.BUSY));
        }
        CompletableFuture<Reply> result = new CompletableFuture<>();
        Pending pending = new Pending(epoch, request.requestId(), request.operation(),
                Kind.CREATE, result, System.currentTimeMillis() + CREATE_TIMEOUT_MS);
        register(pending);
        try {
            send(request, NO_BYTES);
        } catch (RuntimeException exception) {
            finish(pending, Reply.error(VoiceException.Code.IO));
        }
        return result;
    }

    private static CompletableFuture<Reply> sendPreview(VoiceSettingsProtocol.Request request) {
        if (PENDING.size() >= MAX_PENDING) {
            return completed(Reply.error(VoiceException.Code.BUSY));
        }
        CompletableFuture<Reply> result = new CompletableFuture<>();
        Pending pending = new Pending(epoch, request.requestId(), request.operation(),
                Kind.PREVIEW, result, System.currentTimeMillis() + CREATE_TIMEOUT_MS);
        register(pending);
        try {
            send(request, NO_BYTES);
        } catch (RuntimeException exception) {
            finish(pending, Reply.error(VoiceException.Code.IO));
        }
        return result;
    }

    private static void register(Pending pending) {
        PENDING.put(pending.requestId, pending);
    }

    private static void finish(Pending pending, Reply reply) {
        if (PENDING.get(pending.requestId) == pending) {
            PENDING.remove(pending.requestId);
        }
        pending.assembler = null;
        pending.cloneAudio = null;
        pending.result.complete(reply);
    }

    private static void send(VoiceSettingsProtocol.Request request, byte[] data) {
        PacketDistributor.sendToServer(new C2SVoiceSettingsPacket(request.toJson(), data));
    }

    private static void sendCancelQuietly(String requestId) {
        try {
            send(VoiceSettingsProtocol.cancel(requestId), NO_BYTES);
        } catch (RuntimeException ignored) {
            // 连接已断开时取消包不可达；本地 pending 仍必须结束。
        }
    }

    private static CompletableFuture<Reply> completed(Reply reply) {
        return CompletableFuture.completedFuture(reply);
    }

    /** 客户端安全回复；previewBytes 防御性复制，toString 不打印音频/快照 JSON。 */
    public record Reply(VoiceSettingsProtocol.Snapshot snapshot, String createdId,
                        VoiceException.Code error, byte[] previewBytes) {

        public Reply {
            previewBytes = previewBytes == null ? NO_BYTES : previewBytes.clone();
        }

        public static Reply snapshot(VoiceSettingsProtocol.Snapshot snapshot) {
            return new Reply(snapshot, null, null, NO_BYTES);
        }

        public static Reply created(String createdId, VoiceException.Code error,
                                    byte[] previewBytes) {
            return new Reply(null, createdId, error, previewBytes);
        }

        public static Reply preview(byte[] previewBytes) {
            return new Reply(null, null, null, previewBytes);
        }

        public static Reply error(VoiceException.Code error) {
            return new Reply(null, null, error, NO_BYTES);
        }

        @Override
        public byte[] previewBytes() {
            return previewBytes.length == 0 ? NO_BYTES : previewBytes.clone();
        }

        public int previewByteSize() {
            return previewBytes.length;
        }

        public boolean ok() {
            return error == null;
        }

        @Override
        public String toString() {
            return "VoiceSettingsReply[hasSnapshot=" + (snapshot != null)
                    + ", hasCreatedId=" + (createdId != null)
                    + ", error=" + error
                    + ", previewBytes=" + previewBytes.length + "]";
        }
    }

    private enum Kind {
        SIMPLE,
        CREATE,
        PREVIEW,
        CLONE
    }

    private enum CloneStage {
        BEGIN,
        CHUNKS,
        COMMIT
    }

    private static final class Pending {
        private final long epoch;
        private final String requestId;
        private final VoiceSettingsProtocol.Operation operation;
        private final Kind kind;
        private final CompletableFuture<Reply> result;
        private long deadline;
        private CloneStage cloneStage;
        private byte[] cloneAudio;
        private VoiceChunkAssembler assembler;
        private boolean previewBroken;

        private Pending(long epoch, String requestId,
                        VoiceSettingsProtocol.Operation operation, Kind kind,
                        CompletableFuture<Reply> result, long deadline) {
            this.epoch = epoch;
            this.requestId = requestId;
            this.operation = operation;
            this.kind = kind;
            this.result = result;
            this.deadline = deadline;
        }
    }
}
