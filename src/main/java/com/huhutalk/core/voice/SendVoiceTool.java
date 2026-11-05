package com.huhutalk.core.voice;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.chat.VoiceCallChatCallback;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * 女仆在手机聊天中<b>自主选择</b>发送一条独立语音消息的 tool。
 *
 * <p>本类只把本轮语音意图挂到 {@link HuhuTalkChatCallback}，不读磁盘、不调用 TTS、
 * 不访问异步线程里的 Minecraft 状态。真正的合成/投递由回调在最终成功后交服务端主线程
 * 的 {@link VoiceMessageService#synthesizeMessage} 完成；玩家点击气泡才播放，绝不自动播放。</p>
 */
public class SendVoiceTool implements ITool<SendVoiceTool.Result> {

    public static final String TOOL_ID = "huhutalk_send_voice";
    public static final String TEXT = "text";
    public static final String INSTRUCTION = "instruction";

    private static final String TOOL_DESC = ("""
            Send a separate voice message to your master's phone chat.
            Only usable during HuhuTalk phone chats. You may choose this on your own when a short spoken
            greeting, affection, or other voice delivery clearly fits, or when the master asks you to send
            a voice message; you do not need to use it every turn.
            Calling this tool only QUEUES the voice message for after your final reply. It is NOT sent yet,
            so never claim it has already been delivered. Do not also repeat the same words as your normal
            text reply; the voice message is an independent message. The master will tap it to play.
            text: the exact short words you want to say aloud, 1-500 characters, natural spoken language.
            Use expression tags naturally and only when they genuinely fit, for example
            "[whispers] 主人，晚安", "[laughing] 嘿嘿，被你发现了", "[sighing] 好吧……",
            "[excited] 真的吗？". Do not stack tags on every sentence and do not add tags that are not needed.
            instruction: optional delivery style, up to 500 characters. It is NEVER read aloud; never put the
            words to speak into it. Use it only when the default voice is not enough, for example
            "用中文轻声安慰主人，语速稍慢". Leave it empty otherwise.
            """).trim() + "\n" + VoiceExpression.TOOL_TAG_GUIDE;

    private static final Codec<Result> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf(TEXT).forGetter(Result::text),
            Codec.STRING.optionalFieldOf(INSTRUCTION, "").forGetter(Result::instruction)
    ).apply(instance, Result::new));

    @Override
    public String id() {
        return TOOL_ID;
    }

    @Override
    public String summary(EntityMaid maid) {
        return TOOL_DESC;
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        StringParameter text = StringParameter.create()
                .setDescription("The exact words to speak aloud, 1-500 characters. Required. "
                        + "Optional official expression tags may be embedded verbatim, e.g. [whispers].")
                .setRange(1, VoiceSendIntent.MAX_TEXT_CHARS);
        root.addProperties(TEXT, text, true);
        StringParameter instruction = StringParameter.create()
                .setDescription("Optional delivery style only, at most "
                        + VoiceExpression.MAX_INSTRUCTION_CHARS
                        + " characters. It is NOT read aloud; never put the spoken words here. "
                        + "Example: 用中文轻声安慰主人，语速稍慢")
                .setRange(0, VoiceExpression.MAX_INSTRUCTION_CHARS);
        root.addProperties(INSTRUCTION, instruction, false);
        return root;
    }

    @Override
    public Codec<Result> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String toolCallId, Result result, LLMCallback callback) {
        // 语音通话中普通回复已经自动发声：send_voice 不再生成第二条消息，只允许把
        // 可选 instruction 作为本轮非朗读风格。明确告知模型，避免它声称发过独立语音。
        if (callback instanceof VoiceCallChatCallback voiceCallback && voiceCallback.isVoiceCall()) {
            String requested = result == null ? null : result.text();
            if (requested == null || requested.isBlank()
                    || requested.length() > VoiceSendIntent.MAX_TEXT_CHARS) {
                return callback.addToolResult(
                        "Voice text cannot be empty or longer than "
                                + VoiceSendIntent.MAX_TEXT_CHARS
                                + " characters. Nothing was queued; your normal reply is still spoken "
                                + "automatically during this call.", toolCallId);
            }
            VoiceSendIntent.AttachResult attach =
                    voiceCallback.attachCallInstruction(result.instruction());
            return callback.addToolResult(switch (attach) {
                case ATTACHED -> "This is a voice call: your normal reply is already spoken automatically, "
                        + "so no separate voice message was created. The optional delivery style was applied "
                        + "to this turn. Do not claim you sent a separate voice message.";
                case DUPLICATE -> "The same delivery style is already applied to this call turn. "
                        + "Your normal reply is spoken automatically; do not claim a separate voice message.";
                case CONFLICT -> "A different delivery style is already set for this call turn, so the new "
                        + "style was not applied. Your normal reply is still spoken automatically.";
                case REJECTED -> "The delivery style is invalid; nothing was applied. "
                        + "Your normal reply is still spoken automatically.";
            }, toolCallId);
        }
        // 其他回调（TLM 自带聊天、系统注入等）没有手机投递语义，明确拒绝而不是静默挂空意图。
        if (!(callback instanceof HuhuTalkChatCallback phoneCallback)) {
            return callback.addToolResult(
                    "send_voice is only usable during HuhuTalk phone chats. Nothing was queued.",
                    toolCallId);
        }
        String requested = result == null ? null : result.text();
        String requestedInstruction = result == null ? "" : result.instruction();
        VoiceSendIntent.AttachResult attach = phoneCallback.attachVoiceIntent(
                requested, requestedInstruction);
        return callback.addToolResult(switch (attach) {
            case ATTACHED -> "Voice message queued for after your final reply. It has NOT been sent yet; "
                    + "do not claim it was delivered, and do not repeat these words in your normal text reply.";
            case DUPLICATE -> "This voice message is already queued for this reply. It has NOT been sent yet; "
                    + "do not queue it again and do not claim it was delivered.";
            case CONFLICT -> "A different voice message (different text or instruction) is already queued for "
                    + "this reply, so this new request was not queued. Keep the earlier one and do not claim "
                    + "either was delivered yet.";
            case REJECTED -> "Voice text cannot be empty or longer than "
                    + VoiceSendIntent.MAX_TEXT_CHARS + " characters, and instruction cannot be longer than "
                    + VoiceExpression.MAX_INSTRUCTION_CHARS
                    + " characters or contain control characters. Nothing was queued.";
        }, toolCallId);
    }

    public record Result(String text, String instruction) {
        public Result {
            instruction = instruction == null ? "" : instruction;
        }

        /** 兼容旧调用：只有 text 时 instruction 为空。 */
        public Result(String text) {
            this(text, "");
        }
    }
}
