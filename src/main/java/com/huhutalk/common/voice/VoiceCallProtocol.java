package com.huhutalk.common.voice;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.huhutalk.core.voice.VoiceException;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 实时语音通话的冻结 JSON 协议（纯 Java，不依赖 Minecraft）。
 *
 * <p>C2S 只有 DIAL / HEARTBEAT / TRANSCRIPT / MUTE / PLAYED / INTERRUPT / HANGUP；
 * S2C 只有 STATE / AUDIO_CHUNK / ERROR。请求元数据 ≤ {@value #MAX_REQUEST_BYTES}
 * 字节，响应元数据 ≤ {@value #MAX_RESPONSE_METADATA_BYTES} 字节；音频只放在网络包
 * 独立 byte[] 字段，绝不 base64 塞 JSON。</p>
 *
 * <p>所有 id 均为严格 UUID；未知字段、错误类型、非法的 turn/part/ref/块长度都会
 * 被拒绝。{@code toString()} 只保留结构与 id，不输出转写或回复文本。</p>
 */
public final class VoiceCallProtocol {

    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_REQUEST_BYTES = 4096;
    public static final int MAX_RESPONSE_METADATA_BYTES = 16 * 1024;
    public static final int MAX_CHUNK_BYTES = VoiceProtocol.MAX_CHUNK_BYTES;
    public static final int MAX_TRANSCRIPT_CHARS = 500;
    public static final int MAX_TEXT_CHARS = 500;
    public static final int MAX_MAID_ID_CHARS = 128;
    public static final int MAX_TURN = 1_000_000;
    public static final int MAX_PART = 64;

    private static final Gson GSON = new Gson();
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern INTEGER = Pattern.compile("-?\\d{1,9}");
    private static final byte[] NO_DATA = new byte[0];

    private static final Set<String> REQUEST_FIELDS = Set.of(
            "schemaVersion", "op", "dialNonce", "callId", "maidStableId",
            "turn", "part", "muted", "text");
    private static final Set<String> STATE_FIELDS = Set.of(
            "schemaVersion", "type", "dialNonce", "callId", "maidStableId",
            "turn", "part", "phase", "muted", "text", "ref", "expression");
    private static final Set<String> AUDIO_FIELDS = Set.of(
            "schemaVersion", "type", "dialNonce", "callId", "maidStableId",
            "turn", "part", "ref", "index", "count", "dataLength");
    private static final Set<String> ERROR_FIELDS = Set.of(
            "schemaVersion", "type", "dialNonce", "callId", "maidStableId", "errorCode");
    private static final Set<String> REF_FIELDS = Set.of(
            "messageId", "contentHash", "byteSize", "durationMillis", "serverWorldId");

    private VoiceCallProtocol() {
    }

    public enum Operation {
        DIAL,
        HEARTBEAT,
        TRANSCRIPT,
        MUTE,
        PLAYED,
        INTERRUPT,
        HANGUP
    }

    public enum Type {
        STATE,
        AUDIO_CHUNK,
        ERROR
    }

    /** 固定错误码；不把异常消息或服务器内部细节回传客户端。 */
    public enum ErrorCode {
        INVALID_REQUEST,
        NO_PERMISSION,
        MAID_OFFLINE,
        NO_PHONE,
        LLM_DISABLED,
        NO_CREDENTIALS,
        BUSY,
        STALE_CALL,
        STALE_TURN,
        STALE_STATE,
        MUTED,
        TEXT_TOO_LONG,
        SYNTHESIS_FAILED,
        TIMEOUT,
        CHAT_FAILED,
        INTERNAL
    }

    // ------------------------------------------------------------------
    // C2S
    // ------------------------------------------------------------------

    /**
     * 客户端请求。{@code callId} 在 DIAL 时必须为空，其余操作必须提供；服务器生成
     * callId，客户端不能指定。{@code turn}/{@code part} 缺省用 -1 表示不存在。
     */
    public record Request(Operation op, String dialNonce, String callId, String maidStableId,
                          int turn, int part, Boolean muted, String text) {

        public Request {
            Objects.requireNonNull(op, "op");
            dialNonce = requireUuid(dialNonce, "dialNonce");
            callId = callId == null ? null : requireUuid(callId, "callId");
            maidStableId = requireMaidStableId(maidStableId);
            if (turn < -1 || turn > MAX_TURN) {
                throw invalid("turn is out of range");
            }
            if (part < -1 || part > MAX_PART) {
                throw invalid("part is out of range");
            }
            switch (op) {
                case DIAL -> requireShape(callId == null && turn == -1 && part == -1
                        && muted == null && text == null, "DIAL request shape");
                case HEARTBEAT, HANGUP -> requireShape(callId != null
                        && turn == -1 && part == -1 && muted == null && text == null,
                        op + " request shape");
                case TRANSCRIPT -> {
                    // 初始 LISTENING 为 turn 0；转写必须声明它针对的轮次，过期轮次由
                    // 服务端判定 STALE_TURN，不能污染下一轮。
                    requireShape(callId != null && turn >= 0 && part == -1 && muted == null,
                            "TRANSCRIPT request shape");
                    text = requireTranscript(text);
                }
                case INTERRUPT -> requireShape(callId != null && turn >= 0 && part == -1
                        && muted == null && text == null, "INTERRUPT request shape");
                case MUTE -> requireShape(callId != null && turn == -1 && part == -1
                        && muted != null && text == null, "MUTE request shape");
                case PLAYED -> requireShape(callId != null && turn >= 1 && part >= 0
                        && muted == null && text == null, "PLAYED request shape");
            }
        }

        public static Request dial(String dialNonce, String maidStableId) {
            return new Request(Operation.DIAL, dialNonce, null, maidStableId,
                    -1, -1, null, null);
        }

        public static Request heartbeat(String dialNonce, String callId, String maidStableId) {
            return new Request(Operation.HEARTBEAT, dialNonce, callId, maidStableId,
                    -1, -1, null, null);
        }

        public static Request transcript(String dialNonce, String callId, String maidStableId,
                                         int expectedTurn, String text) {
            return new Request(Operation.TRANSCRIPT, dialNonce, callId, maidStableId,
                    expectedTurn, -1, null, text);
        }

        public static Request mute(String dialNonce, String callId, String maidStableId,
                                   boolean muted) {
            return new Request(Operation.MUTE, dialNonce, callId, maidStableId,
                    -1, -1, muted, null);
        }

        public static Request played(String dialNonce, String callId, String maidStableId,
                                     int turn, int part) {
            return new Request(Operation.PLAYED, dialNonce, callId, maidStableId,
                    turn, part, null, null);
        }

        public static Request interrupt(String dialNonce, String callId, String maidStableId,
                                        int expectedTurn) {
            return new Request(Operation.INTERRUPT, dialNonce, callId, maidStableId,
                    expectedTurn, -1, null, null);
        }

        public static Request hangup(String dialNonce, String callId, String maidStableId) {
            return new Request(Operation.HANGUP, dialNonce, callId, maidStableId,
                    -1, -1, null, null);
        }

        public String toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("schemaVersion", SCHEMA_VERSION);
            object.addProperty("op", op.name());
            object.addProperty("dialNonce", dialNonce);
            object.addProperty("maidStableId", maidStableId);
            if (callId != null) {
                object.addProperty("callId", callId);
            }
            if (turn >= 0) {
                object.addProperty("turn", turn);
            }
            if (part >= 0) {
                object.addProperty("part", part);
            }
            if (muted != null) {
                object.addProperty("muted", muted);
            }
            if (text != null) {
                object.addProperty("text", text);
            }
            String json = GSON.toJson(object);
            if (utf8Length(json) > MAX_REQUEST_BYTES) {
                throw invalid("voice call request JSON exceeds " + MAX_REQUEST_BYTES + " bytes");
            }
            return json;
        }

        public static Request decodeJson(String json) {
            JsonObject object = parseObject(json, MAX_REQUEST_BYTES, "voice call request");
            requireOnly(object, REQUEST_FIELDS, "voice call request");
            requireSchema(object);
            Operation op = parseOperation(requireString(object, "op", 32));
            String dialNonce = requireString(object, "dialNonce", 64);
            String maidStableId = requireString(object, "maidStableId", MAX_MAID_ID_CHARS);
            String callId = optionalString(object, "callId", 64);
            int turn = object.has("turn") ? requireInt(object, "turn") : -1;
            int part = object.has("part") ? requireInt(object, "part") : -1;
            Boolean muted = object.has("muted") ? requireBoolean(object, "muted") : null;
            String text = optionalString(object, "text", MAX_TRANSCRIPT_CHARS);
            try {
                return new Request(op, dialNonce, callId, maidStableId, turn, part, muted, text);
            } catch (IllegalArgumentException | NullPointerException exception) {
                throw invalid("voice call request has invalid field values");
            }
        }

        @Override
        public String toString() {
            return "VoiceCallRequest[op=" + op + ", dialNonce=" + dialNonce
                    + ", callId=" + callId + ", maidStableId=" + maidStableId
                    + ", turn=" + turn + ", part=" + part + ", muted=" + muted + "]";
        }
    }

    // ------------------------------------------------------------------
    // S2C
    // ------------------------------------------------------------------

    /**
     * 服务端响应。STATE 携带阶段/静音与本轮 turn/part；AUDIO_CHUNK 携带一块
     * 不超过 {@value #MAX_CHUNK_BYTES} 的音频；ERROR 只携带固定错误码。
     */
    public record Response(Type type, String dialNonce, String callId, String maidStableId,
                           int turn, int part, VoiceCallState.Phase phase, boolean muted,
                           ErrorCode errorCode, String text, VoiceMessageRef ref,
                           int index, int count, byte[] data,
                           VoiceExpression.Visual expression) {

        public Response {
            Objects.requireNonNull(type, "type");
            dialNonce = requireUuid(dialNonce, "dialNonce");
            callId = callId == null ? null : requireUuid(callId, "callId");
            maidStableId = maidStableId == null ? null : requireMaidStableId(maidStableId);
            if (text != null && text.length() > MAX_TEXT_CHARS) {
                throw invalid("voice call response text is too long");
            }
            byte[] payload = data == null ? NO_DATA : data.clone();
            switch (type) {
                case STATE -> {
                    requireShape(callId != null && maidStableId != null && phase != null,
                            "STATE identity shape");
                    requireShape(turn >= 0 && turn <= MAX_TURN && part >= 0 && part <= MAX_PART,
                            "STATE turn/part shape");
                    if (errorCode != null || index != -1 || count != 0 || payload.length != 0) {
                        throw invalid("STATE must not carry error/chunks/audio");
                    }
                    if (ref != null && phase != VoiceCallState.Phase.SPEAKING) {
                        throw invalid("STATE may carry a ref only while SPEAKING");
                    }
                    if (expression != null
                            && (phase != VoiceCallState.Phase.SPEAKING || ref == null)) {
                        throw invalid("STATE may carry an expression only while SPEAKING with a ref");
                    }
                }
                case AUDIO_CHUNK -> {
                    if (callId == null || maidStableId == null || ref == null
                            || phase != null || errorCode != null || text != null
                            || muted || turn < 1 || turn > MAX_TURN
                            || part < 0 || part > MAX_PART || expression != null) {
                        throw invalid("AUDIO_CHUNK shape");
                    }
                    if (!callId.equals(ref.serverWorldId())) {
                        throw invalid("AUDIO_CHUNK ref world id must equal callId");
                    }
                    int expectedCount = VoiceProtocol.chunkCount(ref.byteSize());
                    if (count != expectedCount || index < 0 || index >= count) {
                        throw invalid("AUDIO_CHUNK index/count does not match ref");
                    }
                    if (payload.length != VoiceProtocol.chunkLength(ref.byteSize(), index)) {
                        throw invalid("AUDIO_CHUNK data length does not match its index");
                    }
                }
                case ERROR -> {
                    if (errorCode == null
                            || phase != null || ref != null || text != null
                            || index != -1 || count != 0 || payload.length != 0
                            || muted || turn != -1 || part != -1 || expression != null) {
                        throw invalid("ERROR shape");
                    }
                }
            }
            data = payload;
        }

        /** 兼容旧调用：STATE 不带视觉表情。 */
        public static Response state(String dialNonce, String callId, String maidStableId,
                                     VoiceCallState.Phase phase, boolean muted,
                                     int turn, int part, String text, VoiceMessageRef ref) {
            return state(dialNonce, callId, maidStableId, phase, muted, turn, part, text, ref,
                    null);
        }

        /** STATE 可携带可选的当前回复视觉表情；仅允许 SPEAKING 且带 ref 时使用。 */
        public static Response state(String dialNonce, String callId, String maidStableId,
                                     VoiceCallState.Phase phase, boolean muted,
                                     int turn, int part, String text, VoiceMessageRef ref,
                                     VoiceExpression.Visual expression) {
            return new Response(Type.STATE, dialNonce, callId, maidStableId, turn, part,
                    phase, muted, null, text, ref, -1, 0, null, expression);
        }

        public static Response audioChunk(String dialNonce, String callId, String maidStableId,
                                          VoiceMessageRef ref, int turn, int part,
                                          int index, int count, byte[] data) {
            return new Response(Type.AUDIO_CHUNK, dialNonce, callId, maidStableId, turn,
                    part, null, false, null, null, ref, index, count, data, null);
        }

        public static Response error(String dialNonce, String callId, String maidStableId,
                                     ErrorCode errorCode) {
            return new Response(Type.ERROR, dialNonce, callId, maidStableId, -1, -1,
                    null, false, errorCode, null, null, -1, 0, null, null);
        }

        @Override
        public byte[] data() {
            return data.length == 0 ? NO_DATA : data.clone();
        }

        public String toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("schemaVersion", SCHEMA_VERSION);
            object.addProperty("type", type.name());
            object.addProperty("dialNonce", dialNonce);
            if (callId != null) {
                object.addProperty("callId", callId);
            }
            if (maidStableId != null) {
                object.addProperty("maidStableId", maidStableId);
            }
            switch (type) {
                case STATE -> {
                    object.addProperty("turn", turn);
                    object.addProperty("part", part);
                    object.addProperty("phase", phase.name());
                    object.addProperty("muted", muted);
                    if (text != null) {
                        object.addProperty("text", text);
                    }
                    if (ref != null) {
                        object.add("ref", encodeRef(ref));
                    }
                    if (expression != null) {
                        object.addProperty("expression", expression.wireName());
                    }
                }
                case AUDIO_CHUNK -> {
                    object.addProperty("turn", turn);
                    object.addProperty("part", part);
                    object.add("ref", encodeRef(ref));
                    object.addProperty("index", index);
                    object.addProperty("count", count);
                    object.addProperty("dataLength", data.length);
                }
                case ERROR -> object.addProperty("errorCode", errorCode.name());
            }
            String json = GSON.toJson(object);
            if (utf8Length(json) > MAX_RESPONSE_METADATA_BYTES) {
                throw invalid("voice call response metadata exceeds "
                        + MAX_RESPONSE_METADATA_BYTES + " bytes");
            }
            return json;
        }

        public static Response decodeJson(String json, byte[] data) {
            JsonObject object = parseObject(json, MAX_RESPONSE_METADATA_BYTES,
                    "voice call response metadata");
            requireSchema(object);
            Type type = parseType(requireString(object, "type", 32));
            Set<String> allowed = switch (type) {
                case STATE -> STATE_FIELDS;
                case AUDIO_CHUNK -> AUDIO_FIELDS;
                case ERROR -> ERROR_FIELDS;
            };
            requireOnly(object, allowed, "voice call response metadata");
            String dialNonce = requireString(object, "dialNonce", 64);
            String callId = optionalString(object, "callId", 64);
            String maidStableId = optionalString(object, "maidStableId", MAX_MAID_ID_CHARS);
            byte[] payload = data == null ? NO_DATA : data;
            return switch (type) {
                case STATE -> {
                    int turn = requireInt(object, "turn");
                    int part = requireInt(object, "part");
                    VoiceCallState.Phase phase = parsePhase(
                            requireString(object, "phase", 32));
                    boolean muted = requireBoolean(object, "muted");
                    String text = optionalString(object, "text", MAX_TEXT_CHARS);
                    VoiceMessageRef ref = optionalRef(object);
                    VoiceExpression.Visual expression = optionalVisual(object);
                    // state 不接受 binary；交给构造器统一拒绝，避免静默丢弃。
                    yield new Response(type, dialNonce, callId, maidStableId, turn, part,
                            phase, muted, null, text, ref, -1, 0, payload, expression);
                }
                case AUDIO_CHUNK -> {
                    int turn = requireInt(object, "turn");
                    int part = requireInt(object, "part");
                    VoiceMessageRef ref = optionalRef(object);
                    int index = requireInt(object, "index");
                    int count = requireInt(object, "count");
                    int dataLength = requireInt(object, "dataLength");
                    if (dataLength != payload.length) {
                        throw invalid("declared dataLength does not match packet audio");
                    }
                    yield new Response(type, dialNonce, callId, maidStableId, turn, part,
                            null, false, null, null, ref, index, count, payload, null);
                }
                case ERROR -> {
                    ErrorCode code = parseError(requireString(object, "errorCode", 64));
                    yield new Response(type, dialNonce, callId, maidStableId, -1, -1,
                            null, false, code, null, null, -1, 0, payload, null);
                }
            };
        }

        @Override
        public String toString() {
            return "VoiceCallResponse[type=" + type + ", dialNonce=" + dialNonce
                    + ", callId=" + callId + ", maidStableId=" + maidStableId
                    + ", turn=" + turn + ", part=" + part + ", phase=" + phase
                    + ", muted=" + muted + ", errorCode=" + errorCode
                    + ", index=" + index + ", count=" + count
                    + ", expression=" + expression + "]";
        }
    }

    // ------------------------------------------------------------------
    // 校验/编解码
    // ------------------------------------------------------------------

    private static String requireTranscript(String text) {
        if (text == null || text.isBlank()) {
            throw invalid("TRANSCRIPT text must not be blank");
        }
        if (text.length() > MAX_TRANSCRIPT_CHARS) {
            throw invalid("TRANSCRIPT text exceeds " + MAX_TRANSCRIPT_CHARS + " characters");
        }
        return text;
    }

    private static String requireMaidStableId(String value) {
        Objects.requireNonNull(value, "maidStableId");
        try {
            VoiceMessageRef.requireMessageId(value);
        } catch (IllegalArgumentException exception) {
            throw invalid("maidStableId is not a safe identifier");
        }
        return value;
    }

    private static String requireUuid(String value, String field) {
        if (value == null || !UUID_PATTERN.matcher(value).matches()) {
            throw invalid(field + " is not a UUID");
        }
        try {
            return UUID.fromString(value).toString();
        } catch (IllegalArgumentException exception) {
            throw invalid(field + " is not a UUID");
        }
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
        JsonElement element = object.get("ref");
        if (element == null) {
            return null;
        }
        if (!element.isJsonObject()) {
            throw invalid("voice call ref is not an object");
        }
        JsonObject ref = element.getAsJsonObject();
        requireOnly(ref, REF_FIELDS, "voice call ref");
        try {
            return new VoiceMessageRef(
                    requireString(ref, "messageId", VoiceMessageRef.MAX_MESSAGE_ID_CHARS),
                    requireString(ref, "contentHash", 64),
                    requireInt(ref, "byteSize"),
                    requireLong(ref, "durationMillis"),
                    requireString(ref, "serverWorldId", VoiceMessageRef.MAX_WORLD_ID_CHARS));
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw invalid("voice call ref has invalid field values");
        }
    }

    private static VoiceExpression.Visual optionalVisual(JsonObject object) {
        // 缺失或未知 wire 值都回退无表情；类型错误仍由 optionalString 拒绝。
        return VoiceExpression.Visual.fromWire(optionalString(object, "expression", 32));
    }

    private static void requireSchema(JsonObject object) {
        int schema = requireInt(object, "schemaVersion");
        if (schema != SCHEMA_VERSION) {
            throw invalid("unsupported voice call protocol schema: " + schema);
        }
    }

    private static void requireOnly(JsonObject object, Set<String> allowed, String what) {
        for (String key : object.keySet()) {
            if (!allowed.contains(key)) {
                throw invalid(what + " contains an unexpected field: " + key);
            }
        }
    }

    private static void requireShape(boolean condition, String what) {
        if (!condition) {
            throw invalid("invalid " + what);
        }
    }

    private static Operation parseOperation(String value) {
        for (Operation operation : Operation.values()) {
            if (operation.name().equals(value)) {
                return operation;
            }
        }
        throw invalid("unknown voice call operation");
    }

    private static Type parseType(String value) {
        for (Type type : Type.values()) {
            if (type.name().equals(value)) {
                return type;
            }
        }
        throw invalid("unknown voice call response type");
    }

    private static VoiceCallState.Phase parsePhase(String value) {
        for (VoiceCallState.Phase phase : VoiceCallState.Phase.values()) {
            if (phase.name().equals(value)) {
                return phase;
            }
        }
        throw invalid("unknown voice call phase");
    }

    private static ErrorCode parseError(String value) {
        for (ErrorCode code : ErrorCode.values()) {
            if (code.name().equals(value)) {
                return code;
            }
        }
        throw invalid("unknown voice call error code");
    }

    private static JsonObject parseObject(String json, int maxBytes, String what) {
        if (json == null || json.isBlank()) {
            throw invalid(what + " must not be blank");
        }
        if (utf8Length(json) > maxBytes) {
            throw invalid(what + " exceeds " + maxBytes + " bytes");
        }
        try {
            JsonElement element = GSON.fromJson(json, JsonElement.class);
            if (element == null || !element.isJsonObject()) {
                throw invalid(what + " must be a JSON object");
            }
            return element.getAsJsonObject();
        } catch (JsonParseException | IllegalStateException exception) {
            throw invalid(what + " is not valid JSON");
        }
    }

    private static String requireString(JsonObject object, String name, int maxChars) {
        String value = optionalString(object, name, maxChars);
        if (value == null) {
            throw invalid("missing voice call field: " + name);
        }
        return value;
    }

    private static String optionalString(JsonObject object, String name, int maxChars) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw invalid("voice call field is not a string: " + name);
        }
        String value = element.getAsString();
        if (value.length() > maxChars) {
            throw invalid("voice call field is too long: " + name);
        }
        return value;
    }

    private static int requireInt(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            throw invalid("voice call field is not a number: " + name);
        }
        String text = element.getAsString();
        if (!INTEGER.matcher(text).matches()) {
            throw invalid("voice call field is not an int: " + name);
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException exception) {
            throw invalid("voice call field is not an int: " + name);
        }
    }

    private static long requireLong(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            throw invalid("voice call field is not a number: " + name);
        }
        String text = element.getAsString();
        if (!INTEGER.matcher(text).matches()) {
            throw invalid("voice call field is not a long: " + name);
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException exception) {
            throw invalid("voice call field is not a long: " + name);
        }
    }

    private static boolean requireBoolean(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isBoolean()) {
            throw invalid("voice call field is not a boolean: " + name);
        }
        return element.getAsBoolean();
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static VoiceException invalid(String message) {
        return new VoiceException(VoiceException.Code.VALIDATION, message);
    }
}
