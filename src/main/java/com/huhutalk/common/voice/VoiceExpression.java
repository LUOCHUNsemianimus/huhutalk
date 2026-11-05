package com.huhutalk.common.voice;

import com.huhutalk.core.voice.VoiceException;

import java.util.List;

/**
 * Qwen-Audio TTS 表达能力的纯值定义：官方 control / nonverbal 标签，以及可选的
 * {@code instruction} 文本规范化。
 *
 * <p>标签是<b>精确方括号文本</b>，由模型直接嵌入朗读 {@code text}；本类不解析、不替换
 * 普通中文括号，也不把未知 {@code [物品]} 当标签删除。{@code instruction} 只作为风格
 * 指令随 HTTP 发送，<b>不会</b>被朗读，也不写进语音存档文本。</p>
 */
public final class VoiceExpression {

    /** 单个 instruction 的本地字段上限（不是阿里云官方限制）。 */
    public static final int MAX_INSTRUCTION_CHARS = 500;
    /** 默认场景指令 + 当轮指令拼接后的最大合成指令长度。 */
    public static final int MAX_COMPOSED_INSTRUCTION_CHARS = 1100;
    /** 默认场景指令与当轮指令之间的明确分隔文本。 */
    public static final String TURN_INSTRUCTION_SEPARATOR = "本轮表达：";

    /** 官方 control 标签，保持文档中的精确方括号文本与顺序。 */
    public static final List<String> CONTROL_TAGS = List.of(
            "[sad]",
            "[amazed]",
            "[deep and loud shouting]",
            "[trembling]",
            "[angry]",
            "[excited]",
            "[sarcastic]",
            "[curious]",
            "[like dracula]",
            "[bored]",
            "[tired]",
            "[scornful]",
            "[shouting]",
            "[asmr]",
            "[panicked]",
            "[mischievously]",
            "[empathetic]",
            "[whispers]",
            "[reluctantly]",
            "[crying]",
            "[serious]",
            "[very slowly]",
            "[very fast]");

    /** 官方 nonverbal 标签。 */
    public static final List<String> NONVERBAL_TAGS = List.of(
            "[gasp]",
            "[sighing]",
            "[clears throat]",
            "[giggles]",
            "[laughing]",
            "[cough]",
            "[snorts]");

    /**
     * 工具说明可展示的标签列表：只陈述模型可自然选用的官方标签，不要求每句都加。
     */
    public static final String TOOL_TAG_GUIDE = "Supported expression tags (insert the exact bracketed text "
            + "into the spoken text only when it genuinely fits; never stack tags on every sentence): "
            + "control " + String.join(" ", CONTROL_TAGS)
            + "; nonverbal " + String.join(" ", NONVERBAL_TAGS)
            + ". Optional instruction controls delivery style and is never read aloud, e.g. "
            + "\"用中文轻声安慰主人，语速稍慢\".";

    private VoiceExpression() {
    }

    /**
     * 规范化可选 instruction：null/空白折叠为空串；先拒绝非法 C0 控制字符与 NUL，
     * 再做 trim；允许自然的 {@code \n}、{@code \r}、{@code \t}，长度上限
     * {@value #MAX_INSTRUCTION_CHARS}。
     *
     * @throws VoiceException {@link VoiceException.Code#VALIDATION} 含非法控制字符或超长
     */
    public static String normalizeInstruction(String instruction) {
        return normalizeBounded(instruction, MAX_INSTRUCTION_CHARS);
    }

    /**
     * 最终 HTTP 合成指令规范：允许默认场景与当轮表达组合后超过单字段 500，但不超过
     * {@value #MAX_COMPOSED_INSTRUCTION_CHARS}。只供真正发送 TTS 的组合结果使用，
     * 不放宽 tool / store / protocol 的单字段上限。
     *
     * @throws VoiceException {@link VoiceException.Code#VALIDATION} 含非法控制字符或超长
     */
    public static String normalizeSynthesisInstruction(String instruction) {
        return normalizeBounded(instruction, MAX_COMPOSED_INSTRUCTION_CHARS);
    }

    private static String normalizeBounded(String instruction, int maxChars) {
        if (instruction == null) {
            return "";
        }
        for (int index = 0; index < instruction.length(); index++) {
            char character = instruction.charAt(index);
            if (character < 0x20 && character != '\n' && character != '\r' && character != '\t') {
                throw new VoiceException(VoiceException.Code.VALIDATION,
                        "instruction contains a forbidden control character");
            }
        }
        String trimmed = instruction.trim();
        if (trimmed.length() > maxChars) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "instruction exceeds " + maxChars + " characters");
        }
        return trimmed;
    }

    /**
     * 组合默认场景指令与当轮指令：两者都空返回空串；仅一项非空直接返回该项；
     * 两项都非空时用 {@value #TURN_INSTRUCTION_SEPARATOR} 明确分隔，结果不超过
     * {@value #MAX_COMPOSED_INSTRUCTION_CHARS}。
     *
     * @throws VoiceException {@link VoiceException.Code#VALIDATION} 任一项非法或组合超长
     */
    public static String composeInstruction(String defaultInstruction, String turnInstruction) {
        String normalizedDefault = normalizeInstruction(defaultInstruction);
        String normalizedTurn = normalizeInstruction(turnInstruction);
        if (normalizedDefault.isEmpty()) {
            return normalizedTurn;
        }
        if (normalizedTurn.isEmpty()) {
            return normalizedDefault;
        }
        String composed = normalizedDefault + "\n" + TURN_INSTRUCTION_SEPARATOR + normalizedTurn;
        if (composed.length() > MAX_COMPOSED_INSTRUCTION_CHARS) {
            throw new VoiceException(VoiceException.Code.VALIDATION,
                    "composed instruction exceeds " + MAX_COMPOSED_INSTRUCTION_CHARS + " characters");
        }
        return composed;
    }
}
