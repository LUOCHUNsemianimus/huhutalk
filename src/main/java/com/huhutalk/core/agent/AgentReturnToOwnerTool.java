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

public final class AgentReturnToOwnerTool implements ITool<AgentReturnToOwnerTool.Parameters> {
    private static final Codec<Parameters> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("goal_id").forGetter(Parameters::goalId)
    ).apply(instance, Parameters::new));
    @Override public String id() { return "huhutalk_agent_return_to_owner"; }
    @Override public String summary(EntityMaid maid) { return "Return near the online owner using the current goal. Observe the action for its outcome."; }
    @Override public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        root.addProperties("goal_id", StringParameter.create().setDescription("Current goal ID"));
        return root;
    }
    @Override public Codec<Parameters> codec() { return CODEC; }
    @Override public LLMCallback onCall(String callId, Parameters request, LLMCallback callback) {
        String result = callback instanceof HuhuTalkChatCallback phone
                ? AgentGoalService.returnToOwner(phone, request.goalId())
                : AgentGoalJson.error("phone_text_capability_required");
        return callback.addToolResult(result, callId);
    }
    public record Parameters(String goalId) { }
}
