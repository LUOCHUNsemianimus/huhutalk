package com.huhutalk.common.voice;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.huhutalk.core.voice.VoiceException;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 手机语音消息的冻结协议（纯 Java，不依赖 Minecraft）。
 *
 * <h2>安全边界</h2>
 * <ul>
 *   <li>C2S 请求只含 {@code requestId / maidStableId / messageId /
 *       expectedServerWorldId / operation}；<b>没有</b> owner、磁盘路径、云端
 *       voiceId 或 key。身份始终取当前 {@code ServerPlayer}。</li>
 *   <li>S2C 响应只含受控状态、固定文本、{@link VoiceMessageRef} 和音频分块；
 *       单音频 ≤ {@value #MAX_AUDIO_BYTES} 字节，单块 ≤ {@value #MAX_CHUNK_BYTES}
 *       字节，最多 {@value #MAX_CHUNKS} 块。</li>
 *   <li>请求 JSON ≤ {@value #MAX_REQUEST_BYTES} 字节，响应元数据 JSON ≤
 *       {@value #MAX_RESPONSE_METADATA_BYTES} 字节。音频字节<b>不</b>放进 JSON
 *       （网络包使用独立 byte[] 字段）。</li>
 *   <li>未知字段、非法枚举、越界索引、块长度与 ref 不一致、总大小超限都明确拒绝。</li>
 * </ul>
 *
 * <h2>分块约定</h2>
 * <p>固定按 {@value #MAX_CHUNK_BYTES} 字节切块（最后一块可更短），块下标从 0 开始。
 * {@link Response} 构造时会校验该下标对应的精确块长度，客户端据此顺序重组；服务端
 * 保证同一玩家的一次 READ 在发完前不会开始第二次。</p>
 *
 * <h2>线程</h2>
 * <p>纯数据编解码，不做 I/O；可在任意线程调用。{@link Response#data()} 返回防御性复制。</p>
 */
public final class VoiceProtocol {

    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_REQUEST_BYTES = 4096;
    public static final int MAX_RESPONSE_METADATA_BYTES = 8192;
    public static final int MAX_CHUNK_BYTES = 24 * 1024;
    public static final int MAX_AUDIO_BYTES = VoiceMessageRef.MAX_AUDIO_BYTES;
    /** 2 MiB / 24 KiB 向上取整 = 86。 */
    public static final int MAX_CHUNKS =
            (MAX_AUDIO_BYTES + MAX_CHUNK_BYTES - 1) / MAX_CHUNK_BYTES;
    public static final int MAX_TEXT_CHARS = 500;
    public static final int MAX_REQUEST_ID_CHARS = 64;
    public static final int MAX_MAID_ID_CHARS = 128;
    public static final int MAX_MESSAGE_ID_CHARS = VoiceMessageRef.MAX_MESSAGE_ID_CHARS;
    public static final int MAX_WORLD_ID_CHARS = VoiceMessageRef.MAX_WORLD_ID_CHARS;

    private static final Gson GSON = new Gson();
    private static final Pattern REQUEST_ID =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
    private static final Pattern INTEGER = Pattern.compile("-?\\d{1,9}");
    private static final Set<String> REQUEST_FIELDS = Set.of(
            "schemaVersion", "requestId", "maidStableId", "messageId",
            "expectedServerWorldId", "operation");
    private static final Set<String> RESPONSE_FIELDS = Set.of(
            "schemaVersion", "requestId", "maidStableId", "messageId", "serverWorldId",
            "status", "error", "text", "ref", "chunkIndex", "chunkCount", "dataLength");
    private static final Set<String> REF_FIELDS = Set.of(
            "messageId", "contentHash", "byteSize", "durationMillis", "serverWorldId");
    private static final byte[] NO_DATA = new byte[0];

    private VoiceProtocol() {
    }

    public enum Operation {
        /** 手动生成服务端固定测试句；不经过 LLM，不触发 TLM 自动 TTS。 */
        SYNTHESIZE,
        /** 只从已落盘音频库读取；重播永不重新合成。 */
        READ
    }

    public enum Status {
        GENERATING,
        READY,
        CHUNK,
        ERROR
    }

    /** 唯一允许出现在 S2C 错误里的固定 code；绝不回传异常消息。 */
    public enum ErrorCode {
        INVALID_REQUEST,
        NO_PERMISSION,
        STALE_WORLD,
        NOT_FOUND,
        RATE_LIMITED,
        BUSY,
        NO_CREDENTIALS,
        SYNTHESIS_FAILED,
        AUDIO_CORRUPT,
        AUDIO_TOO_LARGE,
        CONFLICT,
        INTERNAL
    }

    // ------------------------------------------------------------------
    // Request
    // ------------------------------------------------------------------

    /**
     * 客户端 → 服务端请求。{@code messageId} 由客户端为一次持久消息生成；同一
     * owner+maid+messageId 的重复 SYNTHESIZE 会复用已落盘记录。
     */
    public record Request(
            String requestId,
            String maidStableId,
            String messageId,
            String expectedServerWorldId,
            Operation operation) {

        public Request {
            requestId = requireRequestId(requestId);
            maidStableId = requireMaidStableId(maidStableId);
            messageId = requireMessageId(messageId);
            expectedServerWorldId = requireWorldId(expectedServerWorldId);
            Objects.requireNonNull(operation, "operation");
        }

        public String toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("schemaVersion", SCHEMA_VERSION);
            object.addProperty("requestId", requestId);
            object.addProperty("maidStableId", maidStableId);
            object.addProperty("messageId", messageId);
            object.addProperty("expectedServerWorldId", expectedServerWorldId);
            object.addProperty("operation", operation.name());
            String json = GSON.toJson(object);
            if (utf8Length(json) > MAX_REQUEST_BYTES) {
                throw validation("voice request JSON exceeds " + MAX_REQUEST_BYTES + " bytes");
            }
            return json;
        }

        public static Request decodeJson(String json) {
            JsonObject object = parseObject(json, MAX_REQUEST_BYTES, "voice request");
            requireOnly(object, REQUEST_FIELDS, "voice request");
            requireSchema(object);
            String requestId = requireString(object, "requestId", MAX_REQUEST_ID_CHARS);
            String maidStableId = requireString(object, "maidStableId", MAX_MAID_ID_CHARS);
            String messageId = requireString(object, "messageId", MAX_MESSAGE_ID_CHARS);
            String worldId = requireString(object, "expectedServerWorldId", MAX_WORLD_ID_CHARS);
            String operationText = requireString(object, "operation", 32);
            Operation operation = parseOperation(operationText);
            try {
                return new Request(requestId, maidStableId, messageId, worldId, operation);
            } catch (IllegalArgumentException | NullPointerException exception) {
                throw validation("voice request has invalid field values");
            }
        }
    }

    // ------------------------------------------------------------------
    // Response
    // ------------------------------------------------------------------

    /**
     * 服务端 → 客户端响应。非 CHUNK 状态 {@code data} 为空；CHUNK 状态携带不超过
     * {@value #MAX_CHUNK_BYTES} 字节的音频。{@link #data()} 总是防御性复制。
     */
    public record Response(
            String requestId,
            String maidStableId,
            String messageId,
            String serverWorldId,
            Status status,
            ErrorCode error,
            String text,
            VoiceMessageRef ref,
            int chunkIndex,
            int chunkCount,
            byte[] data) {

        public Response {
            requestId = requireRequestId(requestId);
            maidStableId = requireMaidStableId(maidStableId);
            messageId = requireMessageId(messageId);
            serverWorldId = requireWorldId(serverWorldId);
            Objects.requireNonNull(status, "status");
            byte[] payload = data == null ? NO_DATA : data.clone();
            if (ref != null) {
                if (!messageId.equals(ref.messageId()) || !serverWorldId.equals(ref.serverWorldId())) {
                    throw validation("voice ref does not match response message/world");
                }
            }
            switch (status) {
                case GENERATING -> {
                    requireNoErrorOrText(error, text);
                    if (ref != null || payload.length != 0 || chunkIndex != -1 || chunkCount != 0) {
                        throw validation("GENERATING response must not carry ref/text/chunks");
                    }
                }
                case READY -> {
                    if (error != null) {
                        throw validation("READY response must not carry an error");
                    }
                    text = requireText(text);
                    if (ref == null) {
                        throw validation("READY response requires an audio ref");
                    }
                    if (payload.length != 0 || chunkIndex != -1 || chunkCount != 0) {
                        throw validation("READY response must not carry audio chunks");
                    }
                }
                case CHUNK -> {
                    if (error != null || text != null) {
                        throw validation("CHUNK response must not carry text or error");
                    }
                    if (ref == null) {
                        throw validation("CHUNK response requires an audio ref");
                    }
                    if (chunkCount < 1 || chunkCount > MAX_CHUNKS) {
                        throw validation("chunkCount must be in 1.." + MAX_CHUNKS);
                    }
                    if (chunkIndex < 0 || chunkIndex >= chunkCount) {
                        throw validation("chunkIndex is out of range");
                    }
                    int expectedLength = chunkLength(ref.byteSize(), chunkIndex);
                    if (payload.length != expectedLength) {
                        throw validation("chunk data length does not match its index");
                    }
                }
                case ERROR -> {
                    if (error == null) {
                        throw validation("ERROR response requires a fixed error code");
                    }
                    if (ref != null || text != null || payload.length != 0
                            || chunkIndex != -1 || chunkCount != 0) {
                        throw validation("ERROR response must not carry ref/text/audio");
                    }
                }
            }
            data = payload;
        }

        private static void requireNoErrorOrText(ErrorCode error, String text) {
            if (error != null || text != null) {
                throw validation("GENERATING response must not carry text or error");
            }
        }

        public static Response generating(String requestId, String maidStableId,
                                          String messageId, String serverWorldId) {
            return new Response(requestId, maidStableId, messageId, serverWorldId,
                    Status.GENERATING, null, null, null, -1, 0, null);
        }

        public static Response ready(String requestId, String maidStableId, String serverWorldId,
                                     String text, VoiceMessageRef ref) {
            Objects.requireNonNull(ref, "ref");
            return new Response(requestId, maidStableId, ref.messageId(), serverWorldId,
                    Status.READY, null, text, ref, -1, 0, null);
        }

        public static Response chunk(String requestId, String maidStableId, String serverWorldId,
                                     VoiceMessageRef ref, int chunkIndex, int chunkCount,
                                     byte[] data) {
            Objects.requireNonNull(ref, "ref");
            return new Response(requestId, maidStableId, ref.messageId(), serverWorldId,
                    Status.CHUNK, null, null, ref, chunkIndex, chunkCount, data);
        }

        public static Response error(String requestId, String maidStableId, String messageId,
                                     String serverWorldId, ErrorCode error) {
            return new Response(requestId, maidStableId, messageId, serverWorldId,
                    Status.ERROR, error, null, null, -1, 0, null);
        }

        @Override
        public byte[] data() {
            return data.length == 0 ? NO_DATA : data.clone();
        }

        /**
         * 编码为<b>元数据</b> JSON：不包含音频字节或 base64，只记录本次块长度
         * {@code dataLength}；音频由网络包独立字段传输。
         */
        public String toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("schemaVersion", SCHEMA_VERSION);
            object.addProperty("requestId", requestId);
            object.addProperty("maidStableId", maidStableId);
            object.addProperty("messageId", messageId);
            object.addProperty("serverWorldId", serverWorldId);
            object.addProperty("status", status.name());
            if (error != null) {
                object.addProperty("error", error.name());
            }
            if (text != null) {
                object.addProperty("text", text);
            }
            if (ref != null) {
                object.add("ref", encodeRef(ref));
            }
            if (status == Status.CHUNK) {
                object.addProperty("chunkIndex", chunkIndex);
                object.addProperty("chunkCount", chunkCount);
            }
            object.addProperty("dataLength", data.length);
            String json = GSON.toJson(object);
            if (utf8Length(json) > MAX_RESPONSE_METADATA_BYTES) {
                throw validation("voice response metadata exceeds "
                        + MAX_RESPONSE_METADATA_BYTES + " bytes");
            }
            return json;
        }

        /** 无音频字节的响应（GENERATING / READY / ERROR）便捷解码。 */
        public static Response decodeJson(String json) {
            return decodeJson(json, null);
        }

        /**
         * 从元数据 JSON + 网络包独立音频字段重建响应，并再次校验状态、块索引和长度。
         *
         * @param data CHUNK 的音频块；非 CHUNK 必须为 null 或空
         */
        public static Response decodeJson(String json, byte[] data) {
            JsonObject object = parseObject(json, MAX_RESPONSE_METADATA_BYTES,
                    "voice response metadata");
            requireOnly(object, RESPONSE_FIELDS, "voice response metadata");
            requireSchema(object);
            String requestId = requireString(object, "requestId", MAX_REQUEST_ID_CHARS);
            String maidStableId = requireString(object, "maidStableId", MAX_MAID_ID_CHARS);
            String messageId = requireString(object, "messageId", MAX_MESSAGE_ID_CHARS);
            String serverWorldId = requireString(object, "serverWorldId", MAX_WORLD_ID_CHARS);
            Status status = parseStatus(requireString(object, "status", 32));
            ErrorCode error = optionalError(object);
            String text = optionalString(object, "text", MAX_TEXT_CHARS);
            VoiceMessageRef ref = optionalRef(object);
            if (status != Status.CHUNK
                    && (object.has("chunkIndex") || object.has("chunkCount"))) {
                throw validation("non-CHUNK response must not carry chunk fields");
            }
            int chunkIndex = status == Status.CHUNK ? requireInt(object, "chunkIndex") : -1;
            int chunkCount = status == Status.CHUNK ? requireInt(object, "chunkCount") : 0;
            int dataLength = requireInt(object, "dataLength");
            byte[] payload = data == null ? NO_DATA : data;
            if (dataLength != payload.length) {
                throw validation("declared dataLength does not match the packet audio field");
            }
            try {
                return new Response(requestId, maidStableId, messageId, serverWorldId,
                        status, error, text, ref, chunkIndex, chunkCount, payload);
            } catch (IllegalArgumentException | NullPointerException exception) {
                throw validation("voice response has invalid field values");
            }
        }
    }

    // ------------------------------------------------------------------
    // 公共边界工具
    // ------------------------------------------------------------------

    /** 按固定 24 KiB 分块时，一段音频需要的块数。 */
    public static int chunkCount(int audioBytes) {
        if (audioBytes <= 0 || audioBytes > MAX_AUDIO_BYTES) {
            throw validation("audio size must be in 1.." + MAX_AUDIO_BYTES);
        }
        return (audioBytes + MAX_CHUNK_BYTES - 1) / MAX_CHUNK_BYTES;
    }

    /** 固定分块方案下第 {@code index} 块的精确字节数。 */
    public static int chunkLength(int audioBytes, int index) {
        int count = chunkCount(audioBytes);
        if (index < 0 || index >= count) {
            throw validation("chunk index is out of range");
        }
        int start = index * MAX_CHUNK_BYTES;
        return Math.min(MAX_CHUNK_BYTES, audioBytes - start);
    }

    // ------------------------------------------------------------------
    // 编解码内部
    // ------------------------------------------------------------------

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
        JsonElement element = object.get("ref");
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (!element.isJsonObject()) {
            throw validation("voice response ref is not an object");
        }
        JsonObject ref = element.getAsJsonObject();
        requireOnly(ref, REF_FIELDS, "voice response ref");
        String messageId = requireString(ref, "messageId", MAX_MESSAGE_ID_CHARS);
        String hash = requireString(ref, "contentHash", 64);
        int byteSize = requireInt(ref, "byteSize");
        long durationMillis = requireLong(ref, "durationMillis");
        String worldId = requireString(ref, "serverWorldId", MAX_WORLD_ID_CHARS);
        try {
            return new VoiceMessageRef(messageId, hash, byteSize, durationMillis, worldId);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw validation("voice response ref has invalid field values");
        }
    }

    private static ErrorCode optionalError(JsonObject object) {
        String value = optionalString(object, "error", 64);
        if (value == null) {
            return null;
        }
        for (ErrorCode code : ErrorCode.values()) {
            if (code.name().equals(value)) {
                return code;
            }
        }
        throw validation("unknown voice error code");
    }

    private static Operation parseOperation(String value) {
        for (Operation operation : Operation.values()) {
            if (operation.name().equals(value)) {
                return operation;
            }
        }
        throw validation("unknown voice operation");
    }

    private static Status parseStatus(String value) {
        for (Status status : Status.values()) {
            if (status.name().equals(value)) {
                return status;
            }
        }
        throw validation("unknown voice status");
    }

    private static void requireSchema(JsonObject object) {
        int schema = requireInt(object, "schemaVersion");
        if (schema != SCHEMA_VERSION) {
            throw validation("unsupported voice protocol schema: " + schema);
        }
    }

    private static void requireOnly(JsonObject object, Set<String> allowed, String what) {
        for (String key : object.keySet()) {
            if (!allowed.contains(key)) {
                throw validation(what + " contains an unexpected field: " + key);
            }
        }
    }

    private static String requireRequestId(String value) {
        if (value == null || !REQUEST_ID.matcher(value).matches()) {
            throw new IllegalArgumentException("requestId is not a safe identifier");
        }
        return value;
    }

    private static String requireMaidStableId(String value) {
        return requireSafeName(value, "maidStableId");
    }

    private static String requireMessageId(String value) {
        return requireSafeName(value, "messageId");
    }

    private static String requireSafeName(String value, String field) {
        Objects.requireNonNull(value, field);
        try {
            VoiceMessageRef.requireMessageId(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(field + " is not a safe identifier");
        }
        return value;
    }

    private static String requireWorldId(String value) {
        try {
            return VoiceMessageRef.requireWorldId(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("serverWorldId is not a safe identifier");
        }
    }

    /** READY 文本允许空串（WAV 原声可能没有识别文字），但不接受 null/超长。 */
    private static String requireText(String value) {
        if (value == null) {
            throw validation("voice response text must not be null");
        }
        if (value.length() > MAX_TEXT_CHARS) {
            throw validation("voice response text exceeds " + MAX_TEXT_CHARS + " characters");
        }
        return value;
    }

    private static JsonObject parseObject(String json, int maxBytes, String what) {
        if (json == null || json.isBlank()) {
            throw validation(what + " must not be blank");
        }
        if (utf8Length(json) > maxBytes) {
            throw validation(what + " exceeds " + maxBytes + " bytes");
        }
        try {
            JsonElement element = GSON.fromJson(json, JsonElement.class);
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
            throw validation("missing voice protocol field: " + name);
        }
        return value;
    }

    private static String optionalString(JsonObject object, String name, int maxChars) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw validation("voice protocol field is not a string: " + name);
        }
        String value = element.getAsString();
        if (value.length() > maxChars) {
            throw validation("voice protocol field is too long: " + name);
        }
        return value;
    }

    private static int requireInt(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            throw validation("voice protocol field is not a number: " + name);
        }
        String text = element.getAsString();
        if (!INTEGER.matcher(text).matches()) {
            throw validation("voice protocol field is not an int: " + name);
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException exception) {
            throw validation("voice protocol field is not an int: " + name);
        }
    }

    private static long requireLong(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            throw validation("voice protocol field is not a number: " + name);
        }
        String text = element.getAsString();
        if (!INTEGER.matcher(text).matches()) {
            throw validation("voice protocol field is not a long: " + name);
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException exception) {
            throw validation("voice protocol field is not a long: " + name);
        }
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static VoiceException validation(String message) {
        return new VoiceException(VoiceException.Code.VALIDATION, message);
    }
}
