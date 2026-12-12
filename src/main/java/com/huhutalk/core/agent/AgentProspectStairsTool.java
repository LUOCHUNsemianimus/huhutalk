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

public final class AgentProspectStairsTool implements ITool<AgentProspectStairsTool.Parameters> {
    private static final Codec<Parameters> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("goal_id").forGetter(Parameters::goalId),
            Codec.intRange(1, AgentProspectStairs.MAX_STEPS).fieldOf("steps").forGetter(Parameters::steps)
    ).apply(instance, Parameters::new));

    @Override public String id() { return "huhutalk_agent_prospect_stairs"; }

    @Override public String summary(EntityMaid maid) {
        return "Start up to the requested number of connected prospecting steps for an active eligible goal. "
                + "Wait for the server to dig and confirm each arrival. The goal observation reports completion, "
                + "a discovery, or the reason it stopped.";
    }

    @Override public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        root.addProperties("goal_id", StringParameter.create().setDescription("Current active goal ID"));
        root.addProperties("steps", IntegerParameter.create().setDescription(
                "Maximum number of confirmed staircase steps, from 1 to " + AgentProspectStairs.MAX_STEPS));
        return root;
    }

    @Override public Codec<Parameters> codec() { return CODEC; }

    @Override public LLMCallback onCall(String callId, Parameters request, LLMCallback callback) {
        String result = callback instanceof HuhuTalkChatCallback phone
                ? AgentGoalService.prospectStairs(phone, request.goalId(), request.steps())
                : AgentGoalJson.error("phone_text_capability_required");
        return callback.addToolResult(result, callId);
    }

    public record Parameters(String goalId, int steps) { }
}
