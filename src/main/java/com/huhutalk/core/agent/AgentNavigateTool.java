package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.IntegerParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * 在匹配的当前目标下排队一个有限的同维度导航动作。
 *
 * <p>只接受真实普通在线手机文本回调；目标必须是当前 goal_id。动作由服务端 tick
 * 推进，结果为 running/arrived/blocked/cancelled，只有实体实际到达时才是 arrived。
 * 不使用会迁家或传送的移动队列，也不加载区块。</p>
 */
public class AgentNavigateTool implements ITool<AgentNavigateTool.Result> {

    public static final String TOOL_ID = "huhutalk_agent_navigate";

    private static final String GOAL_ID = "goal_id";
    private static final String X = "x";
    private static final String Y = "y";
    private static final String Z = "z";

    private static final Codec<Result> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf(GOAL_ID).forGetter(Result::goalId),
            Codec.INT.fieldOf(X).forGetter(Result::x),
            Codec.INT.fieldOf(Y).forGetter(Result::y),
            Codec.INT.fieldOf(Z).forGetter(Result::z)
    ).apply(instance, Result::new));

    private static final String TOOL_DESC = """
            Queue one bounded navigation action for the maid under the current server-side goal.
            Pass the exact current goal_id and a target x,y,z in the maid's current dimension.
            The target must be within 12 blocks, inside the world border and build height, and in
            terrain that is already loaded. The maid uses her normal entity navigation; this does
            NOT teleport, move her home point, or load chunks.
            Returns accepted with an action_id, or a stable failure such as no_active_goal,
            goal_id_mismatch, target_too_far, target_out_of_bounds, target_chunk_unloaded, no_path,
            path_unreachable, path_chunk_unloaded, or external_navigation. A running action can also
            end later as blocked with timeout, navigation_replaced, path_ended_before_target,
            entity_lost, or a goal/owner/phone invalidation, or as cancelled.
            Only the real entity reaching the target counts as arrived; a finished path or an
            observation alone is not arrival.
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
        IntegerParameter x = IntegerParameter.create().setDescription("Target X coordinate");
        IntegerParameter y = IntegerParameter.create().setDescription("Target Y coordinate");
        IntegerParameter z = IntegerParameter.create().setDescription("Target Z coordinate");
        root.addProperties(GOAL_ID, goalId);
        root.addProperties(X, x);
        root.addProperties(Y, y);
        root.addProperties(Z, z);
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
                    "navigate is only usable during a normal online HuhuTalk phone text chat. "
                            + "No action was queued.", toolCallId);
        }
        return callback.addToolResult(
                AgentGoalService.navigate(phone, result.goalId(), result.x(), result.y(), result.z()),
                toolCallId);
    }

    public record Result(String goalId, int x, int y, int z) {
    }
}
