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
    public static final String EXPRESSION = "expression";

    /** text 的共用说明；summary 与参数 schema 使用同一份文案，避免两处描述漂移。 */
    private static final String TEXT_GUIDE = """
            The exact short words to say aloud, 1-500 characters, natural spoken language.
            Shape the feeling in emotion segments instead of choosing one tag for the whole message.
            When the words naturally need it, you may set the opening tone with exactly one control tag
            at the start of the first sentence; when the main emotion turns, switch at the start of the
            first affected line to exactly one other matching control tag. At most one control tag per
            switch point, never stacked. Consecutive sentences with the same tone keep the existing tag
            without marking it again; with no clear turn, plain natural speech is enough.
            Keep [asmr] and [whispers] off by default. A nonverbal tag such as [giggles], [sighing] or
            [clears throat] only points to a concrete sound action at that exact spot, which is a
            separate purpose from switching emotional tone; never add either kind of tag mechanically or
            on every sentence.
            Example (shows the writing only; choose tags to fit the actual words):
            "[curious]你猜我刚才在窗外看见了什么？……[empathetic]可是它看起来有点冷，我有点担心。"
            """.trim();

    /** instruction 的共用说明：一句到两句独立场景；非空时完整取代保存的默认场景。 */
    private static final String INSTRUCTION_GUIDE = """
            One or two scene sentences (up to 500 characters) that say why you speak now, who is
            listening, and the distance that applies, then ground at most one main emotional turn in
            the actual words or story beat. If the spoken text switches tone, describe that same turn
            here so the text tags and this instruction point to one turn, not two. Prefer a concrete
            speaking action over listing emotions, a
            fixed rhythm, or acting the text out sentence by sentence. If the words have no natural
            turn, one steady tone is enough. It is NEVER read aloud; never put the words to speak into
            it. A non-empty instruction fully replaces the saved default scene for this message; leave
            it empty to keep the saved scene.
            Example (a writing model to adapt to the current conversation, not a plot to copy):
            "主人躺下了，我坐在床边给他讲睡前故事：开头压低声线留一点悬念，讲到小狐狸把尾巴借给淋湿的小兔子时声音自然转暖，最后轻轻收住。"
            """.trim();

    /** 通话可选的视觉表情；普通语音消息不使用该字段。 */
    private static final String EXPRESSION_GUIDE = VoiceExpression.VISUAL_GUIDE
            + " Allowed values: curious / look_around / smile2 / thinking. "
            + "This option applies only to the current voice-call reply; leave it empty otherwise.";

    private static final String TOOL_DESC = ("""
            Send a separate voice message to your master's phone chat.
            Only usable during HuhuTalk phone chats. You may choose this on your own when a short spoken
            greeting, affection, or other voice delivery clearly fits, or when the master asks you to send
            a voice message; you do not need to use it every turn.
            Calling this tool only QUEUES the voice message for after your final reply. It is NOT sent yet,
            so never claim it has already been delivered. Do not also repeat the same words as your normal
            text reply; the voice message is an independent message. The master will tap it to play.
            During a voice call, this tool does not send a second message: it only attaches an optional
            delivery style and visual expression to the reply that is already spoken.
            """).trim()
            + "\ntext: " + TEXT_GUIDE
            + "\ninstruction: " + INSTRUCTION_GUIDE
            + "\nexpression: " + EXPRESSION_GUIDE
            + "\n" + VoiceExpression.TOOL_TAG_GUIDE;

    private static final Codec<Result> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf(TEXT).forGetter(Result::text),
            Codec.STRING.optionalFieldOf(INSTRUCTION, "").forGetter(Result::instruction),
            Codec.STRING.optionalFieldOf(EXPRESSION, "").forGetter(Result::expression)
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
                .setDescription(TEXT_GUIDE + " Required.")
                .setRange(1, VoiceSendIntent.MAX_TEXT_CHARS);
        root.addProperties(TEXT, text, true);
        StringParameter instruction = StringParameter.create()
                .setDescription(INSTRUCTION_GUIDE)
                .setRange(0, VoiceExpression.MAX_INSTRUCTION_CHARS);
        root.addProperties(INSTRUCTION, instruction, false);
        StringParameter expression = StringParameter.create()
                .setDescription(EXPRESSION_GUIDE)
                .setRange(0, 32);
        expression.addEnumValues(VoiceExpression.Visual.CURIOUS.wireName(),
                VoiceExpression.Visual.LOOK_AROUND.wireName(),
                VoiceExpression.Visual.SMILE2.wireName(),
                VoiceExpression.Visual.THINKING.wireName());
        root.addProperties(EXPRESSION, expression, false);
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
                    voiceCallback.attachCallInstruction(result.instruction(), result.expression());
            return callback.addToolResult(switch (attach) {
                case ATTACHED -> "This is a voice call: your normal reply is already spoken automatically, "
                        + "so no separate voice message was created. Any recognized optional delivery style "
                        + "and visual expression were applied to this turn. Do not claim you sent a separate "
                        + "voice message.";
                case DUPLICATE -> "The same delivery style and visual expression are already applied to this "
                        + "call turn. Your normal reply is spoken automatically; do not claim a separate "
                        + "voice message.";
                case CONFLICT -> "A different delivery style or visual expression is already set for this call "
                        + "turn, so the new request was not applied. Your normal reply is still spoken "
                        + "automatically.";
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

    public record Result(String text, String instruction, String expression) {
        public Result {
            instruction = instruction == null ? "" : instruction;
            expression = expression == null ? "" : expression;
        }

        /** 兼容旧调用：只有 text 时 instruction/expression 为空。 */
        public Result(String text) {
            this(text, "", "");
        }

        /** 兼容旧调用：只有 text/instruction 时 expression 为空。 */
        public Result(String text, String instruction) {
            this(text, instruction, "");
        }
    }
}
