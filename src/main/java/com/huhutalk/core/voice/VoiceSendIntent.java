package com.huhutalk.core.voice;

import com.huhutalk.common.voice.VoiceExpression;

import java.util.Objects;
import java.util.UUID;

/**
 * 单个 LLM 回调内至多一条「女仆要发语音」的意图。
 *
 * <p>纯 Java、无 Minecraft / I/O / TTS 依赖。工具 {@code huhutalk_send_voice} 只在这里
 * 挂意图；真正的合成与投递要等 {@code HuhuTalkChatCallback.onSuccess} 成功后由服务端
 * 主线程消费。messageId 由本类内部生成 UUID，绝不直接把不可信的 toolCallId 当路径。</p>
 *
 * <p>状态机：空 → 已挂意图 → 已消费。挂意图后：同 text 再次调用幂等；不同 text 明确
 * 冲突且不替换；{@link #cancel()} 后无法再消费（失败/取消不发送）；{@link #consume()}
 * 只成功一次，避免同一回复重复合成/投递。</p>
 */
public final class VoiceSendIntent {

    public static final int MAX_TEXT_CHARS = 500;

    public enum AttachResult {
        /** 首次挂上语音意图。 */
        ATTACHED,
        /** 同一 text 重复调用，保持原意图。 */
        DUPLICATE,
        /** 本轮已挂另一段 text，拒绝替换。 */
        CONFLICT,
        /** text 为空或超过长度上限，未挂任何意图。 */
        REJECTED
    }

    private String text;
    private String instruction;
    private String messageId;
    private boolean consumed;
    private boolean cancelled;

    /**
     * 挂上本轮回调的语音意图。该方法不校验玩家归属/女仆/世界，这些由服务端投递层负责。
     */
    public synchronized AttachResult attach(String requestedText) {
        return attach(requestedText, "");
    }

    /**
     * 挂上本轮回调的语音意图及可选风格指令。幂等比较的是规范化后的
     * {@code text + instruction} 二元组：同 text 不同 instruction 明确冲突，
     * 不替换已挂意图；非法 instruction 不会占用意图。
     */
    public synchronized AttachResult attach(String requestedText, String requestedInstruction) {
        String safe = normalize(requestedText);
        if (safe == null) {
            return AttachResult.REJECTED;
        }
        String safeInstruction;
        try {
            safeInstruction = VoiceExpression.normalizeInstruction(requestedInstruction);
        } catch (VoiceException exception) {
            return AttachResult.REJECTED;
        }
        if (consumed || cancelled) {
            return AttachResult.REJECTED;
        }
        if (text != null) {
            return text.equals(safe) && instruction.equals(safeInstruction)
                    ? AttachResult.DUPLICATE : AttachResult.CONFLICT;
        }
        text = safe;
        instruction = safeInstruction;
        // 记日志/落盘只使用这个不可变 UUID，不使用模型传入的 toolCallId。
        messageId = UUID.randomUUID().toString();
        return AttachResult.ATTACHED;
    }

    /**
     * 只成功一次地取走意图；未挂意图、已消费或已取消时返回 {@code null}。
     * 取走后本对象不能再重新挂新语音。
     */
    public synchronized Pending consume() {
        if (consumed || cancelled || text == null) {
            return null;
        }
        consumed = true;
        return new Pending(messageId, text, instruction);
    }

    /** 失败/取消：此后 {@link #consume()} 永远返回 null。 */
    public synchronized void cancel() {
        cancelled = true;
    }

    public synchronized boolean hasIntent() {
        return text != null && !consumed && !cancelled;
    }

    /** 已消费的不可变事实；messageId 只由本类内部 UUID 生成。 */
    public record Pending(String messageId, String text, String instruction) {
        public Pending {
            Objects.requireNonNull(messageId, "messageId");
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(instruction, "instruction");
        }

        /** 兼容旧调用：无风格指令时 instruction 为空串。 */
        public Pending(String messageId, String text) {
            this(messageId, text, "");
        }
    }

    private static String normalize(String requestedText) {
        if (requestedText == null) {
            return null;
        }
        String trimmed = requestedText.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_TEXT_CHARS) {
            return null;
        }
        return trimmed;
    }
}
