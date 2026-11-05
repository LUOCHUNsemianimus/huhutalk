package com.huhutalk.common.voice;

import java.util.Objects;
import java.util.UUID;

/**
 * 一条已落盘的语音消息的纯数据描述。
 *
 * <p>本类不依赖 Minecraft / TLM，也不做磁盘或网络访问；校验与持久化由
 * {@code com.huhutalk.core.voice.VoiceAssetStore} 负责。{@code contentHash} 是
 * 音频字节的 SHA-256（小写十六进制），不是云端 URL。</p>
 *
 * @param messageId            消息 id，同一 owner+maid 下唯一
 * @param ownerUuid            消息所属玩家
 * @param maidStableId         女仆稳定 id
 * @param text                 本条语音对应的显示/合成文本；WAV 原声可为空串
 * @param createdAtEpochMillis 创建时间（epoch millis）
 * @param contentHash          音频内容 SHA-256
 * @param mimeType             音频 MIME：{@code audio/mpeg} 或 {@code audio/wav}
 * @param codec                音频编码：{@code mp3} 或 {@code wav}
 * @param sampleRate           采样率：MP3 为 TTS 输出，WAV 为 16000
 * @param byteSize             音频字节数
 */
public record VoiceMessage(
        String messageId,
        UUID ownerUuid,
        String maidStableId,
        String text,
        long createdAtEpochMillis,
        String contentHash,
        String mimeType,
        String codec,
        int sampleRate,
        int byteSize) {

    public VoiceMessage {
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        Objects.requireNonNull(maidStableId, "maidStableId");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(contentHash, "contentHash");
        Objects.requireNonNull(mimeType, "mimeType");
        Objects.requireNonNull(codec, "codec");
        if (createdAtEpochMillis < 0L) {
            throw new IllegalArgumentException("createdAtEpochMillis must not be negative");
        }
        if (sampleRate <= 0) {
            throw new IllegalArgumentException("sampleRate must be positive");
        }
        if (byteSize <= 0) {
            throw new IllegalArgumentException("byteSize must be positive");
        }
    }
}
