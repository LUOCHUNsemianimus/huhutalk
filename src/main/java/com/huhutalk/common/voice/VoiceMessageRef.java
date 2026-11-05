package com.huhutalk.common.voice;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 一条语音消息的受控音频引用（纯数据 record）。
 *
 * <p>只包含客户端播放/展示真正需要的最小信息：持久消息 id、音频内容 SHA-256、
 * 字节数、真实 MP3 时长和所属服务端世界 id。它<b>不包含</b> owner、磁盘路径、
 * 云端 voiceId、下载 URL、key 或任意可执行入口。</p>
 *
 * <p>构造即严格校验：任何非法 id、hash、长度、时长或世界 id 都抛出
 * {@link IllegalArgumentException}，避免坏引用进入协议或播放器。</p>
 *
 * @param messageId      持久消息 id；同一 owner+maid 下唯一，Windows 安全文件名
 * @param contentHash    音频字节的 SHA-256（64 位小写十六进制）
 * @param byteSize       音频字节数，1..{@value #MAX_AUDIO_BYTES}
 * @param durationMillis 由 MP3 帧解析得到的真实时长，1..{@value #MAX_DURATION_MILLIS}
 * @param serverWorldId  生成该消息时当前服务端的 originWorldId
 */
public record VoiceMessageRef(
        String messageId,
        String contentHash,
        int byteSize,
        long durationMillis,
        String serverWorldId) {

    public static final int MAX_MESSAGE_ID_CHARS = 128;
    public static final int MAX_WORLD_ID_CHARS = 128;
    public static final int MAX_AUDIO_BYTES = 2 * 1024 * 1024;
    public static final long MAX_DURATION_MILLIS = 120_000L;

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern MESSAGE_ID =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0," + (MAX_MESSAGE_ID_CHARS - 1) + "}");
    private static final Pattern WORLD_ID =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0," + (MAX_WORLD_ID_CHARS - 1) + "}");
    private static final Set<String> WINDOWS_RESERVED_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    public VoiceMessageRef {
        messageId = requireMessageId(messageId);
        contentHash = requireContentHash(contentHash);
        serverWorldId = requireWorldId(serverWorldId);
        if (byteSize <= 0 || byteSize > MAX_AUDIO_BYTES) {
            throw new IllegalArgumentException(
                    "byteSize must be in 1.." + MAX_AUDIO_BYTES + ": " + byteSize);
        }
        if (durationMillis <= 0L || durationMillis > MAX_DURATION_MILLIS) {
            throw new IllegalArgumentException(
                    "durationMillis must be in 1.." + MAX_DURATION_MILLIS + ": " + durationMillis);
        }
    }

    static String requireMessageId(String value) {
        Objects.requireNonNull(value, "messageId");
        if (!MESSAGE_ID.matcher(value).matches()) {
            throw new IllegalArgumentException("messageId is not a safe identifier");
        }
        char last = value.charAt(value.length() - 1);
        if (last == '.' || last == ' ') {
            throw new IllegalArgumentException("messageId must not end with a dot or space");
        }
        int dot = value.indexOf('.');
        String base = (dot < 0 ? value : value.substring(0, dot)).toUpperCase(Locale.ROOT);
        if (WINDOWS_RESERVED_NAMES.contains(base)) {
            throw new IllegalArgumentException("messageId is a reserved Windows device name");
        }
        return value;
    }

    static String requireContentHash(String value) {
        Objects.requireNonNull(value, "contentHash");
        if (!HASH.matcher(value).matches()) {
            throw new IllegalArgumentException("contentHash must be 64 lowercase hex characters");
        }
        return value;
    }

    static String requireWorldId(String value) {
        Objects.requireNonNull(value, "serverWorldId");
        if (!WORLD_ID.matcher(value).matches()) {
            throw new IllegalArgumentException("serverWorldId is not a safe identifier");
        }
        return value;
    }
}
