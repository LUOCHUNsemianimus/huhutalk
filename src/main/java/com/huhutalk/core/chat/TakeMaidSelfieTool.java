package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.mojang.serialization.Codec;

/**
 * 让女仆在普通手机聊天里拍一张自拍（自己的真实模型 + 身后世界）的 LLM 工具。
 *
 * <p>无参数。本类只把本轮自拍意图挂到 {@link HuhuTalkChatCallback}，
 * 不读盘、不访问世界、不发送网络包；真正的拍摄请求要等 LLM 最终成功后才由
 * {@code HuhuTalkChatCallback.onSuccess} 交服务端主线程做资格核对并发送。
 * 工具结果只能说“已排队”，绝不能声称已经发送或已经拍好。</p>
 */
public class TakeMaidSelfieTool implements ITool<TakeMaidSelfieTool.Result> {

    public static final String TOOL_ID = "huhutalk_take_selfie";

    /** 无参数工具：空对象 schema。 */
    private static final Codec<Result> CODEC = Codec.unit(Result.INSTANCE);

    private static final String TOOL_DESC = """
            Take a real selfie of yourself and send it as a separate image message to your master's
            HuhuTalk phone chat.
            Use it when the master asks you to take/send a selfie or a photo of yourself, or when it
            naturally fits the conversation. This is not the master's camera and you do not need the
            master to hold a phone; the picture shows your real in-world model and the world behind you.
            Calling this tool only QUEUES the selfie for after your final reply. It has NOT been taken or
            sent yet, so never claim it is already delivered, and do not describe a fake photo.
            The selfie is an independent message, not a replacement for your normal text reply.
            """.trim();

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
        // 无参数。
        return root;
    }

    @Override
    public Codec<Result> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String toolCallId, Result result, LLMCallback callback) {
        if (!(callback instanceof HuhuTalkChatCallback phone)) {
            return callback.addToolResult(
                    "take_selfie is only usable during a HuhuTalk phone chat. Nothing was queued.",
                    toolCallId);
        }
        return callback.addToolResult(switch (phone.attachMaidSelfieIntent()) {
            case ATTACHED -> "Selfie queued for after your final reply. It has NOT been taken or sent yet; "
                    + "do not claim it was delivered. Keep your normal text reply separate.";
            case DUPLICATE -> "A selfie is already queued for this reply. It has NOT been taken or sent yet; "
                    + "do not queue it again and do not claim it was delivered.";
            case REJECTED -> "A selfie can only be queued during a normal online HuhuTalk phone chat turn. "
                    + "Nothing was queued.";
        }, toolCallId);
    }

    /** 无参数工具的空结果。 */
    public record Result() {
        public static final Result INSTANCE = new Result();
    }
}
