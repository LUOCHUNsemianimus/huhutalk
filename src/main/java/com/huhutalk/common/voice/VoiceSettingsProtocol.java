package com.huhutalk.common.voice;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.huhutalk.core.voice.VoiceException;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 手机语音设置页的冻结纯 Java 协议（不依赖 Minecraft）。
 *
 * <p>本类只包含请求/响应的严格 JSON 编解码、二进制 shape 校验和纯数据快照 DTO；
 * 不做网络注册、权限判断、云请求、分块状态机或 UI。后续的 C2S/S2C packet、
 * controller 和 client 都复用这里的 {@link Operation}、{@link Request}、
 * {@link Response} 与 {@link Snapshot}。</p>
 *
 * <h2>边界</h2>
 * <ul>
 *   <li>C2S JSON 不超过 {@value #MAX_REQUEST_BYTES} 字节；S2C 元数据不超过
 *       {@value #MAX_RESPONSE_METADATA_BYTES} 字节（可容纳 100 条音色）。</li>
 *   <li>任何二进制块不超过 {@value #MAX_BINARY_BYTES} 字节，克隆样本总量不超过
 *       {@value #MAX_CLONE_AUDIO_BYTES} 字节。</li>
 *   <li>按 op 白名单接受字段；未知字段、错误类型、非整数、缺失必需字段、超长
 *       字符串、越界数字一律拒绝。</li>
 *   <li>安全快照结构固定，<b>没有</b> apiKey 字段；响应错误只携带
 *       {@link VoiceException.Code}，绝不携带 HTTP 正文或 key。</li>
 *   <li>{@code toString()} 不输出原始 JSON、apiKey、音频或快照正文。</li>
 * </ul>
 */
public final class VoiceSettingsProtocol {

    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_REQUEST_BYTES = 12_000;
    public static final int MAX_RESPONSE_METADATA_BYTES = 64 * 1024;
    public static final int MAX_BINARY_BYTES = 24 * 1024;
    public static final int MAX_CLONE_AUDIO_BYTES = 2 * 1024 * 1024;
    public static final int MIN_CLONE_DURATION_MILLIS = 5_000;
    public static final int MAX_CLONE_DURATION_MILLIS = 60_000;
    public static final int MAX_CHUNKS =
            (MAX_CLONE_AUDIO_BYTES + MAX_BINARY_BYTES - 1) / MAX_BINARY_BYTES;
    public static final int MAX_REQUEST_ID_CHARS = 64;
    public static final int MAX_MAID_ID_CHARS = 128;
    public static final int MAX_VOICE_ID_CHARS = VoiceIds.MAX_LENGTH;
    public static final int MAX_WORKSPACE_CHARS = 64;
    public static final int MAX_TEXT_CHARS = 500;
    public static final int MAX_INSTRUCTION_CHARS = VoiceExpression.MAX_INSTRUCTION_CHARS;
    public static final int MAX_PROMPT_CHARS = 500;
    public static final int MIN_PREVIEW_TEXT_CHARS = 15;
    public static final int MAX_PREVIEW_TEXT_CHARS = 200;
    public static final int MAX_PREFIX_CHARS = 10;
    public static final int MAX_URL_CHARS = 2_048;
    public static final int MAX_API_KEY_CHARS = 4_096;
    public static final int MAX_LIBRARY_ENTRIES = 100;
    public static final int MAX_MODEL_CHARS = 128;

    private static final Gson GSON = new Gson();
    private static final Pattern REQUEST_ID =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
    private static final Pattern INTEGER = Pattern.compile("-?\\d{1,9}");
    private static final Pattern LONG_INTEGER = Pattern.compile("-?\\d{1,19}");
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern PREFIX = Pattern.compile("[A-Za-z0-9]{1,10}");
    private static final Pattern MAID_ID =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0," + (MAX_MAID_ID_CHARS - 1) + "}");
    private static final byte[] NO_DATA = new byte[0];

    private static final Set<String> COMMON_FIELDS = Set.of(
            "schemaVersion", "requestId", "operation");
    private static final Set<String> SNAPSHOT_FIELDS = Set.of(
            "schemaVersion", "requestId", "operation", "maidStableId");
    private static final Set<String> EDIT_PLATFORM_FIELDS = Set.of(
            "schemaVersion", "requestId", "operation", "mode", "independentApiKey",
            "workspaceId", "defaultVoiceId", "defaultInstruction");
    private static final Set<String> SET_MAID_FIELDS = Set.of(
            "schemaVersion", "requestId", "operation", "maidStableId", "voiceId",
            "instruction");
    private static final Set<String> DESIGN_FIELDS = Set.of(
            "schemaVersion", "requestId", "operation", "prefix", "prompt", "previewText");
    private static final Set<String> CLONE_URL_FIELDS = Set.of(
            "schemaVersion", "requestId", "operation", "prefix", "url");
    private static final Set<String> CLONE_BEGIN_FIELDS = Set.of(
            "schemaVersion", "requestId", "operation", "prefix", "contentHash",
            "byteSize", "format", "durationMillis", "sampleRate");
    private static final Set<String> CLONE_CHUNK_FIELDS = Set.of(
            "schemaVersion", "requestId", "operation", "chunkIndex", "chunkCount");
    private static final Set<String> PREVIEW_FIELDS = Set.of(
            "schemaVersion", "requestId", "operation", "maidStableId", "voiceId", "text",
            "instruction");

    private static final Set<String> RESPONSE_FIELDS = Set.of(
            "schemaVersion", "requestId", "operation", "status", "error", "snapshot",
            "createdId", "previewRef", "chunkIndex", "chunkCount", "dataLength");
    private static final Set<String> SNAPSHOT_JSON_FIELDS = Set.of(
            "credentialMode", "hasIndependentKey", "workspaceId", "defaultVoiceId",
            "defaultInstruction", "maidVoiceId", "effectiveVoiceId",
            "maidInstruction", "effectiveInstruction", "canEditPlatform", "canEditMaid",
            "library");
    private static final Set<String> ENTRY_FIELDS = Set.of(
            "voiceId", "targetModel", "prefix", "kind", "createdAtEpochMillis");
    private static final Set<String> REF_FIELDS = Set.of(
            "messageId", "contentHash", "byteSize", "durationMillis", "serverWorldId");

    private VoiceSettingsProtocol() {
    }

    /** 所有允许的设置操作。 */
    public enum Operation {
        SNAPSHOT,
        EDIT_PLATFORM,
        SET_MAID,
        DESIGN,
        CLONE_URL,
        CLONE_BEGIN,
        CLONE_CHUNK,
        CLONE_COMMIT,
        CANCEL,
        PREVIEW
    }

    /** S2C 响应的互斥载荷类型。 */
    public enum Status {
        SNAPSHOT,
        CREATED,
        PREVIEW,
        ACK,
        ERROR
    }

    /** 与 Store 的凭据模式按名称映射；本协议不依赖 core 的 MC 类型。 */
    public enum CredentialMode {
        LEGACY_ALIYUN,
        INDEPENDENT
    }

    /** 已创建音色的来源。 */
    public enum VoiceKind {
        DESIGNED,
        CLONED
    }

    // ------------------------------------------------------------------
    // Request
    // ------------------------------------------------------------------

    /**
     * 一条已严格校验的 C2S 请求。内部保存 {@link JsonObject} 的深拷贝，对外只提供
     * 只读 typed getter；{@link #json()} 也返回副本。
     */
    public static final class Request {

        private final JsonObject json;
        private final Operation operation;
        private final String requestId;
        private final String maidId;

        private Request(JsonObject object) {
            Operation parsed = parseOperation(requireString(object, "operation", 32));
            requireOnly(object, fieldSet(parsed), "voice settings request");
            requireSchema(object);
            String request = requireRequestId(requireString(object, "requestId",
                    MAX_REQUEST_ID_CHARS));
            String maid = optionalMaid(object);
            switch (parsed) {
                case SNAPSHOT -> {
                }
                case EDIT_PLATFORM -> {
                    parseCredentialMode(requireString(object, "mode", 32));
                    requireOptionalApiKey(object);
                    requireOptionalValue(object, "workspaceId", MAX_WORKSPACE_CHARS);
                    requireOptionalValue(object, "defaultVoiceId", MAX_VOICE_ID_CHARS);
                    requireOptionalInstruction(object, "defaultInstruction");
                }
                case SET_MAID -> {
                    if (maid == null) {
                        throw validation("SET_MAID requires maidStableId");
                    }
                    String voice = optionalVoiceId(object, "voiceId");
                    String instruction = validateOptionalInstruction(object, "instruction");
                    if (voice == null && instruction == null) {
                        throw validation("SET_MAID requires voiceId or instruction");
                    }
                }
                case DESIGN -> {
                    requirePrefix(requireString(object, "prefix", MAX_PREFIX_CHARS));
                    requireBoundedText(object, "prompt", 1, MAX_PROMPT_CHARS);
                    requireBoundedText(object, "previewText",
                            MIN_PREVIEW_TEXT_CHARS, MAX_PREVIEW_TEXT_CHARS);
                }
                case CLONE_URL -> {
                    requirePrefix(requireString(object, "prefix", MAX_PREFIX_CHARS));
                    requireHttpsUrl(requireString(object, "url", MAX_URL_CHARS));
                }
                case CLONE_BEGIN -> {
                    requirePrefix(requireString(object, "prefix", MAX_PREFIX_CHARS));
                    requireHash(requireString(object, "contentHash", 64));
                    int bytes = requireInt(object, "byteSize");
                    if (bytes <= 0 || bytes > MAX_CLONE_AUDIO_BYTES) {
                        throw validation("CLONE_BEGIN byteSize is out of range");
                    }
                    requireCloneFormat(requireString(object, "format", 8));
                    int duration = requireInt(object, "durationMillis");
                    if (duration < MIN_CLONE_DURATION_MILLIS
                            || duration > MAX_CLONE_DURATION_MILLIS) {
                        throw validation("CLONE_BEGIN durationMillis is out of range");
                    }
                    int sampleRate = requireInt(object, "sampleRate");
                    if (sampleRate <= 0 || sampleRate > 192_000) {
                        throw validation("CLONE_BEGIN sampleRate is out of range");
                    }
                }
                case CLONE_CHUNK -> {
                    int count = requireInt(object, "chunkCount");
                    if (count < 1 || count > MAX_CHUNKS) {
                        throw validation("CLONE_CHUNK chunkCount is out of range");
                    }
                    int index = requireInt(object, "chunkIndex");
                    if (index < 0 || index >= count) {
                        throw validation("CLONE_CHUNK chunkIndex is out of range");
                    }
                }
                case CLONE_COMMIT, CANCEL -> {
                }
                case PREVIEW -> {
                    requireVoiceId(object, "voiceId", false);
                    requireBoundedText(object, "text", 1, MAX_TEXT_CHARS);
                    requireOptionalInstruction(object, "instruction");
                }
            }
            this.operation = parsed;
            this.requestId = request;
            this.maidId = maid;
            this.json = object.deepCopy();
        }

        public Operation operation() {
            return operation;
        }

        public String requestId() {
            return requestId;
        }

        /** SNAPSHOT / PREVIEW 可为 null，其余操作按白名单决定。 */
        public String maidId() {
            return maidId;
        }

        public String mode() {
            return optionalString(json, "mode", 32);
        }

        /** 只在 EDIT_PLATFORM 存在；null 表示保留，空串表示清除。 */
        public String independentApiKey() {
            return optionalString(json, "independentApiKey", MAX_API_KEY_CHARS);
        }

        public String workspaceId() {
            return optionalString(json, "workspaceId", MAX_WORKSPACE_CHARS);
        }

        public String defaultVoiceId() {
            return optionalString(json, "defaultVoiceId", MAX_VOICE_ID_CHARS);
        }

        /** 只在 EDIT_PLATFORM 存在；null 表示保留，空串表示清除。 */
        public String defaultInstruction() {
            return optionalString(json, "defaultInstruction", MAX_INSTRUCTION_CHARS);
        }

        public String voiceId() {
            return optionalString(json, "voiceId", MAX_VOICE_ID_CHARS);
        }

        /** SET_MAID / PREVIEW 可选；null 表示未提供，空串表示显式无指令。 */
        public String instruction() {
            return optionalString(json, "instruction", MAX_INSTRUCTION_CHARS);
        }

        public String prefix() {
            return optionalString(json, "prefix", MAX_PREFIX_CHARS);
        }

        public String prompt() {
            return optionalString(json, "prompt", MAX_PROMPT_CHARS);
        }

        public String previewText() {
            return optionalString(json, "previewText", MAX_PREVIEW_TEXT_CHARS);
        }

        public String url() {
            return optionalString(json, "url", MAX_URL_CHARS);
        }

        public String contentHash() {
            return optionalString(json, "contentHash", 64);
        }

        public int byteSize() {
            return requireInt(json, "byteSize");
        }

        public String format() {
            return optionalString(json, "format", 8);
        }

        public int durationMillis() {
            return requireInt(json, "durationMillis");
        }

        public int sampleRate() {
            return requireInt(json, "sampleRate");
        }

        public int chunkIndex() {
            return requireInt(json, "chunkIndex");
        }

        public int chunkCount() {
            return requireInt(json, "chunkCount");
        }

        public String text() {
            return optionalString(json, "text", MAX_TEXT_CHARS);
        }

        /**
         * CLONE_BEGIN 的受控 ref，可直接用于 {@link VoiceChunkAssembler}；调用方提供
         * 本次上传的本地 id 与世界 id，不伪装成已有 archive 资产。
         */
        public VoiceMessageRef cloneRef(String messageId, String serverWorldId) {
            requireOperation(Operation.CLONE_BEGIN);
            return new VoiceMessageRef(messageId, contentHash(), byteSize(),
                    durationMillis(), serverWorldId);
        }

        /** 校验网络包独立二进制字段：只有 CLONE_CHUNK 可携带 1..24 KiB。 */
        public void validateData(byte[] data) {
            if (operation == Operation.CLONE_CHUNK) {
                if (data == null || data.length == 0 || data.length > MAX_BINARY_BYTES) {
                    throw validation("CLONE_CHUNK data is out of range");
                }
                return;
            }
            if (data != null && data.length != 0) {
                throw validation(operation + " must not carry binary data");
            }
        }

        public JsonObject json() {
            return json.deepCopy();
        }

        public String toJson() {
            String encoded = GSON.toJson(json);
            if (utf8Length(encoded) > MAX_REQUEST_BYTES) {
                throw validation("voice settings request exceeds "
                        + MAX_REQUEST_BYTES + " bytes");
            }
            return encoded;
        }

        public static Request decodeJson(String text) {
            return new Request(parseObject(text, MAX_REQUEST_BYTES,
                    "voice settings request"));
        }

        private void requireOperation(Operation expected) {
            if (operation != expected) {
                throw validation("voice settings request is not " + expected);
            }
        }

        @Override
        public String toString() {
            return "VoiceSettingsRequest[operation=" + operation
                    + ", requestId=" + requestId + "]";
        }
    }

    public static Request snapshot(String requestId, String maidStableId) {
        JsonObject object = common(requestId, Operation.SNAPSHOT);
        addOptional(object, "maidStableId", maidStableId);
        return new Request(object);
    }

    public static Request editPlatform(String requestId, CredentialMode mode,
                                       String independentApiKey, String workspaceId,
                                       String defaultVoiceId) {
        return editPlatform(requestId, mode, independentApiKey, workspaceId,
                defaultVoiceId, null);
    }

    public static Request editPlatform(String requestId, CredentialMode mode,
                                       String independentApiKey, String workspaceId,
                                       String defaultVoiceId, String defaultInstruction) {
        Objects.requireNonNull(mode, "mode");
        JsonObject object = common(requestId, Operation.EDIT_PLATFORM);
        object.addProperty("mode", mode.name());
        addOptional(object, "independentApiKey", independentApiKey);
        addOptional(object, "workspaceId", workspaceId);
        addOptional(object, "defaultVoiceId", defaultVoiceId);
        addOptional(object, "defaultInstruction", defaultInstruction);
        return new Request(object);
    }

    /** 兼容旧 builder：只设置音色，未提供的 instruction 字段保持缺省。 */
    public static Request setMaid(String requestId, String maidStableId, String voiceId) {
        JsonObject object = common(requestId, Operation.SET_MAID);
        object.addProperty("maidStableId", maidStableId);
        object.addProperty("voiceId", voiceId);
        return new Request(object);
    }

    /**
     * 新 builder：voiceId / instruction 都可为 null 表示保留；至少提供一项。
     * 空串表示显式清除对应覆盖。
     */
    public static Request setMaid(String requestId, String maidStableId, String voiceId,
                                  String instruction) {
        JsonObject object = common(requestId, Operation.SET_MAID);
        object.addProperty("maidStableId", maidStableId);
        addOptional(object, "voiceId", voiceId);
        addOptional(object, "instruction", instruction);
        return new Request(object);
    }

    public static Request design(String requestId, String prefix, String prompt,
                                 String previewText) {
        JsonObject object = common(requestId, Operation.DESIGN);
        object.addProperty("prefix", prefix);
        object.addProperty("prompt", prompt);
        object.addProperty("previewText", previewText);
        return new Request(object);
    }

    public static Request cloneUrl(String requestId, String prefix, String url) {
        JsonObject object = common(requestId, Operation.CLONE_URL);
        object.addProperty("prefix", prefix);
        object.addProperty("url", url);
        return new Request(object);
    }

    public static Request cloneBegin(String requestId, String prefix, String contentHash,
                                     int byteSize, String format, int durationMillis,
                                     int sampleRate) {
        JsonObject object = common(requestId, Operation.CLONE_BEGIN);
        object.addProperty("prefix", prefix);
        object.addProperty("contentHash", contentHash);
        object.addProperty("byteSize", byteSize);
        object.addProperty("format", format);
        object.addProperty("durationMillis", durationMillis);
        object.addProperty("sampleRate", sampleRate);
        return new Request(object);
    }

    public static Request cloneChunk(String requestId, int chunkIndex, int chunkCount) {
        JsonObject object = common(requestId, Operation.CLONE_CHUNK);
        object.addProperty("chunkIndex", chunkIndex);
        object.addProperty("chunkCount", chunkCount);
        return new Request(object);
    }

    public static Request cloneCommit(String requestId) {
        return new Request(common(requestId, Operation.CLONE_COMMIT));
    }

    public static Request cancel(String requestId) {
        return new Request(common(requestId, Operation.CANCEL));
    }

    public static Request preview(String requestId, String maidStableId, String voiceId,
                                  String text) {
        return preview(requestId, maidStableId, voiceId, text, null);
    }

    public static Request preview(String requestId, String maidStableId, String voiceId,
                                  String text, String instruction) {
        JsonObject object = common(requestId, Operation.PREVIEW);
        addOptional(object, "maidStableId", maidStableId);
        object.addProperty("voiceId", voiceId);
        object.addProperty("text", text);
        addOptional(object, "instruction", instruction);
        return new Request(object);
    }

    /** 随机 nonce；32 个十六进制字符，满足 requestId 安全模式。 */
    public static String newRequestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    // ------------------------------------------------------------------
    // Response
    // ------------------------------------------------------------------

    /**
     * 一条 S2C 响应。快照、创建 id、预览 ref/分块、错误四类载荷互斥；
     * {@link #data()} 总是防御性复制。此类型供后续 S2CVoiceSettingsPacket 复用。
     */
    public static final class Response {

        private final String requestId;
        private final Operation operation;
        private final Status status;
        private final VoiceException.Code error;
        private final Snapshot snapshot;
        private final String createdId;
        private final VoiceMessageRef previewRef;
        private final int chunkIndex;
        private final int chunkCount;
        private final byte[] data;

        private Response(String requestId, Operation operation, VoiceException.Code error,
                         Snapshot snapshot, String createdId, VoiceMessageRef previewRef,
                         int chunkIndex, int chunkCount, byte[] data, boolean ack) {
            this.requestId = requireRequestId(requestId);
            this.operation = operation;
            this.error = error;
            this.snapshot = snapshot;
            this.createdId = createdId;
            this.previewRef = previewRef;
            this.chunkIndex = chunkIndex;
            this.chunkCount = chunkCount;
            byte[] payload = data == null ? NO_DATA : data.clone();

            if (ack) {
                if (error != null || snapshot != null || createdId != null
                        || previewRef != null || payload.length != 0
                        || chunkIndex != -1 || chunkCount != 0) {
                    throw validation("ACK response must not carry other payload");
                }
                this.status = Status.ACK;
            } else if (createdId != null) {
                requireVoiceIdValue(createdId, "createdId");
                if (snapshot != null || previewRef != null || payload.length != 0
                        || chunkIndex != -1 || chunkCount != 0) {
                    throw validation("CREATED response must not carry other payload");
                }
                this.status = Status.CREATED;
            } else if (error != null) {
                if (snapshot != null || previewRef != null
                        || payload.length != 0 || chunkIndex != -1 || chunkCount != 0) {
                    throw validation("ERROR response must not carry other payload");
                }
                this.status = Status.ERROR;
            } else if (snapshot != null) {
                if (previewRef != null || payload.length != 0
                        || chunkIndex != -1 || chunkCount != 0) {
                    throw validation("SNAPSHOT response must not carry other payload");
                }
                this.status = Status.SNAPSHOT;
            } else if (previewRef != null) {
                if (chunkCount < 1 || chunkCount > MAX_CHUNKS) {
                    throw validation("PREVIEW chunkCount is out of range");
                }
                if (chunkIndex < 0 || chunkIndex >= chunkCount) {
                    throw validation("PREVIEW chunkIndex is out of range");
                }
                int expected = VoiceProtocol.chunkLength(previewRef.byteSize(), chunkIndex);
                if (payload.length != expected) {
                    throw validation("PREVIEW data length does not match its index");
                }
                this.status = Status.PREVIEW;
            } else {
                throw validation("voice settings response has no payload");
            }
            this.data = payload;
        }

        public static Response snapshot(String requestId, Snapshot snapshot) {
            Objects.requireNonNull(snapshot, "snapshot");
            return new Response(requestId, Operation.SNAPSHOT, null, snapshot, null,
                    null, -1, 0, null, false);
        }

        public static Response created(String requestId, Operation operation,
                                       String createdId) {
            return created(requestId, operation, createdId, null);
        }

        /**
         * 云创建成功但本地保存失败时同时携带合法 createdId 与固定存储错误；
         * 客户端仍可保留/复制云端 id。
         */
        public static Response created(String requestId, Operation operation,
                                       String createdId, VoiceException.Code storageError) {
            return new Response(requestId, operation, storageError, null, createdId,
                    null, -1, 0, null, false);
        }

        public static Response preview(String requestId, VoiceMessageRef ref,
                                       int chunkIndex, int chunkCount, byte[] data) {
            Objects.requireNonNull(ref, "ref");
            return new Response(requestId, Operation.PREVIEW, null, null, null,
                    ref, chunkIndex, chunkCount, data, false);
        }

        /** 无其他载荷的确认；用于 CLONE_BEGIN 与 CANCEL。 */
        public static Response ack(String requestId, Operation operation) {
            return new Response(requestId, operation, null, null, null,
                    null, -1, 0, null, true);
        }

        public static Response error(String requestId, Operation operation,
                                     VoiceException.Code error) {
            Objects.requireNonNull(error, "error");
            return new Response(requestId, operation, error, null, null,
                    null, -1, 0, null, false);
        }

        public String requestId() {
            return requestId;
        }

        public Operation operation() {
            return operation;
        }

        public Status status() {
            return status;
        }

        /** 固定错误码；成功响应为 null。 */
        public VoiceException.Code error() {
            return error;
        }

        public Snapshot snapshot() {
            return snapshot;
        }

        public String createdId() {
            return createdId;
        }

        public VoiceMessageRef previewRef() {
            return previewRef;
        }

        public int chunkIndex() {
            return chunkIndex;
        }

        public int chunkCount() {
            return chunkCount;
        }

        /** 防御性复制。 */
        public byte[] data() {
            return data.length == 0 ? NO_DATA : data.clone();
        }

        /** 独立的安全快照 JSON；没有 key 字段。 */
        public String snapshotJson() {
            if (snapshot == null) {
                throw validation("response has no snapshot");
            }
            return snapshot.toJson();
        }

        public String toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("schemaVersion", SCHEMA_VERSION);
            object.addProperty("requestId", requestId);
            if (operation != null) {
                object.addProperty("operation", operation.name());
            }
            object.addProperty("status", status.name());
            if (error != null) {
                object.addProperty("error", error.name());
            }
            if (snapshot != null) {
                object.add("snapshot", snapshot.toJsonObject());
            }
            if (createdId != null) {
                object.addProperty("createdId", createdId);
            }
            if (previewRef != null) {
                object.add("previewRef", encodeRef(previewRef));
            }
            if (status == Status.PREVIEW) {
                object.addProperty("chunkIndex", chunkIndex);
                object.addProperty("chunkCount", chunkCount);
            }
            object.addProperty("dataLength", data.length);
            String encoded = GSON.toJson(object);
            if (utf8Length(encoded) > MAX_RESPONSE_METADATA_BYTES) {
                throw validation("voice settings response metadata exceeds "
                        + MAX_RESPONSE_METADATA_BYTES + " bytes");
            }
            return encoded;
        }

        public static Response decodeJson(String text) {
            return decodeJson(text, null);
        }

        /** 从元数据 JSON 与网络包独立二进制字段重建响应。 */
        public static Response decodeJson(String text, byte[] data) {
            JsonObject object = parseObject(text, MAX_RESPONSE_METADATA_BYTES,
                    "voice settings response metadata");
            requireOnly(object, RESPONSE_FIELDS, "voice settings response metadata");
            requireSchema(object);
            String requestId = requireRequestId(requireString(object, "requestId",
                    MAX_REQUEST_ID_CHARS));
            String operationText = optionalString(object, "operation", 32);
            Operation operation = operationText == null ? null : parseOperation(operationText);
            Status declared = parseStatus(requireString(object, "status", 32));
            VoiceException.Code error = optionalError(object);
            Snapshot snapshot = optionalSnapshot(object);
            String createdId = optionalString(object, "createdId", MAX_VOICE_ID_CHARS);
            VoiceMessageRef previewRef = optionalRef(object);
            boolean preview = declared == Status.PREVIEW;
            if (preview != (previewRef != null)) {
                throw validation("response status does not match preview payload");
            }
            if (!preview && (object.has("chunkIndex") || object.has("chunkCount"))) {
                throw validation("non-PREVIEW response must not carry chunk fields");
            }
            int chunkIndex = preview ? requireInt(object, "chunkIndex") : -1;
            int chunkCount = preview ? requireInt(object, "chunkCount") : 0;
            int dataLength = requireInt(object, "dataLength");
            byte[] payload = data == null ? NO_DATA : data;
            if (dataLength != payload.length) {
                throw validation("declared dataLength does not match the binary field");
            }
            Response response = new Response(requestId, operation, error, snapshot,
                    createdId, previewRef, chunkIndex, chunkCount, payload,
                    declared == Status.ACK);
            if (response.status != declared) {
                throw validation("response status does not match its payload");
            }
            return response;
        }

        @Override
        public String toString() {
            return "VoiceSettingsResponse[requestId=" + requestId
                    + ", operation=" + operation
                    + ", status=" + status
                    + ", error=" + error
                    + ", hasSnapshot=" + (snapshot != null)
                    + ", hasCreatedId=" + (createdId != null)
                    + ", previewChunk=" + (status == Status.PREVIEW
                    ? chunkIndex + "/" + chunkCount : "-")
                    + "]";
        }
    }

    // ------------------------------------------------------------------
    // Snapshot DTO
    // ------------------------------------------------------------------

    /** 与 02 Service 快照字段一一对应，但不依赖任何 MC/Service 类型。 */
    public record Snapshot(
            CredentialMode credentialMode,
            boolean hasIndependentKey,
            String workspaceId,
            String defaultVoiceId,
            String defaultInstruction,
            String maidVoiceId,
            String effectiveVoiceId,
            String maidInstruction,
            String effectiveInstruction,
            boolean canEditPlatform,
            boolean canEditMaid,
            List<Entry> library) {

        public Snapshot {
            Objects.requireNonNull(credentialMode, "credentialMode");
            workspaceId = requireBoundedValue(workspaceId, "workspaceId",
                    MAX_VOICE_ID_CHARS);
            defaultVoiceId = requireBoundedValue(defaultVoiceId, "defaultVoiceId",
                    MAX_VOICE_ID_CHARS);
            defaultInstruction = requireBoundedInstructionValue(defaultInstruction,
                    "defaultInstruction");
            maidVoiceId = requireBoundedValue(maidVoiceId, "maidVoiceId",
                    MAX_VOICE_ID_CHARS);
            effectiveVoiceId = requireBoundedValue(effectiveVoiceId, "effectiveVoiceId",
                    MAX_VOICE_ID_CHARS);
            maidInstruction = requireBoundedInstructionValue(maidInstruction,
                    "maidInstruction");
            effectiveInstruction = requireBoundedInstructionValue(effectiveInstruction,
                    "effectiveInstruction");
            Objects.requireNonNull(library, "library");
            library = List.copyOf(library);
            if (library.size() > MAX_LIBRARY_ENTRIES) {
                throw validation("snapshot library exceeds " + MAX_LIBRARY_ENTRIES);
            }
            for (Entry entry : library) {
                Objects.requireNonNull(entry, "library entry");
            }
        }

        /** 兼容旧构造：三个 instruction 快照字段默认为空串。 */
        public Snapshot(CredentialMode credentialMode, boolean hasIndependentKey,
                        String workspaceId, String defaultVoiceId, String maidVoiceId,
                        String effectiveVoiceId, boolean canEditPlatform,
                        boolean canEditMaid, List<Entry> library) {
            this(credentialMode, hasIndependentKey, workspaceId, defaultVoiceId, "",
                    maidVoiceId, effectiveVoiceId, "", "", canEditPlatform,
                    canEditMaid, library);
        }

        private JsonObject toJsonObject() {
            JsonObject object = new JsonObject();
            object.addProperty("credentialMode", credentialMode.name());
            object.addProperty("hasIndependentKey", hasIndependentKey);
            object.addProperty("workspaceId", workspaceId);
            object.addProperty("defaultVoiceId", defaultVoiceId);
            object.addProperty("defaultInstruction", defaultInstruction);
            object.addProperty("maidVoiceId", maidVoiceId);
            object.addProperty("effectiveVoiceId", effectiveVoiceId);
            object.addProperty("maidInstruction", maidInstruction);
            object.addProperty("effectiveInstruction", effectiveInstruction);
            object.addProperty("canEditPlatform", canEditPlatform);
            object.addProperty("canEditMaid", canEditMaid);
            JsonArray array = new JsonArray();
            for (Entry entry : library) {
                array.add(entry.toJsonObject());
            }
            object.add("library", array);
            return object;
        }

        /** 安全快照 JSON；结构固定，永远不会包含 apiKey。 */
        public String toJson() {
            String encoded = GSON.toJson(toJsonObject());
            if (utf8Length(encoded) > MAX_RESPONSE_METADATA_BYTES) {
                throw validation("voice settings snapshot exceeds "
                        + MAX_RESPONSE_METADATA_BYTES + " bytes");
            }
            return encoded;
        }

        public static Snapshot decodeJson(String text) {
            JsonObject object = parseObject(text, MAX_RESPONSE_METADATA_BYTES,
                    "voice settings snapshot");
            requireOnly(object, SNAPSHOT_JSON_FIELDS, "voice settings snapshot");
            CredentialMode mode = parseCredentialMode(
                    requireString(object, "credentialMode", 32));
            boolean hasKey = requireBoolean(object, "hasIndependentKey");
            String workspace = requireBoundedValue(
                    requireString(object, "workspaceId", MAX_WORKSPACE_CHARS),
                    "workspaceId", MAX_WORKSPACE_CHARS);
            String defaultVoice = requireBoundedValue(
                    requireString(object, "defaultVoiceId", MAX_VOICE_ID_CHARS),
                    "defaultVoiceId", MAX_VOICE_ID_CHARS);
            String defaultInstruction = optionalString(object, "defaultInstruction",
                    MAX_INSTRUCTION_CHARS);
            if (defaultInstruction == null) {
                defaultInstruction = "";
            }
            String maidVoice = requireBoundedValue(
                    requireString(object, "maidVoiceId", MAX_VOICE_ID_CHARS),
                    "maidVoiceId", MAX_VOICE_ID_CHARS);
            String effectiveVoice = requireBoundedValue(
                    requireString(object, "effectiveVoiceId", MAX_VOICE_ID_CHARS),
                    "effectiveVoiceId", MAX_VOICE_ID_CHARS);
            String maidInstruction = optionalString(object, "maidInstruction",
                    MAX_INSTRUCTION_CHARS);
            if (maidInstruction == null) {
                maidInstruction = "";
            }
            String effectiveInstruction = optionalString(object, "effectiveInstruction",
                    MAX_INSTRUCTION_CHARS);
            if (effectiveInstruction == null) {
                effectiveInstruction = "";
            }
            boolean canEditPlatform = requireBoolean(object, "canEditPlatform");
            boolean canEditMaid = requireBoolean(object, "canEditMaid");
            List<Entry> library = parseLibrary(object);
            return new Snapshot(mode, hasKey, workspace, defaultVoice,
                    defaultInstruction, maidVoice, effectiveVoice, maidInstruction,
                    effectiveInstruction, canEditPlatform, canEditMaid, library);
        }

        @Override
        public String toString() {
            return "VoiceSettingsSnapshot[credentialMode=" + credentialMode
                    + ", hasIndependentKey=" + hasIndependentKey
                    + ", libraryEntries=" + library.size()
                    + ", canEditPlatform=" + canEditPlatform
                    + ", canEditMaid=" + canEditMaid + "]";
        }
    }

    /** 安全快照中的一条已创建音色元数据。 */
    public record Entry(
            String voiceId,
            String targetModel,
            String prefix,
            VoiceKind kind,
            long createdAtEpochMillis) {

        public Entry {
            voiceId = requireVoiceIdValue(voiceId, "voiceId");
            targetModel = requireBoundedValue(targetModel, "targetModel", MAX_MODEL_CHARS);
            prefix = requireBoundedValue(prefix, "prefix", MAX_PREFIX_CHARS);
            Objects.requireNonNull(kind, "kind");
            if (createdAtEpochMillis < 0L) {
                throw validation("createdAtEpochMillis must not be negative");
            }
        }

        private JsonObject toJsonObject() {
            JsonObject object = new JsonObject();
            object.addProperty("voiceId", voiceId);
            object.addProperty("targetModel", targetModel);
            object.addProperty("prefix", prefix);
            object.addProperty("kind", kind.name());
            object.addProperty("createdAtEpochMillis", createdAtEpochMillis);
            return object;
        }

        @Override
        public String toString() {
            return "VoiceSettingsEntry[kind=" + kind + ", prefix=" + prefix + "]";
        }
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    private static JsonObject common(String requestId, Operation operation) {
        JsonObject object = new JsonObject();
        object.addProperty("schemaVersion", SCHEMA_VERSION);
        object.addProperty("requestId", requestId);
        object.addProperty("operation", operation.name());
        return object;
    }

    private static Set<String> fieldSet(Operation operation) {
        return switch (operation) {
            case SNAPSHOT -> SNAPSHOT_FIELDS;
            case EDIT_PLATFORM -> EDIT_PLATFORM_FIELDS;
            case SET_MAID -> SET_MAID_FIELDS;
            case DESIGN -> DESIGN_FIELDS;
            case CLONE_URL -> CLONE_URL_FIELDS;
            case CLONE_BEGIN -> CLONE_BEGIN_FIELDS;
            case CLONE_CHUNK -> CLONE_CHUNK_FIELDS;
            case CLONE_COMMIT, CANCEL -> COMMON_FIELDS;
            case PREVIEW -> PREVIEW_FIELDS;
        };
    }

    private static void addOptional(JsonObject object, String name, String value) {
        if (value != null) {
            object.addProperty(name, value);
        }
    }

    private static String optionalMaid(JsonObject object) {
        String value = optionalString(object, "maidStableId", MAX_MAID_ID_CHARS);
        if (value == null) {
            return null;
        }
        if (!MAID_ID.matcher(value).matches()) {
            throw validation("maidStableId is not a safe identifier");
        }
        return value;
    }

    private static void requireOptionalApiKey(JsonObject object) {
        String value = optionalString(object, "independentApiKey", MAX_API_KEY_CHARS);
        if (value != null) {
            requireNoControlChars(value, "independentApiKey");
        }
    }

    private static void requireOptionalValue(JsonObject object, String name, int maxChars) {
        String value = optionalString(object, name, maxChars);
        if (value != null) {
            requireNoControlChars(value, name);
        }
    }

    /** 可选音色：null 表示字段缺省；空串表示显式清除；非空按共享规则校验。 */
    private static String optionalVoiceId(JsonObject object, String name) {
        String value = optionalString(object, name, MAX_VOICE_ID_CHARS);
        if (value == null || value.isEmpty()) {
            return value;
        }
        try {
            return VoiceIds.validate(value);
        } catch (VoiceException exception) {
            throw validation(name + " is not a safe voice id");
        }
    }

    /**
     * 可选 instruction：允许自然换行/制表符，拒绝其他 C0/NUL；字段仍限制 500。
     * 返回原始值以保持请求 roundtrip，真正持久化时由 Store 再规范化。
     */
    private static String validateOptionalInstruction(JsonObject object, String name) {
        String value = optionalString(object, name, MAX_INSTRUCTION_CHARS);
        if (value == null) {
            return null;
        }
        try {
            VoiceExpression.normalizeInstruction(value);
        } catch (VoiceException exception) {
            throw validation(name + " is not a safe instruction");
        }
        return value;
    }

    private static void requireOptionalInstruction(JsonObject object, String name) {
        validateOptionalInstruction(object, name);
    }

    private static String requireVoiceId(JsonObject object, String name, boolean allowEmpty) {
        String value = requireString(object, name, MAX_VOICE_ID_CHARS);
        if (value.isEmpty()) {
            if (allowEmpty) {
                return "";
            }
            throw validation(name + " must not be empty");
        }
        try {
            return VoiceIds.validate(value);
        } catch (VoiceException exception) {
            throw validation(name + " is not a safe voice id");
        }
    }

    private static String requireVoiceIdValue(String value, String name) {
        if (value == null) {
            throw validation(name + " is invalid");
        }
        try {
            return VoiceIds.validate(value);
        } catch (VoiceException exception) {
            throw validation(name + " is not a safe voice id");
        }
    }

    private static String requirePrefix(String value) {
        if (value == null || !PREFIX.matcher(value).matches()) {
            throw validation("prefix must be 1-" + MAX_PREFIX_CHARS + " letters or digits");
        }
        return value;
    }

    private static String requireHash(String value) {
        if (value == null || !HASH.matcher(value).matches()) {
            throw validation("contentHash must be 64 lowercase hex characters");
        }
        return value;
    }

    private static String requireCloneFormat(String value) {
        String lower = requireBoundedValue(value, "format", 8).toLowerCase(java.util.Locale.ROOT);
        if (!lower.equals(VoiceCloneSample.CODEC_WAV)
                && !lower.equals(VoiceCloneSample.CODEC_MP3)) {
            throw validation("clone format must be wav or mp3");
        }
        return lower;
    }

    private static String requireHttpsUrl(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_URL_CHARS) {
            throw validation("clone url is invalid");
        }
        requireNoControlChars(value, "url");
        try {
            URI uri = new URI(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)) {
                throw validation("clone url must be an absolute HTTPS URL");
            }
            return value;
        } catch (URISyntaxException exception) {
            throw validation("clone url is not a valid HTTPS URL");
        }
    }

    private static void requireBoundedText(JsonObject object, String name,
                                           int minChars, int maxChars) {
        String value = requireString(object, name, maxChars);
        if (value.length() < minChars || value.length() > maxChars) {
            throw validation(name + " length is out of range");
        }
    }

    private static String requireBoundedValue(String value, String name, int maxChars) {
        Objects.requireNonNull(value, name);
        if (value.length() > maxChars) {
            throw validation(name + " is too long");
        }
        requireNoControlChars(value, name);
        return value;
    }

    /** instruction 允许自然换行/制表符，但仍拒绝其他 C0/NUL 并限制 500。 */
    private static String requireBoundedInstructionValue(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.length() > MAX_INSTRUCTION_CHARS) {
            throw validation(name + " is too long");
        }
        try {
            VoiceExpression.normalizeInstruction(value);
        } catch (VoiceException exception) {
            throw validation(name + " contains control characters");
        }
        return value;
    }

    private static void requireNoControlChars(String value, String name) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw validation(name + " contains control characters");
            }
        }
    }

    private static String requireRequestId(String value) {
        if (value == null || !REQUEST_ID.matcher(value).matches()) {
            throw validation("requestId is not a safe identifier");
        }
        return value;
    }

    private static Operation parseOperation(String value) {
        for (Operation operation : Operation.values()) {
            if (operation.name().equals(value)) {
                return operation;
            }
        }
        throw validation("unknown voice settings operation");
    }

    private static Status parseStatus(String value) {
        for (Status status : Status.values()) {
            if (status.name().equals(value)) {
                return status;
            }
        }
        throw validation("unknown voice settings status");
    }

    private static CredentialMode parseCredentialMode(String value) {
        for (CredentialMode mode : CredentialMode.values()) {
            if (mode.name().equals(value)) {
                return mode;
            }
        }
        throw validation("unknown credential mode");
    }

    private static VoiceKind parseVoiceKind(String value) {
        for (VoiceKind kind : VoiceKind.values()) {
            if (kind.name().equals(value)) {
                return kind;
            }
        }
        throw validation("unknown voice kind");
    }

    private static VoiceException.Code optionalError(JsonObject object) {
        String value = optionalString(object, "error", 64);
        if (value == null) {
            return null;
        }
        for (VoiceException.Code code : VoiceException.Code.values()) {
            if (code.name().equals(value)) {
                return code;
            }
        }
        throw validation("unknown voice settings error code");
    }

    private static Snapshot optionalSnapshot(JsonObject object) {
        JsonElement element = object.get("snapshot");
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (!element.isJsonObject()) {
            throw validation("snapshot is not an object");
        }
        JsonObject snapshot = element.getAsJsonObject();
        requireOnly(snapshot, SNAPSHOT_JSON_FIELDS, "voice settings snapshot");
        CredentialMode mode = parseCredentialMode(
                requireString(snapshot, "credentialMode", 32));
        boolean hasKey = requireBoolean(snapshot, "hasIndependentKey");
        String workspace = requireBoundedValue(
                requireString(snapshot, "workspaceId", MAX_WORKSPACE_CHARS),
                "workspaceId", MAX_WORKSPACE_CHARS);
        String defaultVoice = requireBoundedValue(
                requireString(snapshot, "defaultVoiceId", MAX_VOICE_ID_CHARS),
                "defaultVoiceId", MAX_VOICE_ID_CHARS);
        String defaultInstruction = optionalString(snapshot, "defaultInstruction",
                MAX_INSTRUCTION_CHARS);
        if (defaultInstruction == null) {
            defaultInstruction = "";
        }
        String maidVoice = requireBoundedValue(
                requireString(snapshot, "maidVoiceId", MAX_VOICE_ID_CHARS),
                "maidVoiceId", MAX_VOICE_ID_CHARS);
        String effectiveVoice = requireBoundedValue(
                requireString(snapshot, "effectiveVoiceId", MAX_VOICE_ID_CHARS),
                "effectiveVoiceId", MAX_VOICE_ID_CHARS);
        String maidInstruction = optionalString(snapshot, "maidInstruction",
                MAX_INSTRUCTION_CHARS);
        if (maidInstruction == null) {
            maidInstruction = "";
        }
        String effectiveInstruction = optionalString(snapshot, "effectiveInstruction",
                MAX_INSTRUCTION_CHARS);
        if (effectiveInstruction == null) {
            effectiveInstruction = "";
        }
        boolean canEditPlatform = requireBoolean(snapshot, "canEditPlatform");
        boolean canEditMaid = requireBoolean(snapshot, "canEditMaid");
        return new Snapshot(mode, hasKey, workspace, defaultVoice, defaultInstruction,
                maidVoice, effectiveVoice, maidInstruction, effectiveInstruction,
                canEditPlatform, canEditMaid, parseLibrary(snapshot));
    }

    private static List<Entry> parseLibrary(JsonObject object) {
        JsonElement element = object.get("library");
        if (element == null || !element.isJsonArray()) {
            throw validation("snapshot library is not an array");
        }
        JsonArray array = element.getAsJsonArray();
        if (array.size() > MAX_LIBRARY_ENTRIES) {
            throw validation("snapshot library exceeds " + MAX_LIBRARY_ENTRIES);
        }
        List<Entry> entries = new ArrayList<>(array.size());
        for (JsonElement item : array) {
            if (!item.isJsonObject()) {
                throw validation("snapshot library entry is not an object");
            }
            JsonObject entry = item.getAsJsonObject();
            requireOnly(entry, ENTRY_FIELDS, "snapshot library entry");
            String voiceId = requireVoiceIdValue(
                    requireString(entry, "voiceId", MAX_VOICE_ID_CHARS), "voiceId");
            String targetModel = requireBoundedValue(
                    requireString(entry, "targetModel", MAX_MODEL_CHARS),
                    "targetModel", MAX_MODEL_CHARS);
            String prefix = requireBoundedValue(
                    requireString(entry, "prefix", MAX_PREFIX_CHARS),
                    "prefix", MAX_PREFIX_CHARS);
            VoiceKind kind = parseVoiceKind(requireString(entry, "kind", 32));
            long createdAt = requireLong(entry, "createdAtEpochMillis");
            entries.add(new Entry(voiceId, targetModel, prefix, kind, createdAt));
        }
        return entries;
    }

    private static JsonObject encodeRef(VoiceMessageRef ref) {
        JsonObject object = new JsonObject();
        object.addProperty("messageId", ref.messageId());
        object.addProperty("contentHash", ref.contentHash());
        object.addProperty("byteSize", ref.byteSize());
        object.addProperty("durationMillis", ref.durationMillis());
        object.addProperty("serverWorldId", ref.serverWorldId());
        return object;
    }

    private static VoiceMessageRef optionalRef(JsonObject object) {
        JsonElement element = object.get("previewRef");
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (!element.isJsonObject()) {
            throw validation("previewRef is not an object");
        }
        JsonObject ref = element.getAsJsonObject();
        requireOnly(ref, REF_FIELDS, "previewRef");
        String messageId = requireString(ref, "messageId", VoiceMessageRef.MAX_MESSAGE_ID_CHARS);
        String hash = requireString(ref, "contentHash", 64);
        int byteSize = requireInt(ref, "byteSize");
        int durationMillis = requireInt(ref, "durationMillis");
        String worldId = requireString(ref, "serverWorldId",
                VoiceMessageRef.MAX_WORLD_ID_CHARS);
        try {
            return new VoiceMessageRef(messageId, hash, byteSize, durationMillis, worldId);
        } catch (IllegalArgumentException exception) {
            throw validation("previewRef has invalid field values");
        }
    }

    private static void requireSchema(JsonObject object) {
        int schema = requireInt(object, "schemaVersion");
        if (schema != SCHEMA_VERSION) {
            throw validation("unsupported voice settings schema: " + schema);
        }
    }

    private static void requireOnly(JsonObject object, Set<String> allowed, String what) {
        for (String key : object.keySet()) {
            if (!allowed.contains(key)) {
                throw validation(what + " contains an unexpected field: " + key);
            }
        }
    }

    private static JsonObject parseObject(String text, int maxBytes, String what) {
        if (text == null || text.isBlank()) {
            throw validation(what + " must not be blank");
        }
        if (utf8Length(text) > maxBytes) {
            throw validation(what + " exceeds " + maxBytes + " bytes");
        }
        try {
            JsonElement element = GSON.fromJson(text, JsonElement.class);
            if (element == null || !element.isJsonObject()) {
                throw validation(what + " must be a JSON object");
            }
            return element.getAsJsonObject();
        } catch (JsonParseException | IllegalStateException exception) {
            throw validation(what + " is not valid JSON");
        }
    }

    private static String requireString(JsonObject object, String name, int maxChars) {
        String value = optionalString(object, name, maxChars);
        if (value == null) {
            throw validation("missing voice settings field: " + name);
        }
        return value;
    }

    private static String optionalString(JsonObject object, String name, int maxChars) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw validation("voice settings field is not a string: " + name);
        }
        String value = element.getAsString();
        if (value.length() > maxChars) {
            throw validation("voice settings field is too long: " + name);
        }
        return value;
    }

    private static int requireInt(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            throw validation("voice settings field is not a number: " + name);
        }
        String text = element.getAsString();
        if (!INTEGER.matcher(text).matches()) {
            throw validation("voice settings field is not an int: " + name);
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException exception) {
            throw validation("voice settings field is not an int: " + name);
        }
    }

    private static long requireLong(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            throw validation("voice settings field is not a number: " + name);
        }
        String text = element.getAsString();
        if (!LONG_INTEGER.matcher(text).matches()) {
            throw validation("voice settings field is not a long: " + name);
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException exception) {
            throw validation("voice settings field is not a long: " + name);
        }
    }

    private static boolean requireBoolean(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isBoolean()) {
            throw validation("voice settings field is not a boolean: " + name);
        }
        return element.getAsBoolean();
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static VoiceException validation(String message) {
        return new VoiceException(VoiceException.Code.VALIDATION, message);
    }
}
