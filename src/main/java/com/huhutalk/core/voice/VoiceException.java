package com.huhutalk.core.voice;

/**
 * 语音合成、下载或音频库的显式失败。
 *
 * <p>调用方只应捕获本类来处理语音基础能力错误，不应把聊天/LLM 自身的异常
 * 一起吞掉。消息不会包含 API key；HTTP 响应体只保留截断后的技术摘要。</p>
 */
public final class VoiceException extends RuntimeException {
    public enum Code {
        VALIDATION,
        INVALID_IDENTIFIER,
        UNSUPPORTED_SCHEMA,
        NOT_FOUND,
        CONFLICT,
        OWNERSHIP,
        CORRUPT,
        IO,
        NO_CREDENTIALS,
        BUSY,
        TEXT_EMPTY,
        TEXT_TOO_LONG,
        HTTP,
        TIMEOUT,
        PARSE,
        URL_REJECTED,
        AUDIO_EMPTY,
        AUDIO_TOO_LARGE,
        AUDIO_INVALID
    }

    private final Code code;

    public VoiceException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public VoiceException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
