package com.huhutalk.common.voice;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.huhutalk.core.voice.VoiceException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 玩家 WAV 分块上传的纯 Java 元数据协议。
 *
 * <p>每包统一带 {@code requestId / messageId / maidStableId} 与操作枚举；
 * 音频字节永远走网络包独立字段，JSON 不含 base64、不带 owner/路径/客户端 isPlayer。
 * 方向由服务端决定。</p>
 *
 * <h2>操作</h2>
 * <ul>
 *   <li>{@code BEGIN}：hash / byteSize / durationMillis / bubbleMute / chatBannerMute。</li>
 *   <li>{@code CHUNK}：chunkIndex / chunkCount；data 长度 1..{@value #MAX_CHUNK_BYTES}。</li>
 *   <li>{@code COMMIT}：可空/null transcript，最多 {@value #MAX_TRANSCRIPT_CHARS} 字符。</li>
 *   <li>{@code CANCEL}：无额外字段。</li>
 * </ul>
 *
 * <p>严格拒绝未知字段、非整数、非法枚举、超长字符串、越界块索引与音频尺寸。
 * 线程安全：纯数据编解码。</p>
 */
public final class VoiceUploadProtocol {

    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_METADATA_BYTES = 4096;
    public static final int MAX_CHUNK_BYTES = VoiceProtocol.MAX_CHUNK_BYTES;
    public static final int MAX_AUDIO_BYTES = VoiceProtocol.MAX_AUDIO_BYTES;
    public static final int MAX_CHUNKS = VoiceProtocol.MAX_CHUNKS;
    public static final int MAX_TRANSCRIPT_CHARS = VoiceProtocol.MAX_TEXT_CHARS;
    public static final long MAX_DURATION_MILLIS = 20_000L;
    public static final int MAX_REQUEST_ID_CHARS = 64;

    private static final Gson GSON = new Gson();
    private static final Pattern REQUEST_ID =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern INTEGER = Pattern.compile("-?\\d{1,9}");

    private static final Set<String> COMMON_FIELDS = Set.of(
            "schemaVersion", "requestId", "messageId", "maidStableId", "operation");
    private static final Set<String> BEGIN_FIELDS = Set.of(
            "schemaVersion", "requestId", "messageId", "maidStableId", "operation",
            "contentHash", "byteSize", "durationMillis", "bubbleMute", "chatBannerMute");
    private static final Set<String> CHUNK_FIELDS = Set.of(
            "schemaVersion", "requestId", "messageId", "maidStableId", "operation",
            "chunkIndex", "chunkCount");
    private static final Set<String> COMMIT_FIELDS = Set.of(
            "schemaVersion", "requestId", "messageId", "maidStableId", "operation",
            "transcript");
    private static final Set<String> CANCEL_FIELDS = COMMON_FIELDS;

    public enum Operation {
        BEGIN,
        CHUNK,
        COMMIT,
        CANCEL
    }

    private VoiceUploadProtocol() {
    }

    /** 一条已严格校验的上传元数据；音频字节不在此记录内。 */
    public record Metadata(
            String requestId,
            String messageId,
            String maidStableId,
            Operation operation,
            String contentHash,
            int byteSize,
            int durationMillis,
            boolean bubbleMute,
            boolean chatBannerMute,
            int chunkIndex,
            int chunkCount,
            String transcript) {

        public Metadata {
            requestId = requireRequestId(requestId);
            messageId = requireMessageId(messageId, "messageId");
            maidStableId = requireMessageId(maidStableId, "maidStableId");
            Objects.requireNonNull(operation, "operation");
            switch (operation) {
                case BEGIN -> {
                    contentHash = requireHash(contentHash);
                    if (byteSize <= 0 || byteSize > MAX_AUDIO_BYTES) {
                        throw validation("byteSize must be in 1.." + MAX_AUDIO_BYTES);
                    }
                    if (durationMillis <= 0 || durationMillis > MAX_DURATION_MILLIS) {
                        throw validation("durationMillis must be in 1.." + MAX_DURATION_MILLIS);
                    }
                }
                case CHUNK -> {
                    if (chunkCount < 1 || chunkCount > MAX_CHUNKS) {
                        throw validation("chunkCount must be in 1.." + MAX_CHUNKS);
                    }
                    if (chunkIndex < 0 || chunkIndex >= chunkCount) {
                        throw validation("chunkIndex is out of range");
                    }
                }
                case COMMIT -> {
                    if (transcript != null && transcript.length() > MAX_TRANSCRIPT_CHARS) {
                        throw validation("transcript exceeds " + MAX_TRANSCRIPT_CHARS + " characters");
                    }
                }
                case CANCEL -> {
                }
            }
        }

        public String toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("schemaVersion", SCHEMA_VERSION);
            object.addProperty("requestId", requestId);
            object.addProperty("messageId", messageId);
            object.addProperty("maidStableId", maidStableId);
            object.addProperty("operation", operation.name());
            switch (operation) {
                case BEGIN -> {
                    object.addProperty("contentHash", contentHash);
                    object.addProperty("byteSize", byteSize);
                    object.addProperty("durationMillis", durationMillis);
                    object.addProperty("bubbleMute", bubbleMute);
                    object.addProperty("chatBannerMute", chatBannerMute);
                }
                case CHUNK -> {
                    object.addProperty("chunkIndex", chunkIndex);
                    object.addProperty("chunkCount", chunkCount);
                }
                case COMMIT -> {
                    if (transcript != null) {
                        object.addProperty("transcript", transcript);
                    }
                }
                case CANCEL -> {
                }
            }
            String json = GSON.toJson(object);
            if (utf8Length(json) > MAX_METADATA_BYTES) {
                throw validation("voice upload metadata exceeds " + MAX_METADATA_BYTES + " bytes");
            }
            return json;
        }

        /** 校验与操作匹配的二进制 shape；CHUNK 的精确长度仍由组装器按 BEGIN byteSize 复核。 */
        public void validateData(byte[] data) {
            if (operation == Operation.CHUNK) {
                if (data == null || data.length == 0 || data.length > MAX_CHUNK_BYTES) {
                    throw validation("CHUNK data must be in 1.." + MAX_CHUNK_BYTES + " bytes");
                }
                return;
            }
            if (data != null && data.length != 0) {
                throw validation(operation + " must not carry audio bytes");
            }
        }
    }

    public static Metadata begin(String requestId, String messageId, String maidStableId,
                                 String contentHash, int byteSize, int durationMillis,
                                 boolean bubbleMute, boolean chatBannerMute) {
        return new Metadata(requestId, messageId, maidStableId, Operation.BEGIN,
                contentHash, byteSize, durationMillis, bubbleMute, chatBannerMute,
                -1, 0, null);
    }

    public static Metadata chunk(String requestId, String messageId, String maidStableId,
                                 int chunkIndex, int chunkCount) {
        return new Metadata(requestId, messageId, maidStableId, Operation.CHUNK,
                null, 0, 0, false, false, chunkIndex, chunkCount, null);
    }

    public static Metadata commit(String requestId, String messageId, String maidStableId,
                                  String transcript) {
        return new Metadata(requestId, messageId, maidStableId, Operation.COMMIT,
                null, 0, 0, false, false, -1, 0, transcript);
    }

    public static Metadata cancel(String requestId, String messageId, String maidStableId) {
        return new Metadata(requestId, messageId, maidStableId, Operation.CANCEL,
                null, 0, 0, false, false, -1, 0, null);
    }

    public static Metadata decodeJson(String json) {
        if (json == null || json.isBlank()) {
            throw validation("voice upload metadata must not be blank");
        }
        if (utf8Length(json) > MAX_METADATA_BYTES) {
            throw validation("voice upload metadata exceeds " + MAX_METADATA_BYTES + " bytes");
        }
        JsonObject object;
        try {
            JsonElement element = GSON.fromJson(json, JsonElement.class);
            if (element == null || !element.isJsonObject()) {
                throw validation("voice upload metadata must be a JSON object");
            }
            object = element.getAsJsonObject();
        } catch (JsonParseException | IllegalStateException exception) {
            throw validation("voice upload metadata is not valid JSON");
        }
        int schema = requireInt(object, "schemaVersion");
        if (schema != SCHEMA_VERSION) {
            throw validation("unsupported voice upload schema: " + schema);
        }
        Operation operation = parseOperation(requireString(object, "operation", 32));
        requireOnly(object, fieldSet(operation));
        String requestId = requireString(object, "requestId", MAX_REQUEST_ID_CHARS);
        String messageId = requireString(object, "messageId", VoiceMessageRef.MAX_MESSAGE_ID_CHARS);
        String maidStableId = requireString(object, "maidStableId", VoiceMessageRef.MAX_MESSAGE_ID_CHARS);
        return switch (operation) {
            case BEGIN -> begin(requestId, messageId, maidStableId,
                    requireString(object, "contentHash", 64),
                    requireInt(object, "byteSize"),
                    requireInt(object, "durationMillis"),
                    requireBoolean(object, "bubbleMute"),
                    requireBoolean(object, "chatBannerMute"));
            case CHUNK -> chunk(requestId, messageId, maidStableId,
                    requireInt(object, "chunkIndex"),
                    requireInt(object, "chunkCount"));
            case COMMIT -> commit(requestId, messageId, maidStableId,
                    optionalString(object, "transcript", MAX_TRANSCRIPT_CHARS));
            case CANCEL -> cancel(requestId, messageId, maidStableId);
        };
    }

    public static int chunkCount(int byteSize) {
        return VoiceProtocol.chunkCount(byteSize);
    }

    public static int chunkLength(int byteSize, int index) {
        return VoiceProtocol.chunkLength(byteSize, index);
    }

    /** 内容寻址使用的 SHA-256（小写十六进制）。 */
    public static String sha256Hex(byte[] data) {
        if (data == null) {
            throw validation("audio bytes must not be null");
        }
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

    private static Set<String> fieldSet(Operation operation) {
        return switch (operation) {
            case BEGIN -> BEGIN_FIELDS;
            case CHUNK -> CHUNK_FIELDS;
            case COMMIT -> COMMIT_FIELDS;
            case CANCEL -> CANCEL_FIELDS;
        };
    }

    private static Operation parseOperation(String value) {
        for (Operation operation : Operation.values()) {
            if (operation.name().equals(value)) {
                return operation;
            }
        }
        throw validation("unknown voice upload operation");
    }

    private static String requireRequestId(String value) {
        if (value == null || !REQUEST_ID.matcher(value).matches()) {
            throw validation("requestId is not a safe identifier");
        }
        return value;
    }

    private static String requireMessageId(String value, String field) {
        try {
            return VoiceMessageRef.requireMessageId(value);
        } catch (IllegalArgumentException exception) {
            throw validation(field + " is not a safe identifier");
        }
    }

    private static String requireHash(String value) {
        if (value == null || !HASH.matcher(value).matches()) {
            throw validation("contentHash must be 64 lowercase hex characters");
        }
        return value;
    }

    private static void requireOnly(JsonObject object, Set<String> allowed) {
        for (String key : object.keySet()) {
            if (!allowed.contains(key)) {
                throw validation("voice upload metadata contains an unexpected field: " + key);
            }
        }
    }

    private static String requireString(JsonObject object, String name, int maxChars) {
        String value = optionalString(object, name, maxChars);
        if (value == null) {
            throw validation("missing voice upload field: " + name);
        }
        return value;
    }

    private static String optionalString(JsonObject object, String name, int maxChars) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw validation("voice upload field is not a string: " + name);
        }
        String value = element.getAsString();
        if (value.length() > maxChars) {
            throw validation("voice upload field is too long: " + name);
        }
        return value;
    }

    private static int requireInt(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            throw validation("voice upload field is not a number: " + name);
        }
        String text = element.getAsString();
        if (!INTEGER.matcher(text).matches()) {
            throw validation("voice upload field is not an int: " + name);
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException exception) {
            throw validation("voice upload field is not an int: " + name);
        }
    }

    private static boolean requireBoolean(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isBoolean()) {
            throw validation("voice upload field is not a boolean: " + name);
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
