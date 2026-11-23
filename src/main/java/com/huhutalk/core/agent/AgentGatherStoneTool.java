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

public final class AgentGatherStoneTool implements ITool<AgentGatherStoneTool.Parameters> {
    private static final Codec<Parameters> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("goal_id").forGetter(Parameters::goalId),
            Codec.INT.fieldOf("x").forGetter(Parameters::x),
            Codec.INT.fieldOf("y").forGetter(Parameters::y),
            Codec.INT.fieldOf("z").forGetter(Parameters::z)
    ).apply(instance, Parameters::new));

    @Override
    public String id() {
        return "huhutalk_agent_gather_stone";
    }

    @Override
    public String summary(EntityMaid maid) {
        return """
                Attempt to gather one known stone block for the current goal. Use exact coordinates
                from the maid's observations or memory. Recommendations are optional. The maid
                approaches and rechecks the block, reach and tool before harvesting. An accepted
                action_id is only a receipt for starting the attempt. Read the outcome with observe_goal.
                """;
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        root.addProperties("goal_id", StringParameter.create().setDescription("The current goal ID"));
        root.addProperties("x", IntegerParameter.create().setDescription("Known block X"));
        root.addProperties("y", IntegerParameter.create().setDescription("Known block Y"));
        root.addProperties("z", IntegerParameter.create().setDescription("Known block Z"));
        return root;
    }

    @Override
    public Codec<Parameters> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String callId, Parameters request, LLMCallback callback) {
        String result = callback instanceof HuhuTalkChatCallback phone
                ? AgentGoalService.gatherKnownStone(phone, request.goalId(), request.x(), request.y(), request.z())
                : AgentGoalJson.error("phone_text_capability_required");
        return callback.addToolResult(result, callId);
    }

    public record Parameters(String goalId, int x, int y, int z) {
    }
}
