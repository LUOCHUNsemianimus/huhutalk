package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * 取消当前目标。必须提供当前目标标识，旧回调携带的旧标识不能取消后续目标。
 */
public class AgentGoalCancelTool implements ITool<AgentGoalCancelTool.Result> {

    public static final String TOOL_ID = "huhutalk_agent_goal_cancel";
    private static final String GOAL_ID = "goal_id";

    private static final Codec<Result> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf(GOAL_ID).forGetter(Result::goalId)
    ).apply(instance, Result::new));

    private static final String TOOL_DESC = """
            Cancel the maid's current server-side goal. Pass the exact goal_id returned by
            huhutalk_agent_goal_begin or a later observe result. A missing or stale goal_id does not
            cancel anything. Only call this when the master asks to stop/cancel the job or when the
            active goal must be replaced.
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
        StringParameter goalId = StringParameter.create()
                .setDescription("The exact current goal_id from begin_goal or observe_goal");
        root.addProperties(GOAL_ID, goalId);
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
                    "cancel_goal is only usable during a normal online HuhuTalk phone text chat. "
                            + "Nothing was cancelled.", toolCallId);
        }
        return callback.addToolResult(AgentGoalService.cancel(phone, result.goalId()), toolCallId);
    }

    public record Result(String goalId) {
    }
}
