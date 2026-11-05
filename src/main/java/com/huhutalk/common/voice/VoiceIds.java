package com.huhutalk.common.voice;

import com.huhutalk.core.voice.VoiceException;

import java.util.regex.Pattern;

/**
 * 语音音色 ID 的纯约束：默认值、模型名与校验规则。
 *
 * <p>这里不读取凭据、不访问网络、不把音色 ID 当作文件路径或 URL。ID 只允许
 * {@code [A-Za-z0-9_.-]}，首字符必须是字母或数字，长度 1..256。</p>
 */
public final class VoiceIds {

    /** 平台默认音色，保持与旧版 QwenTtsClient.VOICE 相同。 */
    public static final String DEFAULT_VOICE = "longanhuan_v3.1";

    /** 当前语音模型，保持与旧版 QwenTtsClient.MODEL 相同。 */
    public static final String MODEL = "qwen-audio-3.1-tts-flash";

    public static final int MAX_LENGTH = 256;

    private static final Pattern VALID =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0," + (MAX_LENGTH - 1) + "}");

    private VoiceIds() {
    }

    /**
     * 严格校验外部传入的音色 ID；空值、空白、越界字符或超长都拒绝。
     *
     * @throws VoiceException {@link VoiceException.Code#VALIDATION}
     */
    public static String validate(String voiceId) {
        if (voiceId == null || voiceId.isEmpty()
                || voiceId.length() > MAX_LENGTH || !VALID.matcher(voiceId).matches()) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "voice id must be 1-" + MAX_LENGTH
                            + " chars of letters, digits, '_', '.' or '-', starting alphanumeric");
        }
        return voiceId;
    }

    /**
     * 解析可选的覆盖值：null/空白继承 {@link #DEFAULT_VOICE}，否则严格校验。
     * 该方法只返回已校验的字符串，不做 trim 或路径解析。
     */
    public static String cleanOverride(String voiceId) {
        if (voiceId == null || voiceId.isBlank()) {
            return DEFAULT_VOICE;
        }
        return validate(voiceId);
    }
}
